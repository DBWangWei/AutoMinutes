"""Persisted transcription queue and access-controlled capture transcripts."""
import json
import time
from uuid import UUID
from fastapi import Depends, HTTPException, Query, Response
from pydantic import BaseModel, ConfigDict, Field, model_validator


def initialize(db):
    db.execute('''CREATE TABLE IF NOT EXISTS capture_transcripts(
        capture_id TEXT PRIMARY KEY, status TEXT NOT NULL, result TEXT,
        error TEXT, updated REAL NOT NULL DEFAULT 0)''')
    db.execute('''CREATE TABLE IF NOT EXISTS capture_live_transcripts(
        capture_id TEXT NOT NULL, part_index INTEGER NOT NULL, segments TEXT NOT NULL,
        updated REAL NOT NULL, PRIMARY KEY(capture_id,part_index))''')
    db.execute('''CREATE TABLE IF NOT EXISTS capture_stream_state(
        capture_id TEXT PRIMARY KEY, next_part INTEGER NOT NULL, finalized INTEGER NOT NULL,
        segments TEXT NOT NULL, model TEXT NOT NULL, updated REAL NOT NULL)''')


def read(db, cid, since=None):
    if since is not None:
        version=db.execute('SELECT status,updated FROM capture_transcripts WHERE capture_id=?',(str(cid),)).fetchone()
        if version and version[0]=='ready' and version[1]==since:
            return {'status':'ready','updatedAt':version[1],'unchanged':True}
    row=db.execute('SELECT status,result,error,updated FROM capture_transcripts WHERE capture_id=?',(str(cid),)).fetchone()
    if not row:return {'status':'queued','segments':[]}
    return {**(json.loads(row[1]) if row[1] else {}),'status':row[0],'error':row[2],'updatedAt':row[3]}


def for_capture(db, data, since=None):
    if data['status'] == 'received':
        final = read(db, data['id'], since)
        if final['status'] in ('ready', 'failed') or not data.get('liveTranscript'):
            return final
    elif not data.get('liveTranscript'):
        return {'status': 'awaiting_upload', 'segments': []}
    stream = db.execute('SELECT segments,model,updated FROM capture_stream_state WHERE capture_id=?',
                        (data['id'],)).fetchone()
    if stream:
        if stream[2] == since:
            return {'status': 'live', 'updatedAt': stream[2], 'unchanged': True}
        return {'status': 'live', 'updatedAt': stream[2], 'model': stream[1],
                'segments': json.loads(stream[0]), 'timing': 'approximate'}
    version = db.execute('SELECT max(updated) FROM capture_live_transcripts WHERE capture_id=?',
                         (data['id'],)).fetchone()[0] or 0
    if version == since:
        return {'status': 'live', 'updatedAt': version, 'unchanged': True}
    rows = db.execute('SELECT segments FROM capture_live_transcripts WHERE capture_id=? ORDER BY part_index',
                      (data['id'],))
    return {'status': 'live', 'updatedAt': version,
            'segments': [segment for row in rows for segment in json.loads(row[0])]}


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
    def value(data,since=None):
        return for_capture(store.db,data,since)
    @router.get('/captures/{capture_id}/transcript')
    def student(capture_id:UUID,response:Response,since:float|None=Query(None,ge=0,allow_inf_nan=False),current=Depends(member)):
        response.headers['Cache-Control']='no-store'
        with store.lock:return value(check(capture_id,mid=current['id']),since)
    @router.post('/captures/{capture_id}/transcript/retry')
    def student_retry(capture_id:UUID,current=Depends(member)):
        with store.lock,store.db:
            data=check(capture_id,mid=current['id']);retry(store.db,capture_id);return value(data)
    @router.get('/{space_id}/captures/{capture_id}/transcript')
    def teacher(space_id:UUID,capture_id:UUID,response:Response,since:float|None=Query(None,ge=0,allow_inf_nan=False),owner=Depends(owner_credential)):
        response.headers['Cache-Control']='no-store'
        with store.lock:
            owned(space_id,owner);return value(check(capture_id,sid=space_id),since)
    @router.post('/{space_id}/captures/{capture_id}/transcript/retry')
    def teacher_retry(space_id:UUID,capture_id:UUID,owner=Depends(owner_credential)):
        with store.lock,store.db:
            owned(space_id,owner);data=check(capture_id,sid=space_id);retry(store.db,capture_id);return value(data)


class TranscriptSegment(BaseModel):
    model_config=ConfigDict(extra='forbid',allow_inf_nan=False)
    start:float=Field(ge=0,description='Start time in seconds')
    end:float=Field(gt=0,description='End time in seconds')
    speaker:str|None=Field(default=None,max_length=200,description='Display name, or null if unknown')
    text:str=Field(min_length=1,max_length=20000)

    @model_validator(mode='after')
    def interval(self):
        if self.end<=self.start:raise ValueError('end must be greater than start')
        if not self.text.strip():raise ValueError('text must not be blank')
        return self


def update(db,recording,segments,editor):
    cid=recording['id'];current=read(db,cid)
    if recording['status']!='received' or current['status']!='ready':
        raise ValueError('Wait for transcription to finish before editing')
    duration=max(current.get('duration',0),sum(p.get('durationMs',0) for p in recording['parts'])/1000)
    values=[s.model_dump() for s in segments]
    if any(s['end']>duration+0.1 for s in values):raise ValueError('Segment exceeds audio duration')
    if any(a['start']>b['start'] for a,b in zip(values,values[1:])):raise ValueError('Segments must be sorted by start time')
    if sum(len(s['text']) for s in values)>2_000_000:raise ValueError('Transcript is too large')
    stamp=max(time.time(),current.get('updatedAt',0)+0.000001)
    result={k:v for k,v in current.items() if k not in ('status','error','updatedAt','unchanged')}
    result.update(segments=values,text='\n'.join(s['text'].strip() for s in values),
                  speakerCount=len({s['speaker'] for s in values if s['speaker']}),edited=True,editedBy=editor)
    db.execute('UPDATE capture_transcripts SET result=?,updated=? WHERE capture_id=?',(json.dumps(result,ensure_ascii=False),stamp,cid))
    from .store import now
    db.execute('INSERT INTO capture_events(space_id,capture_id,kind,part_index,created) VALUES(?,?,?,?,?)',(recording['spaceId'],cid,'transcript_updated',None,now()))
    return {'recordingId':cid,'status':'ready','updatedAt':stamp,'segmentCount':len(values)}
