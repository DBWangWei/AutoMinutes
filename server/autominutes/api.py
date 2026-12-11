from contextlib import asynccontextmanager
import os
from pathlib import Path
import tempfile
from uuid import UUID

from fastapi import Depends, FastAPI, HTTPException, Request
from fastapi.responses import FileResponse
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer

from . import __version__
from .body_limit import BodyLimitMiddleware
from .accounts import install_accounts
from .spaces import install_spaces
from .dashboard import install_dashboard
from .mcp_audio import install_mcp
from .models import CleanupInput, EntryInput, JobCommandInput, PairInput, RevisionInput, SpeakerInput
from .pipeline import Engine
from .providers import LocalProviders
from .store import Store


def create_app(data_dir=None, *, providers=None, start_worker=True, pairing_code=None):
    store = Store(data_dir or os.environ.get("AUTOMINUTES_DATA_DIR", "~/.local/share/AutoMinutes"))
    engine = Engine(store, providers or LocalProviders())
    code = store.issue_pairing(pairing_code)

    @asynccontextmanager
    async def lifespan(app):
        if start_worker:
            engine.start()
        async with app.state.mcp.session_manager.run():
            yield
        engine.close()

    app = FastAPI(title="AutoMinutes", version=__version__, lifespan=lifespan,
                  docs_url=None, redoc_url=None, openapi_url=None)
    app.state.service = store
    app.state.engine = engine
    app.state.pairing_code = code
    bearer = HTTPBearer(auto_error=False)
    app.add_middleware(BodyLimitMiddleware)

    account_owner = install_accounts(app, store)

    def authorize(credentials: HTTPAuthorizationCredentials | None = Depends(bearer)):
        if app.state.accounts.enabled():
            raise HTTPException(410, "旧版直接配对接口已关闭，请使用组邀请上传。")
        if credentials is None or not store.authorized(credentials.credentials):
            raise HTTPException(401, "Pair this phone with the Mac to access recordings", headers={"WWW-Authenticate": "Bearer"})

    @app.get("/health")
    def health():
        return {"status": "ok", "service": "AutoMinutes", "version": __version__}

    @app.post("/v1/pair")
    def pair(value: PairInput):
        if app.state.accounts.enabled():
            raise HTTPException(410, "请使用老师创建的组邀请加入。")
        return {"deviceToken": store.pair(value.code, value.deviceName)}

    @app.get("/v1/capabilities", dependencies=[Depends(authorize)])
    def capabilities():
        return engine.providers.capabilities()

    @app.post("/v1/entries", dependencies=[Depends(authorize)])
    def register(value: EntryInput):
        return store.register(value.model_dump(mode="json"))

    @app.get("/v1/entries", dependencies=[Depends(authorize)])
    def entries():
        return {"entries": store.list()}

    @app.get("/v1/entries/{entry_id}", dependencies=[Depends(authorize)])
    def entry(entry_id: UUID):
        return store.get(str(entry_id))

    @app.put("/v1/entries/{entry_id}/parts/{index}", dependencies=[Depends(authorize)])
    async def upload(entry_id: UUID, index: int, request: Request):
        entry_id = str(entry_id)
        part = store.part(entry_id, index)
        destination = store.entry_dir(entry_id)
        fd, filename = tempfile.mkstemp(prefix="upload-", suffix=".part", dir=destination)
        temporary = Path(filename)
        received = 0
        try:
            with os.fdopen(fd, "wb") as output:
                async for chunk in request.stream():
                    received += len(chunk)
                    if received > part["sizeBytes"]:
                        raise HTTPException(400, "Uploaded audio exceeds its manifest size")
                    output.write(chunk)
                output.flush()
                os.fsync(output.fileno())
            return store.commit_part(entry_id, index, temporary)
        finally:
            temporary.unlink(missing_ok=True)

    @app.post("/v1/entries/{entry_id}/complete", dependencies=[Depends(authorize)])
    def complete(entry_id: UUID):
        return store.receive(str(entry_id))

    @app.get("/v1/entries/{entry_id}/parts/{index}/audio", dependencies=[Depends(authorize)])
    def original_part(entry_id: UUID, index: int):
        value = store.get(str(entry_id))
        store.part(str(entry_id), index)
        path = store.entry_dir(str(entry_id)) / f"part-{index:04d}.m4a"
        if index not in value["receivedParts"] or not path.is_file():
            raise HTTPException(409, "Audio part has not arrived yet")
        return FileResponse(path, media_type="audio/mp4", filename=path.name)

    def schedule(entry_id, mode, source=None, request_id=None):
        result = store.schedule(str(entry_id), mode, source, str(request_id) if request_id else None)
        engine.wake.set()
        return result

    @app.post("/v1/entries/{entry_id}/process", dependencies=[Depends(authorize)])
    def process(entry_id: UUID):
        return schedule(entry_id, "process")

    @app.post("/v1/entries/{entry_id}/retry", dependencies=[Depends(authorize)])
    def retry(entry_id: UUID, value: JobCommandInput | None = None):
        return schedule(entry_id, "retry", request_id=value.requestId if value else None)

    @app.post("/v1/entries/{entry_id}/reprocess", dependencies=[Depends(authorize)])
    def reprocess(entry_id: UUID, value: JobCommandInput | None = None):
        return schedule(entry_id, "reprocess", request_id=value.requestId if value else None)

    @app.post("/v1/entries/{entry_id}/cancel", dependencies=[Depends(authorize)])
    def cancel(entry_id: UUID, value: JobCommandInput | None = None):
        return store.cancel(str(entry_id), str(value.requestId) if value and value.requestId else None)

    @app.post("/v1/entries/{entry_id}/cleanup", dependencies=[Depends(authorize)])
    def cleanup(entry_id: UUID, value: CleanupInput):
        return schedule(entry_id, "cleanup", str(value.rawRevisionId), value.requestId)

    @app.get("/v1/entries/{entry_id}/audio", dependencies=[Depends(authorize)])
    def audio(entry_id: UUID):
        value = store.get(str(entry_id))
        directory = store.entry_dir(str(entry_id))
        path = directory / "recording.m4a"
        if not path.is_file() and value["audioVerified"] and len(value["parts"]) == 1:
            path = directory / "part-0000.m4a"
        if not path.is_file():
            raise HTTPException(409, "Source audio is not assembled yet; original uploaded parts are retained")
        return FileResponse(path, media_type="audio/mp4", filename="recording.m4a")

    @app.delete("/v1/entries/{entry_id}", dependencies=[Depends(authorize)])
    def delete(entry_id: UUID):
        return store.delete(str(entry_id))

    @app.post("/v1/entries/{entry_id}/revisions", dependencies=[Depends(authorize)])
    def revisions(entry_id: UUID, value: RevisionInput):
        return store.add_edit(str(entry_id), value.model_dump(mode="json"))

    @app.post("/v1/entries/{entry_id}/speakers", dependencies=[Depends(authorize)])
    def speakers(entry_id: UUID, value: SpeakerInput):
        return store.speaker_operation(str(entry_id), value.model_dump(mode="json"))

    install_dashboard(app, account_owner)
    install_spaces(app, store, account_owner)
    app.state.mcp = install_mcp(app, store)
    return app
