import hashlib
from types import SimpleNamespace
from uuid import uuid4

from fastapi.testclient import TestClient

from autominutes.api import create_app
from autominutes.asr_worker import finish, queued_live_part, transcribe_live_part


def test_live_transcript_is_opt_in_private_and_replaced_by_final_text(tmp_path):
    app = create_app(tmp_path, start_worker=False, pairing_code='receiver')
    with TestClient(app) as client:
        owner = {'Authorization': 'Bearer ' + client.post('/v1/pair', json={
            'code': 'receiver', 'deviceName': 'teacher'
        }).json()['deviceToken']}
        group = client.post('/v1/spaces', headers=owner, json={'title': 'Class'}).json()
        group_id = group['id']

        def member():
            token = client.post('/v1/spaces/join', json={
                'invitation': group['groups'][0]['invitation'], 'deviceName': 'student'
            }).json()['deviceToken']
            return {'Authorization': 'Bearer ' + token}

        student, another = member(), member()
        db = app.state.service.db
        audio = b'fixture'

        def create_part(opt_in):
            cid = str(uuid4())
            record = {'id': cid, 'title': 'Recording', 'createdAt': '2026-12-02T00:00:00Z',
                      'liveUpload': True, 'liveTranscript': opt_in}
            assert client.post('/v1/spaces/captures', headers=student, json=record).status_code == 200
            base = f'/v1/spaces/captures/{cid}'
            part = {'index': 0, 'sizeBytes': len(audio), 'sha256': hashlib.sha256(audio).hexdigest(),
                    'durationMs': 4000, 'extension': '3gp'}
            assert client.post(base+'/parts', headers=student, json=part).status_code == 200
            assert client.put(base+'/parts/0', headers=student, content=audio).status_code == 200
            return cid, base

        _, ordinary = create_part(False)
        assert client.get(ordinary+'/transcript', headers=student).json()['status'] == 'awaiting_upload'
        assert queued_live_part(db) is None

        cid, base = create_part(True)
        path = base+'/transcript'
        assert client.get(path, headers=student).json()['status'] == 'live'
        assert client.get(path, headers=another).status_code == 404
        row = queued_live_part(db)
        assert row[0] == cid
        model = SimpleNamespace(transcribe=lambda *a, **k: (
            [SimpleNamespace(start=0.2, end=1.2, text='试播字幕')], None))
        transcribe_live_part(db, tmp_path, model, lambda *a, **k: None, row)
        live = client.get(path, headers=student).json()
        assert live['segments'][0]['text'] == '试播字幕'
        assert client.get(path, headers=student, params={'since': live['updatedAt']}).json()['unchanged']
        teacher = f'/v1/spaces/{group_id}/captures/{cid}'
        assert client.get(teacher+'/transcript', headers=owner).json() == live
        assert client.get(teacher+'/parts/0/audio', headers=owner).content == audio
        assert client.post(base+'/complete', json={'partCount': 1}, headers=student).status_code == 200
        assert client.get(path, headers=student).json()['status'] == 'live'
        with db:
            db.execute("INSERT INTO capture_transcripts(capture_id,status) VALUES(?,'running')", (cid,))
        finish(db, cid, 'ready', {'text': '最终稿', 'segments': []})
        assert client.get(path, headers=student).json()['text'] == '最终稿'
        assert queued_live_part(db) is None
        assert client.delete(base, headers=student).status_code == 200
        assert client.get(path, headers=student).status_code == 410
