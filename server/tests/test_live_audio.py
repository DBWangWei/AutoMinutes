import hashlib
import pytest
from uuid import uuid4

from fastapi.testclient import TestClient
from autominutes.api import create_app


@pytest.mark.parametrize("extension,mime", [("m4a", "audio/mp4"), ("mp3", "audio/mpeg")])
def test_live_delivery_retry_isolation_and_finalization(tmp_path, extension, mime):
    app = create_app(tmp_path, start_worker=False, pairing_code='receiver')
    with TestClient(app) as client:
        token = client.post('/v1/pair', json={'code': 'receiver', 'deviceName': 'Mac'}).json()['deviceToken']
        owner = {'Authorization': 'Bearer ' + token}
        space = client.post('/v1/spaces', headers=owner, json={'title': 'Lab'}).json()
        members = []
        for name in ('one', 'two'):
            joined = client.post('/v1/spaces/join', json={'invitation': space['groups'][0]['invitation'], 'deviceName': name}).json()
            members.append({'Authorization': 'Bearer ' + joined['deviceToken']})
        data = {'id': str(uuid4()), 'title': 'Weekly meeting', 'createdAt': '2026-11-30T12:00:00Z'}
        root = '/v1/spaces/captures/' + data['id']
        assert client.post('/v1/spaces/captures', headers=members[0], json=data).status_code == 200
        assert client.post('/v1/spaces/captures', headers=members[0], json=data).status_code == 200
        assert client.get(root, headers=members[1]).status_code == 404
        assert client.post('/v1/spaces/captures', headers=members[1], json=data).status_code == 404
        for index, audio in enumerate((b'first audio fixture', b'second audio fixture')):
            part = {'index': index, 'sizeBytes': len(audio), 'sha256': hashlib.sha256(audio).hexdigest(), 'durationMs': 1000, 'extension': extension}
            assert client.post(root + '/parts', headers=members[0], json=part).status_code == 200
            assert client.post(root + '/parts', headers=members[0], json=part).status_code == 200
            assert client.post(root + '/parts', headers=members[0], json={**part, 'durationMs': 2000}).status_code == 409
            assert client.post(root + '/complete', headers=members[0], json={'partCount': index + 1}).status_code == 409
            assert client.put(root + f'/parts/{index}', headers=members[1], content=audio).status_code == 404
            assert client.put(root + f'/parts/{index}', headers=members[0], content=b'bad').status_code == 400
            for _ in range(2):
                assert client.put(root + f'/parts/{index}', headers=members[0], content=audio).status_code == 200
            teacher_root = '/v1/spaces/' + space['id'] + '/captures'
            assert client.get(teacher_root, headers=owner).json()['captures'][0]['status'] == 'uploading'
            download = client.get(teacher_root + '/' + data['id'] + f'/parts/{index}/audio', headers=owner)
            assert download.content == audio
            assert download.headers['content-type'] == mime
            assert f'.{extension}' in download.headers['content-disposition']
        assert client.post('/v1/spaces/' + space['id'] + '/close', headers=owner).status_code == 200
        assert client.post('/v1/spaces/captures', headers=members[0], json={**data, 'id': str(uuid4())}).status_code == 409
        assert client.post(root + '/complete', headers=members[0], json={'partCount': 1}).status_code == 409
        receipt = client.post(root + '/complete', headers=members[0], json={'partCount': 2}).json()
        assert receipt['status'] == 'received'
        assert receipt['receivedParts'] == [0, 1]
        assert client.post(root + '/complete', headers=members[0], json={'partCount': 2}).json() == receipt
        assert client.post(root + '/parts', headers=members[0], json={**part, 'index': 2}).status_code == 409
        assert client.get(teacher_root, headers=members[0]).status_code == 401
        assert app.state.service.db.execute('SELECT count(*) FROM jobs').fetchone()[0] == 0


def test_agent_scope_context_and_evidence_validation(tmp_path):
    app=create_app(tmp_path,start_worker=False,pairing_code='receiver')
    with TestClient(app) as client:
        token=client.post('/v1/pair',json={'code':'receiver','deviceName':'Mac'}).json()['deviceToken']
        owner={'Authorization':'Bearer '+token}
        space=client.post('/v1/spaces',headers=owner,json={'title':'Lab'}).json()
        other=client.post('/v1/spaces',headers=owner,json={'title':'Private'}).json()
        root='/v1/spaces/'+space['id']
        token=client.post(root+'/agent-token?allowFeedback=true',headers=owner).json()['agentToken']
        agent={'Authorization':'Bearer '+token}
        joined=client.post('/v1/spaces/join',json={'invitation':space['groups'][0]['invitation'],'deviceName':'phone'}).json()
        member={'Authorization':'Bearer '+joined['deviceToken']}
        cid=str(uuid4());audio=b'explicit fixture, not speech'
        capture='/v1/spaces/captures/'+cid
        client.post('/v1/spaces/captures',headers=member,json={'id':cid,'title':'Discussion','createdAt':'2026-11-30T00:00:00Z'})
        client.post(capture+'/parts',headers=member,json={'index':0,'sizeBytes':len(audio),'sha256':hashlib.sha256(audio).hexdigest(),'durationMs':1000})
        feedback={'id':str(uuid4()),'producer':'explicit test fixture','summary':'Test summary, not inference','evidence':[{'partIndex':0,'startMs':0,'endMs':500}], 'questions':[]}
        endpoint=root+'/captures/'+cid+'/feedback'
        assert client.post(endpoint,headers=agent,json=feedback).status_code==422
        client.put(capture+'/parts/0',headers=member,content=audio)
        saved=client.post(endpoint,headers=agent,json=feedback)
        assert saved.status_code==200
        assert client.post(endpoint,headers=agent,json=feedback).json()==saved.json()
        assert client.post(endpoint,headers=agent,json={**feedback,'summary':'Different'}).status_code==409
        assert client.post(endpoint,headers=agent,json={**feedback,'id':str(uuid4()),'evidence':[{'partIndex':0,'startMs':0,'endMs':2000}]}).status_code==422
        context=client.get(root+'/context',headers=agent).json()
        recording=context['recordings'][0]
        assert recording['feedback'][0]['producer']=='explicit test fixture'
        assert client.get(recording['parts'][0]['audioPath'],headers=agent).content==audio
        assert client.get('/v1/spaces/'+other['id']+'/context',headers=agent).status_code==404
        assert client.post(root+'/close',headers=agent).status_code==401
        assert client.post(root+'/agent-token',headers=agent).status_code==401
        assert client.get(root+'/context',headers=member).status_code==401
        assert client.delete(root+'/agent-tokens',headers=owner).status_code==200
        assert client.get(root+'/context',headers=agent).status_code==401
