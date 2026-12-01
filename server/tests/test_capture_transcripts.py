import json,sqlite3
from uuid import uuid4
from contextlib import closing
from fastapi.testclient import TestClient
from autominutes.api import create_app
from autominutes.asr_worker import assign_speakers,finish


def test_transcript_scopes_retry_and_withdrawal(tmp_path):
    app=create_app(tmp_path,start_worker=False)
    with TestClient(app,base_url='https://school.example') as teacher, closing(TestClient(app,base_url='https://school.example')) as other, closing(TestClient(app)) as phone, closing(TestClient(app)) as stranger:
        for client,name in [(teacher,'teacher'),(other,'other')]:
            r=client.post('/v1/auth/register',json={'username':name,'password':'test-password-123'});client.headers['X-CSRF-Token']=r.json()['csrfToken']
        g=teacher.post('/v1/spaces',json={'title':'Group'}).json()
        for client in [phone,stranger]:
            token=client.post('/v1/spaces/join',json={'invitation':g['groups'][0]['invitation'],'deviceName':'phone'}).json()['deviceToken'];client.headers['Authorization']='Bearer '+token
        cid=str(uuid4());root='/v1/spaces/captures/'+cid;path=root+'/transcript';tp='/v1/spaces/'+g['id']+'/captures/'+cid+'/transcript'
        phone.post('/v1/spaces/captures',json={'id':cid,'title':'Talk','createdAt':'2026-12-01T00:00:00Z'})
        assert phone.get(path).json()['status']=='awaiting_upload'
        db=app.state.service.db
        data=json.loads(db.execute('SELECT data FROM captures WHERE id=?',(cid,)).fetchone()[0]);data['status']='received'
        with db:db.execute('UPDATE captures SET data=? WHERE id=?',(json.dumps(data),cid))
        assert teacher.get(tp).json()['status']=='queued'
        assert other.get(tp).status_code==404
        assert stranger.get(path).status_code==404
        assert stranger.post(path+'/retry',json={}).status_code==404
        with db:db.execute("INSERT INTO capture_transcripts(capture_id,status,result) VALUES(?,'ready',?)",(cid,json.dumps({'segments':[{'text':'hello'}]})))
        assert teacher.get(tp).json()['segments']==phone.get(path).json()['segments']
        assert phone.post(path+'/retry',json={}).json()['status']=='ready'
        with db:db.execute("UPDATE capture_transcripts SET status='failed' WHERE capture_id=?",(cid,))
        assert phone.post(path+'/retry',json={}).json()['status']=='queued'
        with db:db.execute("INSERT INTO capture_transcripts(capture_id,status) VALUES(?,'running')",(cid,))
        phone.delete(root)
        # Late model output must not recreate a withdrawn transcript.
        finish(db,cid,'ready',{'text':'private'})
        assert db.execute('SELECT * FROM capture_transcripts WHERE capture_id=?',(cid,)).fetchone() is None
        assert teacher.get(tp).status_code==410
        assert phone.get(path).status_code==410


def test_word_speaker_overlap_and_unknown():
    words=[{'start':0,'end':1,'text':'A'},{'start':1,'end':2,'text':'B'},{'start':5,'end':6,'text':'C'}]
    turns=[{'start':0,'end':1,'speaker':8},{'start':1,'end':2,'speaker':2}]
    assert [s['speaker'] for s in assign_speakers(words,turns)]==['说话人 1','说话人 2',None]
