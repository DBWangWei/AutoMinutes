"""Persisted transcription queue and access-controlled capture transcripts."""
import json
from uuid import UUID
from fastapi import Depends, HTTPException


def initialize(db):
    db.execute('''CREATE TABLE IF NOT EXISTS capture_transcripts(
        capture_id TEXT PRIMARY KEY, status TEXT NOT NULL, result TEXT,
        error TEXT, updated REAL NOT NULL DEFAULT 0)''')


def read(db, cid):
    row=db.execute('SELECT status,result,error,updated FROM capture_transcripts WHERE capture_id=?',(str(cid),)).fetchone()
    if not row:return {'status':'queued','segments':[]}
    return {**(json.loads(row[1]) if row[1] else {}),'status':row[0],'error':row[2],'updatedAt':row[3]}


def retry(db,cid):
    db.execute("DELETE FROM capture_transcripts WHERE capture_id=? AND status='failed'",(str(cid),))
    return read(db,cid)


def install(router,store,member,owner_credential,owned):
    with store.lock,store.db:initialize(store.db)
    def check(cid,mid=None,sid=None):
        row=store.db.execute('SELECT member_id,space_id,data FROM captures WHERE id=?',(str(cid),)).fetchone()
        if not row or (mid is not None and row[0]!=mid) or (sid is not None and row[1]!=str(sid)):
            raise HTTPException(404,'Recording not found')
        data=json.loads(row[2])
        if data['status']=='deleted':raise HTTPException(410,'Recording deleted')
        return data
    def value(data):
        if data['status']!='received':return {'status':'awaiting_upload','segments':[]}
        return read(store.db,data['id'])
    @router.get('/captures/{capture_id}/transcript')
    def student(capture_id:UUID,current=Depends(member)):
        with store.lock:return value(check(capture_id,mid=current['id']))
    @router.post('/captures/{capture_id}/transcript/retry')
    def student_retry(capture_id:UUID,current=Depends(member)):
        with store.lock,store.db:
            data=check(capture_id,mid=current['id']);retry(store.db,capture_id);return value(data)
    @router.get('/{space_id}/captures/{capture_id}/transcript')
    def teacher(space_id:UUID,capture_id:UUID,owner=Depends(owner_credential)):
        with store.lock:
            owned(space_id,owner);return value(check(capture_id,sid=space_id))
    @router.post('/{space_id}/captures/{capture_id}/transcript/retry')
    def teacher_retry(space_id:UUID,capture_id:UUID,owner=Depends(owner_credential)):
        with store.lock,store.db:
            owned(space_id,owner);data=check(capture_id,sid=space_id);retry(store.db,capture_id);return value(data)
