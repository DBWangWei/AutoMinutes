#!/usr/bin/env python3
"""Read-only HTTP client. Config: url, token, optional caFile. No server disk access."""
import argparse
import hashlib
import http.client
import json
import os
from pathlib import Path
import ssl
import urllib.request
import urllib.parse


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--config',required=True)
    sub=parser.add_subparsers(dest='command',required=True)
    sub.add_parser('groups')
    context=sub.add_parser('context');context.add_argument('group')
    changes=sub.add_parser('changes');changes.add_argument('group');changes.add_argument('--after',type=int,default=0)
    fetch=sub.add_parser('fetch');fetch.add_argument('group');fetch.add_argument('recording');fetch.add_argument('--output',required=True)
    args=parser.parse_args();config=json.loads(Path(args.config).read_text())
    origin=config['url'].rstrip('/')
    if urllib.parse.urlsplit(origin).scheme!='https': raise ValueError('HTTPS required')
    pinned=config.get('pinnedCertificate')
    tls=ssl.create_default_context(cafile=pinned or config.get('caFile'))
    if pinned:
        expected=hashlib.sha256(ssl.PEM_cert_to_DER_cert(Path(pinned).read_text())).digest()
        tls.check_hostname=False  # Exact certificate pin authenticates the local receiver.
    class Connection(http.client.HTTPSConnection):
        def connect(self):
            super().connect()
            if pinned and hashlib.sha256(self.sock.getpeercert(binary_form=True)).digest()!=expected:
                self.close();raise ssl.SSLError('Receiver certificate pin mismatch')
    class Handler(urllib.request.HTTPSHandler):
        def https_open(self,req):return self.do_open(Connection,req,context=tls)

    class NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self,*args,**kwargs): raise ValueError('Redirect refused; check configured service address')
    opener=urllib.request.build_opener(urllib.request.ProxyHandler({}),Handler(context=tls),NoRedirect())
    def request(path):
        if not path.startswith('/v1/spaces/') or path.startswith('//') or urllib.parse.urlsplit(path).netloc:
            raise ValueError('Unexpected API path')
        return opener.open(urllib.request.Request(origin+path,headers={'Authorization':'Bearer '+config['token']}),timeout=45)
    def read(path):
        with request(path) as r:return json.load(r)
    if args.command=='groups': result=read('/v1/spaces/agent/access')
    elif args.command=='context':result=read(f'/v1/spaces/{args.group}/context')
    elif args.command=='changes':
        with request(f'/v1/spaces/{args.group}/events?follow=false&after={args.after}') as r:print(r.read().decode())
        return
    else:
        context=read(f'/v1/spaces/{args.group}/context')
        record=next((r for r in context['recordings'] if r['id']==args.recording),None)
        if record is None:raise ValueError('Recording not found in authorized group')
        output=Path(args.output);output.mkdir(parents=True,exist_ok=True,mode=0o700)
        files=[]
        for part in record['parts']:
            extension=part.get('extension','m4a')
            if extension not in {'m4a','mp4','mp3','wav','ogg','flac','aac','webm'}: raise ValueError('Unknown audio extension')
            path=output/f"part-{part['index']:04d}.{extension}"
            temp=path.with_suffix(path.suffix+'.partial');digest=hashlib.sha256();size=0
            try:
                with request(part['audioPath']) as source,temp.open('wb') as target:
                    while chunk:=source.read(65536):
                        size+=len(chunk)
                        if size>part['sizeBytes']:raise ValueError('Audio exceeds manifest size')
                        digest.update(chunk);target.write(chunk)
                if size!=part['sizeBytes'] or digest.hexdigest()!=part['sha256']:raise ValueError('Audio integrity check failed')
                os.replace(temp,path)
            finally:temp.unlink(missing_ok=True)
            files.append(str(path.resolve()))
        (output/'recording.json').write_text(json.dumps(record,ensure_ascii=False,indent=2))
        result={'recordingId':record['id'],'status':record['status'],'files':files,'eventCursor':context['eventCursor'],'verified':True}
    print(json.dumps(result,ensure_ascii=False,indent=2))

if __name__=='__main__':main()
