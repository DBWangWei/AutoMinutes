import hashlib
from uuid import uuid4

import httpx
import pytest
from autominutes.consume_space import consume, validate_endpoint


class Providers:
    ffmpeg='test-fixture-only'
    def __init__(self): self.calls=0
    def provenance(self,stage): return {'provider':'explicit-test-fixture'}
    def run(self,*args): pass
    def transcribe(self,*args):
        self.calls+=1
        return [{'startMs':0,'endMs':1000,'text':'[TEST FIXTURE] What does this term mean?'}]


def test_consumer_cache_feedback_and_changed_capture(tmp_path):
    cid=str(uuid4());space=str(uuid4());audio=b'fixture';published=[]
    recording={'id':cid,'status':'uploading','parts':[{'index':0,'sizeBytes':len(audio),'sha256':hashlib.sha256(audio).hexdigest(),'durationMs':1000}]}
    def transport(request):
        if request.url.path.endswith('/context'):return httpx.Response(200,json={'recordings':[recording]})
        if request.url.path.endswith('/audio'):return httpx.Response(200,content=audio)
        if request.url.path.endswith('/feedback'):
            published.append(request.content)
            return httpx.Response(200,json={'accepted':True})
        return httpx.Response(404)
    analysis_calls=[]
    def analyzer(rows,status):
        analysis_calls.append(status)
        return {'summary':'[TEST FIXTURE] A question was asked','evidence':[{'partIndex':0,'startMs':0,'endMs':1000}],'questions':[]}
    providers=Providers()
    with httpx.Client(base_url='https://receiver.test',transport=httpx.MockTransport(transport)) as client:
        assert consume(client,space,tmp_path,providers,analyzer,'test-fixture')[0]['status']=='published'
        assert consume(client,space,tmp_path,providers,analyzer,'test-fixture')[0]['status']=='unchanged'
        assert providers.calls==1 and len(published)==1
        recording['status']='received'
        assert consume(client,space,tmp_path,providers,analyzer,'test-fixture')[0]['status']=='published'
        assert providers.calls==1 and len(published)==2
        assert analysis_calls==['uploading','received']


def test_consumer_refuses_corrupt_download(tmp_path):
    cid=str(uuid4());space=str(uuid4())
    def transport(request):
        if request.url.path.endswith('/context'):return httpx.Response(200,json={'recordings':[{'id':cid,'status':'received','parts':[{'index':0,'sizeBytes':4,'sha256':hashlib.sha256(b'good').hexdigest(),'durationMs':1000}]}]})
        return httpx.Response(200,content=b'evil')
    provider=Providers()
    with httpx.Client(base_url='https://receiver.test',transport=httpx.MockTransport(transport)) as client:
        with pytest.raises(ValueError,match='SHA-256'):consume(client,space,tmp_path,provider)
    assert provider.calls==0


def test_remote_plaintext_endpoint_rejected():
    with pytest.raises(ValueError):validate_endpoint('http://public.example')
    assert validate_endpoint('http://127.0.0.1:8000')=='http://127.0.0.1:8000'
