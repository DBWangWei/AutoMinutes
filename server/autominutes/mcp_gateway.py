"""LAN HTTPS gateway for MCP, preserving existing phone certificate pins."""
import argparse
from contextlib import asynccontextmanager
import json
from pathlib import Path
import re
import ssl
from urllib.parse import urlsplit

import httpx
from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse, StreamingResponse
from starlette.background import BackgroundTask
import uvicorn
from .security import certificate


def gateway(upstream, upstream_certificate):
    tls=ssl.create_default_context(cafile=str(upstream_certificate))
    @asynccontextmanager
    async def lifespan(app):
        async with httpx.AsyncClient(verify=tls,trust_env=False,timeout=httpx.Timeout(60,connect=10)) as client:
            app.state.client=client
            yield
    app=FastAPI(lifespan=lifespan,docs_url=None,redoc_url=None,openapi_url=None)
    @app.api_route('/{path:path}',methods=['GET','POST','DELETE'])
    async def forward(request:Request,path:str):
        if path not in ('mcp','mcp/') and not re.fullmatch(r'v1/agent-audio/[A-Za-z0-9_-]{20,100}',path):
            return JSONResponse({'detail':'Not found'},status_code=404)
        if request.method!='GET' and path.startswith('v1/agent-audio/'):
            return JSONResponse({'detail':'Method not allowed'},status_code=405)
        dest='mcp/' if path in ('mcp','mcp/') else path
        # Never inject credentials: every client must supply their own teacher token.
        headers={k:v for k,v in request.headers.items() if k.lower() in {'authorization','content-type','accept','mcp-protocol-version','mcp-session-id','last-event-id','range','if-range','origin'}}
        headers['accept-encoding']='identity'
        req=app.state.client.build_request(request.method,upstream.rstrip('/')+'/'+dest,headers=headers,content=request.stream())
        try:response=await app.state.client.send(req,stream=True)
        except httpx.HTTPError:return JSONResponse({'detail':'Receiver unavailable'},status_code=502)
        response_headers={k:v for k,v in response.headers.items() if k.lower() not in {'transfer-encoding','connection','keep-alive','server','date'}}
        return StreamingResponse(response.aiter_raw(),status_code=response.status_code,headers=response_headers,background=BackgroundTask(response.aclose))
    return app


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--data-dir',type=Path,required=True)
    p.add_argument('--advertise-host',required=True)
    p.add_argument('--port',type=int,default=8770)
    p.add_argument('--upstream',default='https://localhost:8765')
    args=p.parse_args()
    if not 1<=args.port<=65535:p.error('Invalid port')
    parsed=urlsplit(args.upstream)
    if parsed.scheme!='https' or parsed.hostname not in {'localhost','127.0.0.1'}:p.error('Upstream must be a local HTTPS receiver')
    # One certificate per address keeps existing phone TLS material untouched.
    import hashlib
    directory=args.data_dir/'mcp-tls'/hashlib.sha256(args.advertise_host.encode()).hexdigest()[:16]
    cert,key,_=certificate(directory,[args.advertise_host])
    config={'origin':f'https://{args.advertise_host}:{args.port}','certificate':str(cert.resolve())}
    path=args.data_dir/'mcp-gateway.json';temp=path.with_suffix('.tmp');temp.write_text(json.dumps(config));temp.replace(path)
    app=gateway(args.upstream,args.data_dir/'tls'/'server-cert.pem')
    print('MCP endpoint: '+config['origin']+'/mcp/',flush=True)
    uvicorn.run(app,host='0.0.0.0',port=args.port,ssl_certfile=str(cert),ssl_keyfile=str(key),access_log=False)

if __name__=='__main__':main()
