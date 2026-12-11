from fastapi.testclient import TestClient
from autominutes.api import create_app


def test_dashboard_assets_connection_and_qr_auth(tmp_path):
    app=create_app(tmp_path,start_worker=False,pairing_code='receiver')
    app.state.connection={'origin':'https://192.168.1.10:8765','fingerprint':'a'*64}
    with TestClient(app) as client:
        page=client.get('/')
        assert page.status_code==200
        assert "script-src 'self'" in page.headers['content-security-policy']
        assert client.get('/dashboard/app.js').status_code==200
        assert client.get('/dashboard/secret').status_code==404
        assert client.get('/v1/connection').status_code==401
        assert client.post('/v1/invitation-qr',json={'link':'autominutes://join?test'}).status_code==401
        token=client.post('/v1/pair',json={'code':'receiver','deviceName':'dashboard'}).json()['deviceToken']
        client.headers['Authorization']='Bearer '+token
        assert client.get('/v1/connection').json()==app.state.connection
        qr=client.post('/v1/invitation-qr',json={'link':'autominutes://join?invitation=test'})
        assert qr.status_code==200
        assert qr.headers['content-type']=='image/svg+xml'
        assert b'<svg' in qr.content
        space=client.post('/v1/spaces',json={'title':'Lab'}).json()
        old=space['groups'][0]['invitation']
        new=client.post('/v1/spaces/'+space['id']+'/invitations').json()['groups'][0]['invitation']
        assert new!=old
        assert client.post('/v1/spaces/join',json={'invitation':old,'deviceName':'phone'}).status_code==401
        assert client.post('/v1/spaces/join',json={'invitation':new,'deviceName':'phone'}).status_code==200


def test_receiver_identity_survives_restart_and_recovers_spaces(tmp_path):
    app=create_app(tmp_path,start_worker=False)
    token=app.state.service.receiver_token()
    with TestClient(app) as client:
        client.headers['Authorization']='Bearer '+token
        space=client.post('/v1/spaces',json={'title':'Persistent lab'}).json()
    restarted=create_app(tmp_path,start_worker=False)
    assert restarted.state.service.receiver_token()==token
    assert (tmp_path/'receiver-token').stat().st_mode & 0o777 == 0o600
    with TestClient(restarted) as client:
        client.headers['Authorization']='Bearer '+token
        assert client.get('/v1/spaces').json()['spaces'][0]['id']==space['id']
