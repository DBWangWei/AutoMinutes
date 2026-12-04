import hashlib
import io
import wave
from uuid import uuid4

import av
import numpy as np
from fastapi.testclient import TestClient
from autominutes.api import create_app


def wav(start, count=24000):
    samples=(np.sin(np.arange(start,start+count)*2*np.pi*440/24000)*12000).astype('<i2')
    output=io.BytesIO()
    with wave.open(output,'wb') as w:
        w.setnchannels(1);w.setsampwidth(2);w.setframerate(24000);w.writeframes(samples.tobytes())
    return output.getvalue()


def test_continuous_playback_range_access_and_deletion(tmp_path):
    with TestClient(create_app(tmp_path,start_worker=False,pairing_code='receiver')) as client:
        token=client.post('/v1/pair',json={'code':'receiver','deviceName':'teacher'}).json()['deviceToken']
        owner={'Authorization':'Bearer '+token}
        group=client.post('/v1/spaces',headers=owner,json={'title':'Test'}).json()
        other=client.post('/v1/spaces',headers=owner,json={'title':'Other'}).json()
        member={'Authorization':'Bearer '+client.post('/v1/spaces/join',json={'invitation':group['groups'][0]['invitation'],'deviceName':'student'}).json()['deviceToken']}
        cid=str(uuid4());base=f'/v1/spaces/captures/{cid}'
        client.post('/v1/spaces/captures',headers=member,json={'id':cid,'title':'Continuous','createdAt':'2026-12-04T00:00:00Z'})
        endpoint=f'/v1/spaces/{group["id"]}/captures/{cid}/playback'
        assert client.get(endpoint,headers=owner).status_code==409
        for i in range(3):
            audio=wav(i*24000)
            part=dict(index=i,sizeBytes=len(audio),sha256=hashlib.sha256(audio).hexdigest(),durationMs=1000,extension='wav')
            client.post(base+'/parts',headers=member,json=part).raise_for_status()
            client.put(base+f'/parts/{i}',headers=member,content=audio).raise_for_status()
        client.post(base+'/complete',headers=member,json={'partCount':3}).raise_for_status()
        assert client.get(endpoint).status_code==401
        assert client.get(f'/v1/spaces/{other["id"]}/captures/{cid}/playback',headers=owner).status_code==404
        result=client.get(endpoint,headers=owner);assert result.status_code==200
        assert result.headers['content-type']=='audio/mp4'
        assert result.headers['cache-control']=='private, no-cache'
        conditional={**owner,'If-None-Match':result.headers['etag']}
        assert client.get(endpoint,headers=conditional).status_code==304
        assert client.get(endpoint,headers={'If-None-Match':result.headers['etag']}).status_code==401
        with av.open(io.BytesIO(result.content)) as media:
            audio=np.concatenate([frame.to_ndarray().flatten() for frame in media.decode(audio=0)])
        assert abs(len(audio)/24000-3)<.05
        # No inserted silent gap at either former file boundary.
        for boundary in [24000,48000]:
            assert np.sqrt(np.mean(audio[boundary-120:boundary+120]**2))>.1
        assert client.get(endpoint,headers=owner).content==result.content
        partial=client.get(endpoint,headers={**owner,'Range':'bytes=10-29'})
        assert partial.status_code==206 and partial.content==result.content[10:30]
        assert client.get(f'/v1/spaces/{group["id"]}/captures/{cid}/parts/1/audio',headers=owner).content==wav(24000)
        assert client.delete(base,headers=member).status_code==200
        assert not (tmp_path/'captures'/cid/'playback-v1.m4a').exists()
        assert client.get(endpoint,headers=conditional).status_code==410
