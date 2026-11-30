"""Space invitations and scoped membership, separate from legacy pairing."""
import hashlib
import json
import secrets
import time
from uuid import UUID, uuid4

from fastapi import APIRouter, Depends, HTTPException
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from pydantic import Field

from .models import Model
from .live_audio import install_live_audio


def hashed(value):
    return hashlib.sha256(value.encode()).hexdigest()


class SpaceInput(Model):
    title: str = Field(min_length=1, max_length=160)
    groups: list[str] = Field(default_factory=list, max_length=50)


class JoinInput(Model):
    invitation: str = Field(min_length=20, max_length=200)
    deviceName: str = Field(min_length=1, max_length=100)


class DiscussionInput(Model):
    id: UUID
    title: str = Field(min_length=1, max_length=160)


class HeartbeatInput(Model):
    state: str = Field(pattern=r"^(idle|recording|paused|uploading|finished)$")
    recordedMs: int = Field(ge=0, le=7203000)


def install_spaces(app, store):
    with store.lock, store.db:
        store.db.executescript('''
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
    router = APIRouter(prefix="/v1/spaces")
    bearer = HTTPBearer(auto_error=False)

    def owner_credential(credentials: HTTPAuthorizationCredentials | None = Depends(bearer)):
        if not credentials or not store.authorized(credentials.credentials):
            raise HTTPException(401, "Receiver pairing required")
        return hashed(credentials.credentials)

    def member_identity(credentials: HTTPAuthorizationCredentials | None = Depends(bearer)):
        with store.lock:
            row = store.db.execute('''SELECT m.*, c.closed FROM space_members m
              JOIN space_groups g ON g.id=m.group_id
              JOIN spaces c ON c.id=g.space_id WHERE m.token=?''',
              (hashed(credentials.credentials) if credentials else "",)).fetchone()
            if not row:
                raise HTTPException(401, "Join a space first")
            return dict(row)

    def member(current=Depends(member_identity)):
        if current["closed"]:
            raise HTTPException(409, "Space is closed")
        return current

    def owned(space_id, owner):
        row = store.db.execute("SELECT * FROM spaces WHERE id=? AND owner=?", (str(space_id), owner)).fetchone()
        if not row:
            raise HTTPException(404, "Space not found")
        return dict(row)

    @router.post("")
    def create(value: SpaceInput, owner=Depends(owner_credential)):
        names = [name.strip() for name in value.groups]
        if any(not name or len(name) > 100 for name in names) or len(set(names)) != len(names):
            raise HTTPException(422, "Group names must be nonempty, unique, and at most 100 characters")
        cid = str(uuid4())
        groups = []
        with store.lock, store.db:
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
              JOIN spaces c ON c.id=g.space_id WHERE invitation=?''', (hashed(value.invitation),)).fetchone()
            if not group or group["closed"]:
                raise HTTPException(401, "Invitation is invalid or space is closed")
            token, mid = secrets.token_urlsafe(40), str(uuid4())
            store.db.execute("INSERT INTO space_members VALUES(?,?,?,?,?,?)",
                             (hashed(token), mid, group["id"], value.deviceName, time.time(), '{}'))
            discussion=store.db.execute("SELECT d.id,d.title FROM invitation_discussions i JOIN discussions d ON d.id=i.discussion_id WHERE i.invitation=?", (hashed(value.invitation),)).fetchone()
            return {"discussionId":discussion["id"] if discussion else None,"discussionTitle":discussion["title"] if discussion else None,"deviceToken": token, "memberId": mid, "spaceId": group["space_id"],
                    "spaceTitle": group["title"], "groupId": group["id"] if group["name"] else None, "groupName": group["name"] or None}

    @router.post("/heartbeat")
    def heartbeat(value: HeartbeatInput, current=Depends(member)):
        with store.lock, store.db:
            store.db.execute("UPDATE space_members SET heartbeat=?,progress=? WHERE id=?",
                             (time.time(), value.model_dump_json(), current["id"]))
        return {"ok": True}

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
                "SELECT id,title,created,closed FROM spaces WHERE owner=? ORDER BY created DESC", (owner,)).fetchall()]}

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

    install_live_audio(router, store, member_identity, owner_credential, owned)
    app.include_router(router)
