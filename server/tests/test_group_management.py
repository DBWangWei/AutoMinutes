import hashlib
from uuid import uuid4
from fastapi.testclient import TestClient
from autominutes.api import create_app


def test_groups_history_withdrawal_and_deletion(tmp_path):
    app=create_app(tmp_path,start_worker=False,pairing_code='receiver')
    with TestClient(app) as c:
        owner={'Authorization':'Bearer '+c.post('/v1/pair',json={'code':'receiver','deviceName':'teacher'}).json()['deviceToken']}
        def create(title,parent=None):
            r=c.post('/v1/spaces',headers=owner,json={'title':title,'parentId':parent});assert r.status_code==200;return r.json()
        course=create('Course');lesson=create('Lesson',course['id']);group=create('Group',lesson['id']);other=create('Other')
        def join(g,tokens=[]):
            r=c.post('/v1/spaces/join',json={'invitation':g['groups'][0]['invitation'],'deviceName':'phone','resumeTokens':tokens});assert r.status_code==200;return r.json()
        first=join(group);second=join(group);other_member=join(other)
        assert join(group,[first['deviceToken']])['memberId']==first['memberId']
        student={'Authorization':'Bearer '+first['deviceToken']};stranger={'Authorization':'Bearer '+second['deviceToken']}
        assert c.get('/v1/spaces/membership',headers=student).json()['path']=='Course / Lesson / Group'
        assert c.patch('/v1/spaces/'+lesson['id'],headers=owner,json={'title':'Week 1'}).status_code==200
        assert c.get('/v1/spaces/membership',headers=student).json()['path']=='Course / Week 1 / Group'
        listed=c.get('/v1/spaces',headers=owner).json()['spaces'];assert next(s for s in listed if s['id']==group['id'])['parentId']==lesson['id']
        capture={'id':str(uuid4()),'title':'Meeting','createdAt':'2026-12-01T00:00:00Z'};root='/v1/spaces/captures/'+capture['id']
        assert c.post('/v1/spaces/captures',headers=student,json=capture).status_code==200
        audio=b'fixture';part={'index':0,'sizeBytes':len(audio),'sha256':hashlib.sha256(audio).hexdigest(),'durationMs':1000}
        c.post(root+'/parts',headers=student,json=part);c.put(root+'/parts/0',headers=student,content=audio)
        assert len(c.get('/v1/spaces/members/me/captures',headers=student).json()['captures'])==1
        assert not c.get('/v1/spaces/members/me/captures',headers=stranger).json()['captures']
        assert c.delete(root,headers=stranger).status_code==404
        assert c.delete('/v1/spaces/'+other['id']+'/captures/'+capture['id'],headers=owner).status_code==404
        assert c.delete(root,headers=student).status_code==200
        assert c.delete(root,headers=student).status_code==200
        assert not (tmp_path/'captures'/capture['id']).exists()
        assert c.post('/v1/spaces/captures',headers=student,json=capture).status_code==410
        assert c.put(root+'/parts/0',headers=student,content=audio).status_code==410
        assert not c.get('/v1/spaces/'+group['id']+'/context',headers=owner).json()['recordings']
        assert c.get('/v1/spaces/members/me/captures',headers=student).json()['captures'][0]['status']=='deleted'
        # Cancelling before the first registration must also prevent later retries.
        capture['id']=str(uuid4());root='/v1/spaces/captures/'+capture['id']
        assert c.delete(root,headers=student).status_code==200
        assert c.post('/v1/spaces/captures',headers=student,json=capture).status_code==410
        assert c.delete('/v1/spaces/'+course['id'],headers=student).status_code==401
        assert c.delete('/v1/spaces/'+course['id'],headers=owner).json()['groupCount']==3
        assert c.get('/v1/spaces/membership',headers=student).json()['status']=='deleted'
        assert [s['id'] for s in c.get('/v1/spaces',headers=owner).json()['spaces']]==[other['id']]
        assert c.get('/v1/spaces/'+group['id']+'/context',headers=owner).status_code==404
        assert c.post('/v1/spaces/join',json={'invitation':group['groups'][0]['invitation'],'deviceName':'late'}).status_code==401
        capture['id']=str(uuid4());assert c.post('/v1/spaces/captures',headers=student,json=capture).status_code==409
        assert c.get('/v1/spaces/membership',headers={'Authorization':'Bearer '+other_member['deviceToken']}).json()['status']=='joined'


def test_delete_during_stream_does_not_restore_audio(tmp_path):
    app=create_app(tmp_path,start_worker=False,pairing_code='receiver')
    with TestClient(app) as c:
        owner={'Authorization':'Bearer '+c.post('/v1/pair',json={'code':'receiver','deviceName':'teacher'}).json()['deviceToken']}
        group=c.post('/v1/spaces',headers=owner,json={'title':'Group'}).json()
        member=c.post('/v1/spaces/join',json={'invitation':group['groups'][0]['invitation'],'deviceName':'phone'}).json()
        student={'Authorization':'Bearer '+member['deviceToken']}
        cid=str(uuid4());root='/v1/spaces/captures/'+cid
        c.post('/v1/spaces/captures',headers=student,json={'id':cid,'title':'Live','createdAt':'2026-12-01T00:00:00Z'})
        payload=b'firstsecond';c.post(root+'/parts',headers=student,json={'index':0,'sizeBytes':len(payload),'sha256':hashlib.sha256(payload).hexdigest(),'durationMs':1000})
        # The request body is consumed after authorization and initial capture lookup.
        def chunks():
            yield b'first'
            from autominutes.live_audio import erase_capture
            store=app.state.service
            with store.lock,store.db: erase_capture(store,cid)
            yield b'second'
        assert c.put(root+'/parts/0',headers=student,content=chunks()).status_code==410
        assert c.get(root,headers=student).status_code==410
        assert not list((tmp_path/'captures'/cid).glob('*.m4a'))


def test_leave_keeps_history_blocks_upload_and_rejoin_restores_identity(tmp_path):
    app=create_app(tmp_path,start_worker=False,pairing_code='receiver')
    with TestClient(app) as c:
        owner={'Authorization':'Bearer '+c.post('/v1/pair',json={'code':'receiver','deviceName':'teacher'}).json()['deviceToken']}
        group=c.post('/v1/spaces',headers=owner,json={'title':'Meeting'}).json()
        invite=group['groups'][0]['invitation']
        joined=c.post('/v1/spaces/join',json={'invitation':invite,'deviceName':'phone'}).json()
        member={'Authorization':'Bearer '+joined['deviceToken']}
        capture={'id':str(uuid4()),'title':'Recorded','createdAt':'2026-12-01T00:00:00Z'}
        assert c.post('/v1/spaces/captures',headers=member,json=capture).status_code==200
        assert c.post('/v1/spaces/membership/leave',headers=member).status_code==409
        assert c.delete('/v1/spaces/captures/'+capture['id'],headers=member).status_code==200
        assert c.post('/v1/spaces/membership/leave',headers=member).status_code==200
        assert c.get('/v1/spaces/membership',headers=member).json()['status']=='left'
        assert len(c.get('/v1/spaces/members/me/captures',headers=member).json()['captures'])==1
        capture['id']=str(uuid4())
        assert c.post('/v1/spaces/captures',headers=member,json=capture).status_code==403
        resumed=c.post('/v1/spaces/join',json={'invitation':invite,'deviceName':'phone','resumeTokens':[joined['deviceToken']]}).json()
        assert resumed['memberId']==joined['memberId']
        assert c.get('/v1/spaces/membership',headers=member).json()['status']=='joined'
        assert c.post('/v1/spaces/captures',headers=member,json=capture).status_code==200
