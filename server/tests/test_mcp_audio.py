import hashlib
import json
from uuid import uuid4
from fastapi.testclient import TestClient
from autominutes.api import create_app
from test_accounts import register


def test_mcp_teacher_scope_download_revocation_and_changes(tmp_path):
    app=create_app(tmp_path,start_worker=False)
    app.state.connection={'origin':'https://school.example'}
    with TestClient(app,base_url='https://school.example') as c:
        register(c,'alice')
        assert TestClient(app).post('/v1/agent-tokens',json={'name':'bad'}).status_code==401
        a=c.post('/v1/agent-tokens',json={'name':'Codex'}).json()
        listed=c.get('/v1/agent-tokens').json()
        assert listed['tokens'][0]['id']==a['id'] and 'token' not in listed['tokens'][0]
        root=c.post('/v1/spaces',json={'title':'VLDB'}).json()
        # Membership and binary fixture supplied through the student API.
        joined=c.post('/v1/spaces/join',json={'invitation':root['groups'][0]['invitation'],'deviceName':'phone'}).json()
        student=TestClient(app);student.headers['Authorization']='Bearer '+joined['deviceToken']
        cid=str(uuid4());payload=b'original audio fixture'
        student.post('/v1/spaces/captures',json={'id':cid,'title':'Talk','createdAt':'2026-12-01T00:00:00Z'})
        student.post(f'/v1/spaces/captures/{cid}/parts',json={'index':0,'sizeBytes':len(payload),'sha256':hashlib.sha256(payload).hexdigest(),'durationMs':10000})
        student.put(f'/v1/spaces/captures/{cid}/parts/0',content=payload)
        group2=c.post('/v1/spaces',json={'title':'New child','parentId':root['id']}).json()
        other=TestClient(app,base_url='https://school.example');register(other,'bob')
        other.post('/v1/spaces',json={'title':'Secret'})
        b=other.post('/v1/agent-tokens',json={'name':'Other'}).json()
        agent=TestClient(app,base_url='https://school.example')
        headers={'Authorization':'Bearer '+a['token'],'Accept':'application/json, text/event-stream'}
        def rpc(method,params={},auth=headers):
            return agent.post('/mcp/',headers=auth,json={'jsonrpc':'2.0','id':1,'method':method,'params':params})
        def call(name,args={},auth=headers):
            result=rpc('tools/call',{'name':name,'arguments':args},auth)
            assert result.status_code==200,result.text
            return result.json()['result']
        hello=rpc('initialize',{'protocolVersion':'2025-03-26','capabilities':{},'clientInfo':{'name':'test','version':'1'}})
        assert hello.status_code==200,hello.text
        assert {t['name'] for t in rpc('tools/list').json()['result']['tools']}=={'list_groups','list_recordings','get_recording','get_audio','get_changes','get_transcript'}
        response=call('list_groups');assert 'structuredContent' in response,response
        groups=response['structuredContent']['groups']
        assert {g['id'] for g in groups}=={root['id'],group2['id']}
        records=call('list_recordings')['structuredContent']
        assert records['recordings'][0]['id']==cid
        assert call('get_recording',{'recording_id':cid})['structuredContent']['parts'][0]['sha256']==hashlib.sha256(payload).hexdigest()
        assert call('get_transcript',{'recording_id':cid})['structuredContent']['status']=='awaiting_upload'
        bobheaders={**headers,'Authorization':'Bearer '+b['token']}
        assert call('get_recording',{'recording_id':cid},bobheaders)['isError']
        assert call('get_transcript',{'recording_id':cid},bobheaders)['isError']
        assert call('list_recordings',{'group_id':root['id']},bobheaders)['isError']
        assert rpc('tools/list',auth={'Accept':headers['Accept']}).status_code==401
        assert rpc('tools/list',auth={**headers,'Origin':'https://evil.example'}).status_code==403
        url=call('get_audio',{'recording_id':cid,'part_index':0})['structuredContent']['url']
        assert agent.get(url).content==payload
        partial=agent.get(url,headers={'Range':'bytes=0-3'})
        assert partial.status_code==206 and partial.content==payload[:4]
        expired=call('get_audio',{'recording_id':cid,'part_index':0})['structuredContent']['url']
        with app.state.service.db:
            app.state.service.db.execute('UPDATE audio_tickets SET expires=0 WHERE hash=?',(hashlib.sha256(expired.rsplit('/',1)[1].encode()).hexdigest(),))
        assert agent.get(expired).status_code==401
        assert call('get_changes',{'after':records['eventCursor']})['structuredContent']['events']==[]
        c.delete(f'/v1/spaces/{root["id"]}/captures/{cid}')
        events=call('get_changes',{'after':records['eventCursor']})['structuredContent']['events']
        assert events[-1]['kind']=='deleted' and not events[-1]['available']
        assert agent.get(url).status_code==404
        assert other.delete('/v1/agent-tokens/'+a['id']).status_code==404
        assert c.delete('/v1/agent-tokens/'+a['id']).status_code==200
        assert rpc('tools/list').status_code==401
        assert agent.get(url).status_code==401
        assert agent.delete('/v1/spaces/'+root['id'],headers=headers).status_code==401
        student.close();other.close();agent.close()
