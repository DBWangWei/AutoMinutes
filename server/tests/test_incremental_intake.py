from contextlib import closing
import hashlib
import io
import json
import zipfile
from uuid import uuid4
from fastapi.testclient import TestClient
from autominutes.api import create_app
from test_accounts import register


def test_stable_invites_rotation_and_existing_membership(tmp_path):
    app=create_app(tmp_path,start_worker=False)
    with TestClient(app) as teacher, closing(TestClient(app)) as student:
        register(teacher,'teacher')
        group=teacher.post('/v1/spaces',json={'title':'Lab'}).json()
        root='/v1/spaces/'+group['id'];original=group['groups'][0]['invitation']
        current=teacher.get(root+'/invitations').json()['groups'][0]['invitation']
        assert teacher.get(root+'/invitations').json()['groups'][0]['invitation']==current
        def join(invite):
            return student.post('/v1/spaces/join',json={'invitation':invite,'deviceName':'phone'})
        member=join(original).json()
        assert join(current).status_code==200
        assert join(current).status_code==200
        rotated=teacher.post(root+'/invitations').json()['groups'][0]['invitation']
        assert rotated!=current
        assert teacher.get(root+'/invitations').json()['groups'][0]['invitation']==rotated
        assert join(current).status_code==401
        assert join(original).status_code==401
        assert join(rotated).status_code==200
        assert student.get('/v1/spaces/membership',headers={'Authorization':'Bearer '+member['deviceToken']}).status_code==200


def test_incremental_events_archive_and_scoped_parent_library(tmp_path):
    app=create_app(tmp_path,start_worker=False)
    with TestClient(app) as teacher, closing(TestClient(app)) as student, closing(TestClient(app)) as other:
        register(teacher,'teacher');register(other,'other')
        parent=teacher.post('/v1/spaces',json={'title':'Course'}).json()
        group=teacher.post('/v1/spaces',json={'title':'Discussion','parentId':parent['id']}).json()
        root='/v1/spaces/'+group['id'];parent_root='/v1/spaces/'+parent['id']
        member=student.post('/v1/spaces/join',json={'invitation':group['groups'][0]['invitation'],'deviceName':'phone'}).json()
        student.headers['Authorization']='Bearer '+member['deviceToken']
        cid=str(uuid4());capture='/v1/spaces/captures/'+cid
        assert student.post('/v1/spaces/captures',json={'id':cid,'title':'Live','createdAt':'2026-12-01T00:00:00Z','liveUpload':True}).status_code==200
        cursor=teacher.get(root+'/context').json()['eventCursor']
        payload=b'original segment fixture'
        part={'index':0,'sizeBytes':len(payload),'sha256':hashlib.sha256(payload).hexdigest(),'durationMs':30000,'recordedAt':'2026-12-01T00:00:00Z'}
        assert student.post(capture+'/parts',json=part).status_code==200
        for _ in range(2): assert student.put(capture+'/parts/0',content=payload).status_code==200
        context=teacher.get(root+'/context').json();record=context['recordings'][0]
        assert record['status']=='uploading'
        assert record['parts'][0]['recordedAt']==part['recordedAt']
        assert record['lastReceivedAt']
        assert context['eventCursor']>cursor
        events=teacher.get(root+f'/events?follow=false&after={cursor}')
        messages=[json.loads(line[6:]) for line in events.text.splitlines() if line.startswith('data: ')]
        assert len(messages)==1 and messages[0]['kind']=='audio'
        assert messages[0]['receivedAt']==record['lastReceivedAt']
        assert teacher.get(messages[0]['audioPath']).content==payload
        assert 'data:' not in teacher.get(root+'/events?follow=false',headers={'Last-Event-ID':str(context['eventCursor'])}).text
        assert teacher.get(parent_root+'/context').json()['recordings']==[]
        nested=teacher.get(parent_root+'/context?includeChildren=true').json()['recordings']
        assert nested[0]['id']==cid and teacher.get(nested[0]['parts'][0]['audioPath']).content==payload
        assert teacher.get('/v1/spaces/library/recordings').json()['recordings'][0]['id']==cid
        assert other.get('/v1/spaces/library/recordings').json()['recordings']==[]
        assert other.get(root+'/events?follow=false').status_code==404
        assert other.get(record['downloadPath']).status_code==404
        with zipfile.ZipFile(io.BytesIO(teacher.get(record['downloadPath']).content)) as archive:
            assert archive.read('part-0000.m4a')==payload
            assert json.loads(archive.read('manifest.json'))['id']==cid
        token=teacher.post(root+'/agent-token').json()['agentToken'];agent={'Authorization':'Bearer '+token}
        with closing(TestClient(app)) as consumer:
            assert consumer.get(root+'/events?follow=false',headers=agent).status_code==200
            assert consumer.get(root+'/context?includeChildren=true',headers=agent).status_code==403
            teacher.delete(root+'/agent-tokens')
            assert consumer.get(root+'/events?follow=false',headers=agent).status_code==401
        assert student.delete(capture).status_code==200
        messages=[json.loads(line[6:]) for line in teacher.get(root+'/events?follow=false').text.splitlines() if line.startswith('data: ')]
        assert messages[-1]['kind']=='deleted'
        assert all(not m['available'] and 'audioPath' not in m for m in messages)
        assert teacher.get(record['downloadPath']).status_code==410


def test_agent_discovery_is_read_only_and_group_scoped(tmp_path):
    app=create_app(tmp_path,start_worker=False)
    with TestClient(app) as teacher, closing(TestClient(app)) as agent:
        register(teacher,'teacher')
        group=teacher.post('/v1/spaces',json={'title':'VLDB'}).json()
        other=teacher.post('/v1/spaces',json={'title':'Private'}).json()
        root='/v1/spaces/'+group['id']
        token=teacher.post(root+'/agent-token').json()
        assert token['readOnly'] is True
        agent.headers['Authorization']='Bearer '+token['agentToken']
        access=agent.get(token['discoveryPath']).json()
        assert [g['id'] for g in access['groups']]==[group['id']]
        assert agent.get('/v1/spaces/'+other['id']+'/context').status_code==404
        assert agent.post(root+'/agent-token').status_code==401
        assert agent.delete(root).status_code==401
        payload={'id':str(uuid4()),'producer':'test','summary':'test','evidence':[{'partIndex':0,'startMs':0,'endMs':1}]}
        assert agent.post(root+'/captures/'+str(uuid4())+'/feedback',json=payload).status_code==403
        teacher.delete(root+'/agent-tokens')
        assert agent.get(token['discoveryPath']).status_code==401
