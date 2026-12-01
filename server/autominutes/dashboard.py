from pathlib import Path
from fastapi import Depends, HTTPException
from fastapi.responses import FileResponse, Response
from pydantic import Field
from .models import Model
import qrcode
import qrcode.image.svg
import io
import os

class QRInput(Model):
    link: str = Field(min_length=1,max_length=4096)


def install_dashboard(app, authorize):
    folder=Path(__file__).parent/'web'
    @app.get('/')
    def home():
        return FileResponse(folder/'index.html',headers={'Cache-Control':'no-store','Content-Security-Policy':"default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' blob:; media-src 'self' blob:; connect-src 'self'; frame-ancestors 'none'"})
    @app.get('/dashboard/{name}')
    def asset(name: str):
        if name not in ('app.js','style.css'):
            raise HTTPException(404)
        return FileResponse(folder/name,headers={'Cache-Control':'no-cache'})
    @app.get('/v1/connection',dependencies=[Depends(authorize)])
    def connection():
        public=os.environ.get('AUTOMINUTES_PUBLIC_URL')
        if public:
            if not public.startswith('https://'):
                raise HTTPException(500,'AUTOMINUTES_PUBLIC_URL must use HTTPS')
            return {'origin':public.rstrip('/'),'fingerprint':None}
        value=getattr(app.state,'connection',None)
        if not value:
            raise HTTPException(409,'Start via the AutoMinutes CLI or configure AUTOMINUTES_PUBLIC_URL')
        return value
    @app.post('/v1/invitation-qr',dependencies=[Depends(authorize)])
    def qr(value: QRInput):
        if not value.link.startswith('autominutes://join?'):
            raise HTTPException(422,'Only AutoMinutes invitation links are supported')
        output=io.BytesIO()
        qrcode.make(value.link,image_factory=qrcode.image.svg.SvgPathImage).save(output)
        return Response(output.getvalue(),media_type='image/svg+xml',headers={'Cache-Control':'no-store'})
