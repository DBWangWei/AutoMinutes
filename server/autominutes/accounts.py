"""Teacher accounts, password hashing and revocable browser sessions."""
import hashlib
import hmac
import os
import secrets
import sqlite3
import time
from uuid import uuid4

from fastapi import Depends, HTTPException, Request, Response
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from pydantic import Field, field_validator
from .models import Model

COOKIE = 'autominutes_session'
SESSION_SECONDS = 7 * 24 * 3600


def hashed(value):
    return hashlib.sha256(value.encode()).hexdigest()


def password_hash(password, salt=None):
    salt = salt or secrets.token_hex(16)
    key = hashlib.scrypt(password.encode(), salt=bytes.fromhex(salt), n=32768,
                         r=8, p=1, maxmem=64 * 1024 * 1024).hex()
    return f'scrypt${salt}${key}'


def password_matches(password, encoded):
    _, salt, _ = encoded.split('$')
    return hmac.compare_digest(password_hash(password, salt), encoded)


class Credentials(Model):
    username: str = Field(min_length=3, max_length=64, pattern=r'^[a-zA-Z0-9_.@-]+$')
    password: str = Field(min_length=10, max_length=128)

    @field_validator('username')
    @classmethod
    def normalize(cls, value):
        return value.lower()


class PasswordChange(Model):
    currentPassword: str = Field(min_length=1, max_length=128)
    newPassword: str = Field(min_length=10, max_length=128)


class LegacyClaim(Model):
    credential: str = Field(min_length=20, max_length=200)


class Accounts:
    def __init__(self, store):
        self.store = store
        with store.lock, store.db:
            store.db.executescript('''
              CREATE TABLE IF NOT EXISTS teachers(id TEXT PRIMARY KEY, username TEXT UNIQUE NOT NULL,
                password_hash TEXT NOT NULL, created REAL NOT NULL);
              CREATE TABLE IF NOT EXISTS teacher_sessions(token TEXT PRIMARY KEY, teacher_id TEXT NOT NULL,
                csrf TEXT NOT NULL, expires REAL NOT NULL);
              CREATE TABLE IF NOT EXISTS auth_attempts(bucket TEXT NOT NULL, created REAL NOT NULL);
              CREATE INDEX IF NOT EXISTS auth_attempt_bucket ON auth_attempts(bucket,created);
              CREATE TABLE IF NOT EXISTS legacy_claims(owner TEXT PRIMARY KEY, teacher_id TEXT NOT NULL);
            ''')
        # Equal-cost password check for unknown users.
        self.dummy_hash = password_hash(secrets.token_urlsafe(32))

    def enabled(self):
        with self.store.lock:
            return bool(self.store.db.execute('SELECT 1 FROM teachers LIMIT 1').fetchone())

    def same_origin(self, request):
        origin = request.headers.get('origin')
        expected = os.environ.get('AUTOMINUTES_PUBLIC_URL') or str(request.base_url).rstrip('/')
        if request.headers.get('sec-fetch-site') == 'cross-site' or (origin and origin.rstrip('/') != expected.rstrip('/')):
            raise HTTPException(403, '请求来源不匹配，请从本站页面操作。')

    def session(self, request):
        token = request.cookies.get(COOKIE)
        with self.store.lock:
            row = self.store.db.execute('''SELECT s.*, t.username FROM teacher_sessions s
                JOIN teachers t ON t.id=s.teacher_id WHERE s.token=? AND s.expires>?''',
                (hashed(token) if token else '', time.time())).fetchone()
        if not row:
            raise HTTPException(401, '请登录老师账号。')
        if request.method not in ('GET', 'HEAD', 'OPTIONS'):
            self.same_origin(request)
            if not hmac.compare_digest(request.headers.get('x-csrf-token', ''), row['csrf']):
                raise HTTPException(403, '登录状态校验失败，请刷新页面后重试。')
        return dict(row)

    def principal(self, request, credentials=None):
        if request.cookies.get(COOKIE):
            return 'user:' + self.session(request)['teacher_id']
        # Before migration, existing installations retain their legacy owner access.
        if not self.enabled() and credentials and self.store.authorized(credentials.credentials):
            return hashed(credentials.credentials)
        raise HTTPException(401, '请登录老师账号。')

    def limit(self, request, action, username=''):
        ip = request.client.host if request.client else 'unknown'
        buckets = [(f'{action}:ip:{ip}', 200 if action == 'login' else 100 if action == 'register' else 20)]
        if username:
            buckets.append((f'{action}:user:{username}', 10))
        with self.store.lock, self.store.db:
            self.store.db.execute('DELETE FROM auth_attempts WHERE created<?', (time.time()-3600,))
            for bucket, limit in buckets:
                count = self.store.db.execute('SELECT count(*) FROM auth_attempts WHERE bucket=?', (bucket,)).fetchone()[0]
                if count >= limit:
                    raise HTTPException(429, '尝试次数过多，请一小时后重试。', headers={'Retry-After':'3600'})
            for bucket, _ in buckets:
                self.store.db.execute('INSERT INTO auth_attempts VALUES(?,?)', (bucket, time.time()))

    def new_session(self, request, response, teacher):
        token, csrf = secrets.token_urlsafe(40), secrets.token_urlsafe(32)
        with self.store.lock, self.store.db:
            self.store.db.execute('DELETE FROM teacher_sessions WHERE expires<?', (time.time(),))
            if teacher.get('password_hash'):
                saved=self.store.db.execute('SELECT password_hash FROM teachers WHERE id=?',(teacher['id'],)).fetchone()
                if not saved or saved[0]!=teacher['password_hash']:
                    raise HTTPException(401, '密码已变更，请重新登录。')
            previous = request.cookies.get(COOKIE)
            if previous:
                self.store.db.execute('DELETE FROM teacher_sessions WHERE token=?', (hashed(previous),))
            self.store.db.execute('INSERT INTO teacher_sessions VALUES(?,?,?,?)',
                                  (hashed(token), teacher['id'], csrf, time.time()+SESSION_SECONDS))
        secure = request.url.scheme == 'https' or os.environ.get('AUTOMINUTES_PUBLIC_URL', '').startswith('https://')
        response.set_cookie(COOKIE, token, max_age=SESSION_SECONDS, httponly=True, secure=secure,
                            samesite='strict', path='/')
        return {'user':{'id':teacher['id'], 'username':teacher['username']}, 'csrfToken':csrf}


def install_accounts(app, store):
    accounts = Accounts(store)
    app.state.accounts = accounts
    bearer = HTTPBearer(auto_error=False)

    def owner(request: Request, credentials: HTTPAuthorizationCredentials | None = Depends(bearer)):
        return accounts.principal(request, credentials)

    @app.middleware('http')
    async def no_cache(request, call_next):
        response = await call_next(request)
        if request.url.path.startswith('/v1/'):
            response.headers.setdefault('Cache-Control', 'no-store')
        return response

    @app.post('/v1/auth/register')
    def register(value: Credentials, request: Request, response: Response):
        accounts.same_origin(request)
        accounts.limit(request, 'register')
        if os.environ.get('AUTOMINUTES_ALLOW_REGISTRATION', 'true').lower() != 'true':
            raise HTTPException(403, '本站已关闭新账号注册，请联系服务管理员。')
        password = password_hash(value.password)
        teacher = {'id':str(uuid4()), 'username':value.username, 'password_hash':password}
        try:
            with store.lock, store.db:
                store.db.execute('INSERT INTO teachers VALUES(?,?,?,?)',
                                 (teacher['id'], teacher['username'], password, time.time()))
        except sqlite3.IntegrityError:
            raise HTTPException(409, '该用户名已被注册。')
        return accounts.new_session(request, response, teacher)

    @app.post('/v1/auth/login')
    def login(value: Credentials, request: Request, response: Response):
        accounts.same_origin(request)
        accounts.limit(request, 'login', value.username)
        with store.lock:
            row = store.db.execute('SELECT * FROM teachers WHERE username=?', (value.username,)).fetchone()
        valid = password_matches(value.password, row['password_hash'] if row else accounts.dummy_hash)
        if not row or not valid:
            raise HTTPException(401, '用户名或密码不正确。')
        with store.lock, store.db:
            store.db.execute('DELETE FROM auth_attempts WHERE bucket=?', ('login:user:'+value.username,))
            ip=request.client.host if request.client else 'unknown'
            store.db.execute('DELETE FROM auth_attempts WHERE rowid=(SELECT rowid FROM auth_attempts WHERE bucket=? ORDER BY created DESC LIMIT 1)', ('login:ip:'+ip,))
        return accounts.new_session(request, response, dict(row))

    @app.get('/v1/auth/me')
    def me(request: Request):
        current = accounts.session(request)
        return {'user':{'id':current['teacher_id'], 'username':current['username']}, 'csrfToken':current['csrf']}

    @app.post('/v1/auth/logout')
    def logout(request: Request, response: Response):
        current = accounts.session(request)
        with store.lock, store.db:
            store.db.execute('DELETE FROM teacher_sessions WHERE token=?', (current['token'],))
        response.delete_cookie(COOKIE, path='/')
        return {'ok':True}

    @app.post('/v1/auth/password')
    def change_password(value: PasswordChange, request: Request, response: Response):
        current = accounts.session(request)
        accounts.limit(request, 'password', current['username'])
        with store.lock:
            teacher = dict(store.db.execute('SELECT * FROM teachers WHERE id=?', (current['teacher_id'],)).fetchone())
        if not password_matches(value.currentPassword, teacher['password_hash']):
            raise HTTPException(401, '当前密码不正确。')
        updated = password_hash(value.newPassword)
        with store.lock, store.db:
            if store.db.execute('UPDATE teachers SET password_hash=? WHERE id=? AND password_hash=?',
                                (updated, teacher['id'], teacher['password_hash'])).rowcount != 1:
                raise HTTPException(409, '密码已变更，请重新登录。')
            store.db.execute('DELETE FROM teacher_sessions WHERE teacher_id=?', (teacher['id'],))
        teacher['password_hash']=updated
        return accounts.new_session(request, response, teacher)

    @app.post('/v1/auth/claim-legacy')
    def claim_legacy(value: LegacyClaim, request: Request):
        current = accounts.session(request)
        accounts.limit(request, 'migration', current['username'])
        previous = hashed(value.credential)
        with store.lock, store.db:
            if not store.authorized(value.credential):
                raise HTTPException(403, '旧版凭证无效。')
            existing = store.db.execute('SELECT teacher_id FROM legacy_claims WHERE owner=?', (previous,)).fetchone()
            if existing and existing[0] != current['teacher_id']:
                raise HTTPException(409, '这份旧版数据已迁移到其他账号。')
            count = store.db.execute('UPDATE spaces SET owner=? WHERE owner=?',
                                    ('user:'+current['teacher_id'], previous)).rowcount
            store.db.execute('INSERT OR IGNORE INTO legacy_claims VALUES(?,?)', (previous, current['teacher_id']))
            return {'migratedGroups':count}

    return owner


def main():
    """Local operator recovery; never requires putting a password on the command line."""
    import argparse
    import getpass
    from pathlib import Path
    parser = argparse.ArgumentParser(description='Reset a teacher password on this server')
    parser.add_argument('username')
    parser.add_argument('--data-dir', type=Path, required=True)
    args = parser.parse_args()
    path = args.data_dir.expanduser().resolve() / 'autominutes.sqlite3'
    if not path.is_file():
        parser.error('Data directory does not contain an AutoMinutes database')
    password = getpass.getpass('New password (10–128 characters): ')
    if not 10 <= len(password) <= 128 or password != getpass.getpass('Confirm new password: '):
        parser.error('Passwords must match and be 10–128 characters long')
    encoded = password_hash(password)
    with sqlite3.connect(path) as db:
        row = db.execute('SELECT id FROM teachers WHERE username=?', (args.username.lower(),)).fetchone()
        if not row:
            parser.error('Teacher account not found')
        db.execute('UPDATE teachers SET password_hash=? WHERE id=?', (encoded, row[0]))
        db.execute('DELETE FROM teacher_sessions WHERE teacher_id=?', (row[0],))
    print('Password reset. All sessions for this teacher have been revoked.')


if __name__ == '__main__':
    main()
