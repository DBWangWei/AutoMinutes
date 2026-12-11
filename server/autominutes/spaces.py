"""Space invitations and scoped membership, separate from legacy pairing."""
import hashlib
import json
import secrets
import time
import os
from cryptography.fernet import Fernet
from uuid import UUID, uuid4

from fastapi import APIRouter, Depends, HTTPException
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from pydantic import Field

from .models import Model
from .live_audio import install_live_audio


def hashed(value):
    return hashlib.sha256(value.encode()).hexdigest()


class RenameInput(Model):
    title: str = Field(min_length=1, max_length=160)


class SpaceInput(Model):
    parentId: UUID | None = None
    title: str = Field(min_length=1, max_length=160)
    groups: list[str] = Field(default_factory=list, max_length=50)


class JoinInput(Model):
    resumeTokens: list[str] = Field(default_factory=list, max_length=200)
    invitation: str = Field(min_length=20, max_length=200)
    deviceName: str = Field(min_length=1, max_length=100)


class DiscussionInput(Model):
    id: UUID
    title: str = Field(min_length=1, max_length=160)


class HeartbeatInput(Model):
    captureId: UUID | None = None
    state: str = Field(pattern=r"^(idle|recording|paused|uploading|finished)$")
    recordedMs: int = Field(ge=0, le=7203000)


def install_spaces(app, store, owner_credential):
    with store.lock, store.db:
        store.db.executescript('''
        CREATE TABLE IF NOT EXISTS group_invites(hash TEXT PRIMARY KEY, group_id TEXT NOT NULL, encrypted TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS group_parents(id TEXT PRIMARY KEY, parent_id TEXT);
        CREATE TABLE IF NOT EXISTS deleted_spaces(id TEXT PRIMARY KEY);
        CREATE TABLE IF NOT EXISTS spaces(id TEXT PRIMARY KEY, owner TEXT NOT NULL,
          title TEXT NOT NULL, created REAL NOT NULL, closed INTEGER NOT NULL DEFAULT 0);
        CREATE TABLE IF NOT EXISTS space_groups(id TEXT PRIMARY KEY, space_id TEXT NOT NULL,
          name TEXT NOT NULL, invitation TEXT UNIQUE NOT NULL);
        CREATE TABLE IF NOT EXISTS invitation_discussions(invitation TEXT PRIMARY KEY, discussion_id TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS discussions(id TEXT PRIMARY KEY, space_id TEXT NOT NULL,
          title TEXT NOT NULL, created REAL NOT NULL);
        CREATE TABLE IF NOT EXISTS space_members(token TEXT PRIMARY KEY, id TEXT UNIQUE NOT NULL,
          group_id TEXT NOT NULL, device TEXT NOT NULL, heartbeat REAL, progress TEXT);
        ''')
    with store.lock, store.db:
        store.db.execute('CREATE TABLE IF NOT EXISTS departed_members(member_id TEXT PRIMARY KEY, departed REAL NOT NULL)')
    with store.lock:
        key_path=store.directory/"invitation-key"
        if not key_path.exists():
            fd=os.open(key_path,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
            with os.fdopen(fd,"wb") as output: output.write(Fernet.generate_key())
        cipher=Fernet(key_path.read_bytes())
    router = APIRouter(prefix="/v1/spaces")
    bearer = HTTPBearer(auto_error=False)

    def member_identity(credentials: HTTPAuthorizationCredentials | None = Depends(bearer)):
        with store.lock:
            row = store.db.execute('''SELECT m.*, c.closed FROM space_members m
              JOIN space_groups g ON g.id=m.group_id
              JOIN spaces c ON c.id=g.space_id WHERE m.token=?''',
              (hashed(credentials.credentials) if credentials else "",)).fetchone()
            if not row:
                raise HTTPException(401, "Join a space first")
            result=dict(row)
            result["left"]=bool(store.db.execute("SELECT 1 FROM departed_members WHERE member_id=?",(result["id"],)).fetchone())
            result["deleted"]=bool(store.db.execute("SELECT 1 FROM deleted_spaces d JOIN space_groups g ON d.id=g.space_id WHERE g.id=?",(result["group_id"],)).fetchone())
            return result

    def member(current=Depends(member_identity)):
        if current["closed"]:
            raise HTTPException(409, "Space is closed")
        return current

    def owned(space_id, owner):
        row = store.db.execute("SELECT * FROM spaces WHERE id=? AND owner=?", (str(space_id), owner)).fetchone()
        if not row or store.db.execute("SELECT 1 FROM deleted_spaces WHERE id=?",(str(space_id),)).fetchone():
            raise HTTPException(404, "Space not found")
        return dict(row)

    @router.post("")
    def create(value: SpaceInput, owner=Depends(owner_credential)):
        if not value.title.strip(): raise HTTPException(422,"Name is required")
        value.title=value.title.strip()
        names = [name.strip() for name in value.groups]
        if any(not name or len(name) > 100 for name in names) or len(set(names)) != len(names):
            raise HTTPException(422, "Group names must be nonempty, unique, and at most 100 characters")
        cid = str(uuid4())
        groups = []
        with store.lock, store.db:
            if value.parentId:
                parent=owned(value.parentId,owner)
                if parent["closed"]: raise HTTPException(409,"Parent group is closed")
            store.db.execute("INSERT INTO group_parents VALUES(?,?)",(cid,str(value.parentId) if value.parentId else None))
            store.db.execute("INSERT INTO spaces VALUES(?,?,?,?,0)", (cid, owner, value.title, time.time()))
            for name in names or [""]:
                gid, invitation = str(uuid4()), secrets.token_urlsafe(32)
                store.db.execute("INSERT INTO space_groups VALUES(?,?,?,?)", (gid, cid, name, hashed(invitation)))
                groups.append({"id": gid, "name": name or None, "invitation": invitation})
        return {"id": cid, "title": value.title, "groups": groups}

    @router.post("/join")
    def join(value: JoinInput):
        with store.lock, store.db:
            group = store.db.execute('''SELECT g.*, c.title, c.closed FROM space_groups g
              JOIN spaces c ON c.id=g.space_id WHERE invitation=? OR g.id IN (SELECT group_id FROM group_invites WHERE hash=?)''', (hashed(value.invitation),hashed(value.invitation))).fetchone()
            if not group or group["closed"]:
                raise HTTPException(401, "Invitation is invalid or space is closed")
            token, mid = secrets.token_urlsafe(40), str(uuid4())
            existing=None
            for candidate in value.resumeTokens:
                existing=store.db.execute("SELECT id FROM space_members WHERE token=? AND group_id=?",(hashed(candidate),group["id"])).fetchone()
                if existing:
                    token,mid=candidate,existing["id"]; break
            if not existing:
                store.db.execute("INSERT INTO space_members VALUES(?,?,?,?,?,?)",
                                 (hashed(token), mid, group["id"], value.deviceName, time.time(), '{}'))
            store.db.execute("DELETE FROM departed_members WHERE member_id=?",(mid,))
            discussion=store.db.execute("SELECT d.id,d.title FROM invitation_discussions i JOIN discussions d ON d.id=i.discussion_id WHERE i.invitation=?", (hashed(value.invitation),)).fetchone()
            return {"discussionId":discussion["id"] if discussion else None,"discussionTitle":discussion["title"] if discussion else None,"deviceToken": token, "memberId": mid, "spaceId": group["space_id"],
                    "spaceTitle": group["title"], "groupId": group["id"] if group["name"] else None, "groupName": group["name"] or None}

    @router.post("/heartbeat")
    def heartbeat(value: HeartbeatInput, current=Depends(member)):
        with store.lock, store.db:
            store.db.execute("UPDATE space_members SET heartbeat=?,progress=? WHERE id=?",
                             (time.time(), value.model_dump_json(), current["id"]))
        return {"ok": True}

    @router.post("/membership/leave")
    def leave(current=Depends(member_identity)):
        with store.lock, store.db:
            if store.db.execute("SELECT 1 FROM captures WHERE member_id=? AND json_extract(data,'$.status')='uploading'",(current["id"],)).fetchone():
                raise HTTPException(409, "请先完成或撤回正在进行的上传，再退出组。")
            store.db.execute("INSERT OR REPLACE INTO departed_members VALUES(?,?)",(current["id"],time.time()))
        return {"status":"left"}

    @router.get("/membership")
    def membership(current=Depends(member_identity)):
        with store.lock:
            row=store.db.execute("SELECT s.id,s.title,g.name,t.username FROM space_groups g JOIN spaces s ON s.id=g.space_id LEFT JOIN teachers t ON s.owner='user:'||t.id WHERE g.id=?",(current["group_id"],)).fetchone()
            titles=[row["title"]]; sid=row["id"]
            while True:
                parent=store.db.execute("SELECT s.id,s.title FROM group_parents p JOIN spaces s ON s.id=p.parent_id WHERE p.id=?",(sid,)).fetchone()
                if not parent: break
                titles.insert(0,parent["title"]); sid=parent["id"]
            if row["name"]: titles.append(row["name"])
            return {"memberId":current["id"],"spaceId":row["id"],"path":" / ".join(titles),"teacherName":row["username"],"status":"deleted" if current["deleted"] else "closed" if current["closed"] else "left" if current["left"] else "joined"}

    @router.patch("/{space_id}")
    def rename(space_id: UUID, value: RenameInput, owner=Depends(owner_credential)):
        with store.lock,store.db:
            owned(space_id,owner)
            if not value.title.strip(): raise HTTPException(422,"Name is required")
            store.db.execute("UPDATE spaces SET title=? WHERE id=?",(value.title.strip(),str(space_id)))
            return {"id":str(space_id),"title":value.title.strip()}

    @router.delete("/{space_id}")
    def delete_group(space_id: UUID, owner=Depends(owner_credential)):
        from .live_audio import erase_capture
        with store.lock,store.db:
            owned(space_id,owner)
            ids=[str(space_id)]
            for sid in ids:
                ids.extend(r[0] for r in store.db.execute("SELECT id FROM group_parents WHERE parent_id=?",(sid,)).fetchall())
            for sid in ids:
                for r in store.db.execute("SELECT id FROM captures WHERE space_id=?",(sid,)).fetchall(): erase_capture(store,r[0])
                store.db.execute("INSERT OR IGNORE INTO deleted_spaces VALUES(?)",(sid,))
                store.db.execute("UPDATE spaces SET closed=1 WHERE id=?",(sid,))
                store.db.execute("DELETE FROM space_agents WHERE space_id=?",(sid,))
            return {"deleted":True,"groupCount":len(ids)}

    @router.get("/{space_id}")
    def overview(space_id: UUID, owner=Depends(owner_credential)):
        with store.lock:
            space = owned(space_id, owner)
            groups = []
            for group in store.db.execute("SELECT id,name FROM space_groups WHERE space_id=?", (str(space_id),)).fetchall():
                members = []
                for row in store.db.execute("SELECT id,device,heartbeat,progress FROM space_members WHERE group_id=?", (group["id"],)).fetchall():
                    members.append({"id": row["id"], "deviceName": row["device"], "lastSeen": row["heartbeat"],
                                    "stale": time.time() - row["heartbeat"] > 45,
                                    "reportedProgress": json.loads(row["progress"])})
                groups.append({"id": group["id"] if group["name"] else None, "name": group["name"] or None, "members": members})
            return {"id": space["id"], "title": space["title"], "closed": bool(space["closed"]), "groups": groups}

    @router.get("")
    def list_spaces(owner=Depends(owner_credential)):
        with store.lock:
            return {"spaces": [dict(row) for row in store.db.execute(
                "SELECT s.id,s.title,s.created,s.closed,p.parent_id AS parentId,"
                "(SELECT count(*) FROM captures c WHERE c.space_id=s.id AND json_extract(c.data,'$.status')!='deleted') AS recordingCount "
                "FROM spaces s LEFT JOIN group_parents p ON p.id=s.id WHERE owner=? AND s.id NOT IN (SELECT id FROM deleted_spaces) ORDER BY created", (owner,)).fetchall()]}

    @router.post("/{space_id}/discussions")
    def create_discussion(space_id: UUID, value: DiscussionInput, owner=Depends(owner_credential)):
        with store.lock, store.db:
            space = owned(space_id, owner)
            if space["closed"]:
                raise HTTPException(409, "Space is closed")
            existing = store.db.execute("SELECT * FROM discussions WHERE id=?", (str(value.id),)).fetchone()
            if existing:
                if existing["space_id"] != str(space_id) or existing["title"] != value.title:
                    raise HTTPException(409, "Discussion ID already used")
                return dict(existing)
            store.db.execute("INSERT INTO discussions VALUES(?,?,?,?)", (str(value.id), str(space_id), value.title, time.time()))
            return dict(store.db.execute("SELECT * FROM discussions WHERE id=?", (str(value.id),)).fetchone())

    @router.get("/{space_id}/discussions")
    def discussions(space_id: UUID, owner=Depends(owner_credential)):
        with store.lock:
            owned(space_id, owner)
            return {"discussions": [dict(row) for row in store.db.execute(
                "SELECT * FROM discussions WHERE space_id=? ORDER BY created DESC", (str(space_id),)).fetchall()]}

    @router.get("/{space_id}/invitations")
    def current_invitations(space_id: UUID, owner=Depends(owner_credential)):
        with store.lock,store.db:
            space=owned(space_id,owner)
            if space['closed']: raise HTTPException(409,'Group is closed')
            groups=[]
            for row in store.db.execute('SELECT id,name FROM space_groups WHERE space_id=?',(str(space_id),)).fetchall():
                stored=store.db.execute('SELECT encrypted FROM group_invites WHERE group_id=?',(row['id'],)).fetchone()
                if stored: invitation=cipher.decrypt(stored[0].encode()).decode()
                else:
                    invitation=secrets.token_urlsafe(32)
                    store.db.execute('INSERT INTO group_invites VALUES(?,?,?)',(hashed(invitation),row['id'],cipher.encrypt(invitation.encode()).decode()))
                groups.append({'id':row['id'],'name':row['name'] or None,'invitation':invitation})
            return {'id':str(space_id),'title':space['title'],'groups':groups}

    @router.post("/{space_id}/invitations")
    def rotate_invitations(space_id: UUID, discussionId: UUID | None = None, owner=Depends(owner_credential)):
        with store.lock, store.db:
            space=owned(space_id,owner)
            if space["closed"]:
                raise HTTPException(409,"Space is closed")
            if discussionId and not store.db.execute("SELECT 1 FROM discussions WHERE id=? AND space_id=?",(str(discussionId),str(space_id))).fetchone():
                raise HTTPException(404,"Discussion not found in this space")
            groups=[]
            for row in store.db.execute("SELECT id,name FROM space_groups WHERE space_id=?",(str(space_id),)).fetchall():
                invitation=secrets.token_urlsafe(32)
                store.db.execute("UPDATE space_groups SET invitation=? WHERE id=?",(hashed(invitation),row["id"]))
                store.db.execute("DELETE FROM group_invites WHERE group_id=?",(row["id"],))
                store.db.execute("INSERT INTO group_invites VALUES(?,?,?)",(hashed(invitation),row["id"],cipher.encrypt(invitation.encode()).decode()))
                if discussionId:
                    store.db.execute("INSERT INTO invitation_discussions VALUES(?,?)",(hashed(invitation),str(discussionId)))
                groups.append({"id":row["id"],"name":row["name"] or None,"invitation":invitation})
            return {"id":str(space_id),"title":space["title"],"groups":groups}

    @router.post("/{space_id}/close")
    def close(space_id: UUID, owner=Depends(owner_credential)):
        with store.lock, store.db:
            owned(space_id, owner)
            store.db.execute("UPDATE spaces SET closed=1 WHERE id=?", (str(space_id),))
        return {"closed": True}

    # Temporary personal identity bootstrapped from an existing membership.
    # Personal captures have no space/group and are not visible to group owners.
    with store.lock, store.db:
        store.db.execute("CREATE TABLE IF NOT EXISTS personal_device_sessions(token TEXT PRIMARY KEY, member_id TEXT NOT NULL, expires REAL NOT NULL)")

    @router.post('/personal/authorize')
    def personal_authorize(current=Depends(member_identity)):
        if current['left'] or current['deleted'] or current['closed']:
            raise HTTPException(403,'请使用有效的组认证。')
        token=secrets.token_urlsafe(32)
        with store.lock,store.db:
            store.db.execute('DELETE FROM personal_device_sessions WHERE expires<?',(time.time(),))
            store.db.execute('INSERT INTO personal_device_sessions VALUES(?,?,?)',
                (hashed(token),current['id'],time.time()+30*86400))
        return {'deviceToken':token,'personalId':'personal:'+current['id']}

    def capture_member(credentials: HTTPAuthorizationCredentials | None = Depends(bearer)):
        with store.lock:
            row=store.db.execute("SELECT member_id FROM personal_device_sessions WHERE token=? AND expires>?",
                (hashed(credentials.credentials) if credentials else '',time.time())).fetchone()
        if row:
            return {'id':'personal:'+row['member_id'],'personal':True,'group_id':None}
        return member_identity(credentials)

    install_live_audio(router, store, capture_member, owner_credential, owned)

    app.include_router(router)
