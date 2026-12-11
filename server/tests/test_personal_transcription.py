import hashlib
from uuid import uuid4
from fastapi.testclient import TestClient
from autominutes.api import create_app
from autominutes.asr_worker import finish


def test_personal_audio_is_account_scoped_without_group(tmp_path):
    app=create_app(tmp_path,start_worker=False,pairing_code='receiver')
    with TestClient(app) as c:
        owner={'Authorization':'Bearer '+c.post('/v1/pair',json={'code':'receiver','deviceName':'owner'}).json()['deviceToken']}
        group=c.post('/v1/spaces',headers=owner,json={'title':'Class'}).json()
        def login(name):
            member={'Authorization':'Bearer '+c.post('/v1/spaces/join',json={'invitation':group['groups'][0]['invitation'],'deviceName':name}).json()['deviceToken']}
            response=c.post('/v1/spaces/personal/authorize',headers=member,json={})
            assert response.status_code==200,response.text
            return {'Authorization':'Bearer '+response.json()['deviceToken']}
        a,b=login('alice'),login('bravo')
        cid=str(uuid4());base='/v1/spaces/captures/'+cid
        metadata={'id':cid,'title':'private','createdAt':'2026-12-02T00:00:00Z'}
        response=c.post('/v1/spaces/captures',headers=a,json=metadata)
        assert response.status_code==200,response.text
        assert response.json()['spaceId'].startswith('personal:')
        assert c.get(base,headers=b).status_code==404
        audio=b'fixture'
        part={'index':0,'sizeBytes':len(audio),'sha256':hashlib.sha256(audio).hexdigest(),'durationMs':4000,'extension':'m4a'}
        assert c.post(base+'/parts',headers=a,json=part).status_code==200
        assert c.put(base+'/parts/0',headers=a,content=audio).status_code==200
        assert c.post(base+'/complete',headers=a,json={'partCount':1}).status_code==200
        db=app.state.service.db
        with db:db.execute("INSERT INTO capture_transcripts(capture_id,status) VALUES(?,'running')",(cid,))
        finish(db,cid,'ready',{'segments':[{'start':0,'end':1,'text':'Only Alice','speaker':'speaker1'}]})
        assert c.get(base+'/transcript',headers=a).json()['segments'][0]['text']=='Only Alice'
        assert c.get(base+'/transcript',headers=b).status_code==404
        assert c.delete(base,headers=b).status_code==404
        assert db.execute('SELECT count(*) FROM spaces').fetchone()[0]==1
        assert c.get('/v1/spaces/'+group['id']+'/captures',headers=owner).json()['captures']==[]
        assert c.get('/v1/spaces/members/me/captures',headers=b).json()['captures']==[]
        assert c.delete(base,headers=a).status_code==200
        assert c.get(base+'/transcript',headers=a).status_code==410
