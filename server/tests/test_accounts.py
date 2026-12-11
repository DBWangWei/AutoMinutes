from contextlib import closing
import hashlib
import time
from uuid import uuid4
from fastapi.testclient import TestClient
from autominutes.api import create_app
from autominutes.accounts import COOKIE, hashed

PASSWORD='testing-password-123'

def register(client,name):
    r=client.post('/v1/auth/register',json={'username':name,'password':PASSWORD})
    assert r.status_code==200,r.text
    client.headers['X-CSRF-Token']=r.json()['csrfToken']
    return r.json()


def test_teacher_accounts_own_their_groups_and_audio(tmp_path):
    app=create_app(tmp_path,start_worker=False)
    app.state.connection={'origin':'https://school.example','fingerprint':None}
    with TestClient(app,base_url='https://school.example') as alice, closing(TestClient(app,base_url='https://school.example')) as bob, closing(TestClient(app)) as student:
        a=register(alice,'TeacherA');register(bob,'TeacherB')
        assert a['user']['username']=='teachera'
        group=alice.post('/v1/spaces',json={'title':'Private lab'}).json();root='/v1/spaces/'+group['id']
        assert alice.get('/v1/connection').status_code==200
        assert bob.get('/v1/spaces').json()['spaces']==[]
        for method,path,body in [('get',root,None),('get',root+'/context',None),('get',root+'/captures',None),('patch',root,{'title':'stolen'}),('delete',root,None),('post',root+'/invitations',{}),('post',root+'/agent-token',{}),('post','/v1/spaces',{'title':'foreign child','parentId':group['id']})]:
            kwargs={'json':body} if body is not None else {}
            assert getattr(bob,method)(path,**kwargs).status_code==404,(method,path)
        joined=student.post('/v1/spaces/join',json={'invitation':group['groups'][0]['invitation'],'deviceName':'phone'}).json()
        student.headers['Authorization']='Bearer '+joined['deviceToken']
        cid=str(uuid4());capture='/v1/spaces/captures/'+cid;payload=b'original audio fixture'
        assert student.post('/v1/spaces/captures',json={'id':cid,'title':'Meeting','createdAt':'2026-12-01T00:00:00Z'}).status_code==200
        student.post(capture+'/parts',json={'index':0,'sizeBytes':len(payload),'sha256':hashlib.sha256(payload).hexdigest(),'durationMs':1000})
        assert student.put(capture+'/parts/0',content=payload).status_code==200
        audio=root+'/captures/'+cid+'/parts/0/audio'
        assert alice.get(audio).content==payload
        assert bob.get(audio).status_code==404
        assert bob.delete(root+'/captures/'+cid).status_code==404
        assert alice.get(root+'/context').json()['recordings'][0]['id']==cid
        assert student.get('/v1/spaces').status_code==401
        # Account sessions never open the old shared-directory APIs.
        assert alice.get('/v1/entries').status_code==410
        assert student.post('/v1/pair',json={'code':app.state.pairing_code,'deviceName':'old'}).status_code==410
        assert alice.delete(root+'/captures/'+cid).status_code==200
        assert not alice.get(root+'/context').json()['recordings']


def test_sessions_csrf_expiry_logout_and_password_change(tmp_path):
    app=create_app(tmp_path,start_worker=False)
    with TestClient(app,base_url='https://school.example') as client, closing(TestClient(app,base_url='https://school.example')) as other:
        data=register(client,'teacher');cookie=client.cookies.get(COOKIE)
        row=app.state.service.db.execute('SELECT * FROM teachers').fetchone()
        assert row['password_hash'].startswith('scrypt$') and PASSWORD not in row['password_hash']
        assert app.state.service.db.execute('SELECT token FROM teacher_sessions').fetchone()[0]==hashed(cookie)
        assert client.get('/v1/auth/me').json()['user']==data['user']
        csrf=client.headers.pop('X-CSRF-Token')
        assert client.post('/v1/spaces',json={'title':'no csrf'}).status_code==403
        client.headers['X-CSRF-Token']=csrf
        assert client.post('/v1/spaces',json={'title':'cross-site'},headers={'Origin':'https://evil.example'}).status_code==403
        login=other.post('/v1/auth/login',json={'username':'teacher','password':PASSWORD})
        assert login.status_code==200
        assert 'HttpOnly' in login.headers['set-cookie'] and 'Secure' in login.headers['set-cookie'] and 'SameSite=strict' in login.headers['set-cookie']
        old_csrf=csrf
        changed=client.post('/v1/auth/password',json={'currentPassword':PASSWORD,'newPassword':'new-testing-password'})
        assert changed.status_code==200
        assert other.get('/v1/auth/me').status_code==401
        assert client.post('/v1/spaces',json={'title':'old csrf'}).status_code==403
        client.headers['X-CSRF-Token']=changed.json()['csrfToken']
        assert client.post('/v1/auth/logout').status_code==200
        assert client.get('/v1/auth/me').status_code==401
        assert client.post('/v1/auth/login',json={'username':'teacher','password':PASSWORD}).status_code==401
        r=client.post('/v1/auth/login',json={'username':'teacher','password':'new-testing-password'});assert r.status_code==200
        with app.state.service.lock,app.state.service.db:
            app.state.service.db.execute('UPDATE teacher_sessions SET expires=?',(time.time()-1,))
        assert client.get('/v1/auth/me').status_code==401


def test_registration_limits_and_legacy_claim(tmp_path):
    app=create_app(tmp_path,start_worker=False)
    receiver=app.state.service.receiver_token()
    with TestClient(app) as old, closing(TestClient(app)) as first, closing(TestClient(app)) as second:
        old.headers['Authorization']='Bearer '+receiver
        group=old.post('/v1/spaces',json={'title':'Existing group'}).json()
        member=old.post('/v1/spaces/join',json={'invitation':group['groups'][0]['invitation'],'deviceName':'existing phone'}).json()
        register(first,'first');register(second,'second')
        assert first.get('/v1/spaces').json()['spaces']==[]
        assert old.get('/v1/spaces').status_code==401
        assert first.post('/v1/auth/claim-legacy',json={'credential':'x'*32}).status_code==403
        assert first.post('/v1/auth/claim-legacy',json={'credential':receiver}).json()['migratedGroups']==1
        assert first.get('/v1/spaces').json()['spaces'][0]['id']==group['id']
        assert second.get('/v1/spaces').json()['spaces']==[]
        assert second.post('/v1/auth/claim-legacy',json={'credential':receiver}).status_code==409
        assert first.post('/v1/auth/claim-legacy',json={'credential':receiver}).json()['migratedGroups']==0
        old.headers['Authorization']='Bearer '+member['deviceToken']
        assert old.get('/v1/spaces/membership').json()['status']=='joined'
        assert second.post('/v1/auth/register',json={'username':'FIRST','password':PASSWORD}).status_code==409
        for _ in range(10):
            assert second.post('/v1/auth/login',json={'username':'missing','password':PASSWORD}).status_code==401
        assert second.post('/v1/auth/login',json={'username':'missing','password':PASSWORD}).status_code==429
        assert second.post('/v1/auth/register',headers={'Origin':'https://evil.example'},json={'username':'evil','password':PASSWORD}).status_code==403


def test_sessions_survive_restart_and_registration_can_close(tmp_path,monkeypatch):
    app=create_app(tmp_path,start_worker=False)
    with TestClient(app) as client:
        register(client,'teacher');cookie=client.cookies.get(COOKIE)
    restarted=create_app(tmp_path,start_worker=False)
    with TestClient(restarted) as client:
        client.cookies.set(COOKIE,cookie)
        assert client.get('/v1/auth/me').json()['user']['username']=='teacher'
        monkeypatch.setenv('AUTOMINUTES_ALLOW_REGISTRATION','false')
        assert client.post('/v1/auth/register',json={'username':'newteacher','password':PASSWORD}).status_code==403
        assert client.post('/v1/auth/login',json={'username':'teacher','password':PASSWORD}).status_code==200


def test_operator_password_reset_preserves_ownership(tmp_path,monkeypatch):
    from autominutes.accounts import main
    app=create_app(tmp_path,start_worker=False)
    with TestClient(app) as client:
        register(client,'teacher')
        group=client.post('/v1/spaces',json={'title':'Preserved'}).json()
        monkeypatch.setattr('sys.argv',['accounts','teacher','--data-dir',str(tmp_path)])
        monkeypatch.setattr('getpass.getpass',lambda _: 'operator-reset-password')
        main()
        assert client.get('/v1/auth/me').status_code==401
        assert client.post('/v1/auth/login',json={'username':'teacher','password':PASSWORD}).status_code==401
        response=client.post('/v1/auth/login',json={'username':'teacher','password':'operator-reset-password'})
        assert response.status_code==200
        assert client.get('/v1/spaces').json()['spaces'][0]['id']==group['id']
