"""Append-only audio delivery, independent of transcription and classroom grouping."""
import json
import os
import tempfile
from datetime import datetime
from pathlib import Path
from uuid import UUID
from typing import Literal

from fastapi import Depends, HTTPException, Request
from fastapi.responses import FileResponse
from pydantic import Field, field_validator

from .models import Model, Part, MAX_AUDIO_BYTES, MAX_DURATION_MS
from .store import digest, now
from .agent_context import install_agent_context


class CaptureInput(Model):
    id: UUID
    title: str = Field(min_length=1, max_length=300)
    createdAt: datetime
    discussionId: UUID | None = None

    @field_validator('createdAt')
    @classmethod
    def timezone_required(cls, value):
        if value.tzinfo is None:
            raise ValueError('createdAt must include timezone')
        return value


class CapturePart(Part):
    extension: Literal["m4a", "mp4", "mp3", "wav", "ogg", "flac", "aac", "webm"] = "m4a"
    durationMs: int = Field(gt=0, le=MAX_DURATION_MS)


class FinishInput(Model):
    partCount: int = Field(ge=1, le=2000)


def install_live_audio(router, store, member, owner_credential, owned):
    with store.lock, store.db:
        store.db.execute('CREATE TABLE IF NOT EXISTS captures(id TEXT PRIMARY KEY, member_id TEXT NOT NULL, space_id TEXT NOT NULL, data TEXT NOT NULL)')

    reader, read_owned = install_agent_context(router, store, owner_credential, owned)

    def get(cid, mid=None):
        row = store.db.execute('SELECT * FROM captures WHERE id=?', (str(cid),)).fetchone()
        if not row or (mid is not None and row['member_id'] != mid):
            raise HTTPException(404, 'Recording not found')
        return json.loads(row['data'])

    def save(value):
        store.db.execute('UPDATE captures SET data=? WHERE id=?', (json.dumps(value), value['id']))

    def directory(cid):
        path = store.directory / 'captures' / str(UUID(str(cid)))
        path.mkdir(parents=True, exist_ok=True, mode=0o700)
        return path

    @router.post('/captures')
    def start(value: CaptureInput, current=Depends(member)):
        metadata = value.model_dump(mode='json')
        with store.lock, store.db:
            existing = store.db.execute('SELECT member_id FROM captures WHERE id=?', (str(value.id),)).fetchone()
            if existing:
                recording = get(value.id, current['id'])
                if any(recording[k] != v for k, v in metadata.items()):
                    raise HTTPException(409, 'Recording metadata differs')
                return recording
            if current['closed']:
                raise HTTPException(409, 'Space is closed; only existing recordings may finish uploading')
            space = store.db.execute('SELECT space_id FROM space_groups WHERE id=?', (current['group_id'],)).fetchone()[0]
            if value.discussionId and not store.db.execute('SELECT 1 FROM discussions WHERE id=? AND space_id=?', (str(value.discussionId), space)).fetchone():
                raise HTTPException(404, 'Discussion not found in this space')
            recording = dict(metadata, memberId=current['id'], spaceId=space, groupId=current['group_id'], parts=[], receivedParts=[], status='uploading', receivedAt=None)
            store.db.execute('INSERT INTO captures VALUES(?,?,?,?)', (str(value.id), current['id'], space, json.dumps(recording)))
            return recording

    @router.get('/captures/{capture_id}')
    def state(capture_id: UUID, current=Depends(member)):
        with store.lock:
            return get(capture_id, current['id'])

    @router.post('/captures/{capture_id}/parts')
    def append(capture_id: UUID, value: CapturePart, current=Depends(member)):
        part = value.model_dump()
        with store.lock, store.db:
            recording = get(capture_id, current['id'])
            parts = recording['parts']
            if value.index < len(parts) and {'extension': 'm4a', **parts[value.index]} == part:
                return recording
            if recording['status'] == 'received' or value.index != len(parts):
                raise HTTPException(409, 'Append the next part; existing manifest is immutable')
            if sum(p['sizeBytes'] for p in parts) + value.sizeBytes > MAX_AUDIO_BYTES or sum(p['durationMs'] for p in parts) + value.durationMs > MAX_DURATION_MS:
                raise HTTPException(422, 'Recording exceeds size or duration limit')
            parts.append(part)
            save(recording)
            return recording

    @router.put('/captures/{capture_id}/parts/{index}')
    async def upload(capture_id: UUID, index: int, request: Request, current=Depends(member)):
        with store.lock:
            recording = get(capture_id, current['id'])
            if index < 0 or index >= len(recording['parts']):
                raise HTTPException(404, 'Declare the audio part first')
            part = recording['parts'][index]
        target = directory(capture_id)
        fd, name = tempfile.mkstemp(dir=target, suffix='.upload')
        temporary = Path(name)
        try:
            size = 0
            with os.fdopen(fd, 'wb') as output:
                async for chunk in request.stream():
                    size += len(chunk)
                    if size > part['sizeBytes']:
                        raise HTTPException(400, 'Audio exceeds declared size')
                    output.write(chunk)
                output.flush()
                os.fsync(output.fileno())
            if size != part['sizeBytes'] or digest(temporary) != part['sha256']:
                raise HTTPException(400, 'Audio size or SHA-256 mismatch')
            with store.lock, store.db:
                recording = get(capture_id, current['id'])
                os.replace(temporary, target / f"part-{index:04d}.{part.get('extension', 'm4a')}")
                dirfd = os.open(target, os.O_RDONLY)
                try:
                    os.fsync(dirfd)
                finally:
                    os.close(dirfd)
                recording['receivedParts'] = sorted(set(recording['receivedParts']) | {index})
                save(recording)
                return recording
        finally:
            temporary.unlink(missing_ok=True)

    @router.post('/captures/{capture_id}/complete')
    def complete(capture_id: UUID, value: FinishInput, current=Depends(member)):
        with store.lock, store.db:
            recording = get(capture_id, current['id'])
            if len(recording['parts']) != value.partCount:
                raise HTTPException(409, 'Final part count differs')
            for part in recording['parts']:
                path = directory(capture_id) / f"part-{part['index']:04d}.{part.get('extension', 'm4a')}"
                if not path.is_file() or path.stat().st_size != part['sizeBytes'] or digest(path) != part['sha256']:
                    raise HTTPException(409, 'Audio incomplete or damaged; resend part')
            recording['status'] = 'received'
            recording['receivedAt'] = recording['receivedAt'] or now()
            save(recording)
            return recording

    @router.get('/{space_id}/captures')
    def received(space_id: UUID, owner=Depends(owner_credential)):
        with store.lock:
            owned(space_id, owner)
            return {'captures': [json.loads(row[0]) for row in store.db.execute('SELECT data FROM captures WHERE space_id=?', (str(space_id),)).fetchall()]}

    @router.get('/{space_id}/captures/{capture_id}/parts/{index}/audio')
    def audio(space_id: UUID, capture_id: UUID, index: int, principal=Depends(reader)):
        with store.lock:
            read_owned(space_id, principal)
            recording = get(capture_id)
            if recording['spaceId'] != str(space_id):
                raise HTTPException(404, 'Recording not found')
            if index not in recording['receivedParts']:
                raise HTTPException(404, 'Audio part not received')
            extension=recording['parts'][index].get('extension', 'm4a')
            path = directory(capture_id) / f'part-{index:04d}.{extension}'
            if not path.is_file():
                raise HTTPException(409, 'Audio part missing')
            mime={'m4a':'audio/mp4','mp4':'audio/mp4','mp3':'audio/mpeg','wav':'audio/wav','ogg':'audio/ogg','flac':'audio/flac','aac':'audio/aac','webm':'audio/webm'}[extension]
            return FileResponse(path, media_type=mime, filename=path.name)
