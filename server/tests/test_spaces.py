from fastapi.testclient import TestClient

from autominutes.api import create_app


def test_space_permissions_reusable_invites_and_closure(tmp_path):
    app = create_app(tmp_path, start_worker=False, pairing_code='teacher-pair')
    with TestClient(app) as client:
        def teacher(name):
            token = client.post('/v1/pair', json={'code': 'teacher-pair', 'deviceName': name}).json()['deviceToken']
            return {'Authorization': 'Bearer ' + token}
        owner, other = teacher('teacher'), teacher('other teacher')
        response = client.post('/v1/spaces', headers=owner, json={'title': 'Discussion', 'groups': ['A', 'B']})
        assert response.status_code == 200
        space = response.json()
        path = '/v1/spaces/' + space['id']
        invite = space['groups'][0]['invitation']
        students = []
        for name in ('phone one', 'phone two'):
            joined = client.post('/v1/spaces/join', json={'invitation': invite, 'deviceName': name})
            assert joined.status_code == 200
            assert joined.json()['groupName'] == 'A'
            students.append({'Authorization': 'Bearer ' + joined.json()['deviceToken']})
        assert students[0] != students[1]
        for student in students:
            assert client.get('/v1/entries', headers=student).status_code == 401
            assert client.get(path, headers=student).status_code == 401
            assert client.post(path + '/close', headers=student).status_code == 401
        assert client.get(path, headers=other).status_code == 404
        assert client.post('/v1/spaces/heartbeat', headers=students[0], json={'state': 'recording', 'recordedMs': 12000}).status_code == 200
        overview = client.get(path, headers=owner).json()
        assert len(overview['groups'][0]['members']) == 2
        assert overview['groups'][1]['members'] == []
        assert overview['groups'][0]['members'][0]['reportedProgress']['recordedMs'] == 12000
        assert 'invitation' not in str(overview)
        assert 'deviceToken' not in str(overview)
        with app.state.service.lock, app.state.service.db:
            app.state.service.db.execute('UPDATE space_members SET heartbeat=0')
        assert client.get(path, headers=owner).json()['groups'][0]['members'][0]['stale'] is True
        assert client.post(path + '/close', headers=owner).status_code == 200
        assert client.post('/v1/spaces/join', json={'invitation': invite, 'deviceName': 'late'}).status_code == 401
        assert client.post('/v1/spaces/heartbeat', headers=students[0], json={'state': 'recording', 'recordedMs': 13000}).status_code == 409


def test_invalid_groups_do_not_create_space(tmp_path):
    app = create_app(tmp_path, start_worker=False, pairing_code='teacher-pair')
    with TestClient(app) as client:
        token = client.post('/v1/pair', json={'code': 'teacher-pair', 'deviceName': 'teacher'}).json()['deviceToken']
        client.headers['Authorization'] = 'Bearer ' + token
        for groups in ( ['A', 'A'], [' '], ['A' * 101]):
            assert client.post('/v1/spaces', json={'title': 'Discussion', 'groups': groups}).status_code == 422
        assert app.state.service.db.execute('SELECT count(*) FROM spaces').fetchone()[0] == 0


def test_lab_space_without_groups_and_repeat_discussions(tmp_path):
    from uuid import uuid4
    app = create_app(tmp_path, start_worker=False, pairing_code='receiver')
    with TestClient(app) as client:
        token = client.post('/v1/pair', json={'code': 'receiver', 'deviceName': 'Lab Mac'}).json()['deviceToken']
        auth = {'Authorization': 'Bearer ' + token}
        space = client.post('/v1/spaces', headers=auth, json={'title': 'Research lab'}).json()
        assert space['groups'][0]['name'] is None
        joined = client.post('/v1/spaces/join', json={'invitation': space['groups'][0]['invitation'], 'deviceName': 'phone'}).json()
        assert joined['spaceTitle'] == 'Research lab'
        assert joined['groupId'] is None
        assert joined['groupName'] is None
        root = '/v1/spaces/' + space['id']
        for title in ('Weekly meeting', 'Paper discussion'):
            data = {'id': str(uuid4()), 'title': title}
            first = client.post(root + '/discussions', headers=auth, json=data)
            assert first.status_code == 200
            assert client.post(root + '/discussions', headers=auth, json=data).json() == first.json()
            assert client.post(root + '/discussions', headers=auth, json={**data, 'title': 'changed'}).status_code == 409
        assert len(client.get(root + '/discussions', headers=auth).json()['discussions']) == 2
        assert len(client.get('/v1/spaces', headers=auth).json()['spaces']) == 1
        # Membership grants no access to other members' recordings or owner views.
        student = {'Authorization': 'Bearer ' + joined['deviceToken']}
        assert client.get(root + '/discussions', headers=student).status_code == 401
        assert client.post(root + '/discussions', headers=student, json={'id': str(uuid4()), 'title': 'intrusion'}).status_code == 401


def test_invitation_carries_optional_discussion_and_rejects_other_space(tmp_path):
    from uuid import uuid4
    app=create_app(tmp_path,start_worker=False,pairing_code='receiver')
    with TestClient(app) as client:
        token=client.post('/v1/pair',json={'code':'receiver','deviceName':'owner'}).json()['deviceToken']
        owner={'Authorization':'Bearer '+token}
        space=client.post('/v1/spaces',headers=owner,json={'title':'Lab'}).json()
        other=client.post('/v1/spaces',headers=owner,json={'title':'Other'}).json()
        discussion=str(uuid4())
        root='/v1/spaces/'+space['id']
        client.post(root+'/discussions',headers=owner,json={'id':discussion,'title':'Weekly meeting'})
        assert client.post('/v1/spaces/'+other['id']+'/invitations?discussionId='+discussion,headers=owner).status_code==404
        invite=client.post(root+'/invitations?discussionId='+discussion,headers=owner).json()['groups'][0]['invitation']
        result=client.post('/v1/spaces/join',json={'invitation':invite,'deviceName':'phone'}).json()
        assert result['discussionId']==discussion
        assert result['discussionTitle']=='Weekly meeting'
        assert result['groupId'] is None
        member={'Authorization':'Bearer '+result['deviceToken']}
        capture=client.post('/v1/spaces/captures',headers=member,json={'id':str(uuid4()),'title':'Recording','createdAt':'2026-11-30T00:00:00Z','discussionId':discussion})
        assert capture.status_code==200
        assert capture.json()['discussionId']==discussion
