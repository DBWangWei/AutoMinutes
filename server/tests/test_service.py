"""Contract/recovery tests use explicit deterministic fake AI providers, never real inference."""
import hashlib
import json
from pathlib import Path
import socket
import ssl
import threading
import time
from uuid import uuid4

import pytest
from fastapi.testclient import TestClient

from autominutes.api import create_app


class FakeProviders:
    def __init__(self):
        self.calls = []
        self.fail_cleanup = False
        self.on_cleanup = None

    def capabilities(self):
        return {"transcription": "deterministic-test-fake", "cleanup": "deterministic-test-fake"}

    def prepare_audio(self, entry, directory):
        self.calls.append("prepare")
        original = directory / "recording.m4a"
        original.write_bytes(b"fake audio fixture")
        return original, original

    def transcribe(self, pcm):
        self.calls.append("transcribe")
        return [{"id": str(uuid4()), "startMs": 0, "endMs": 1200,
                 "speakerId": None, "text": "嗯，我们 Friday meeting。"}]

    def diarize(self, pcm, utterances):
        self.calls.append("diarize")
        return [dict(u, speakerId="speaker-1") for u in utterances], [{"id": "speaker-1", "name": "Speaker 1"}]

    def cleanup(self, utterance):
        self.calls.append("cleanup")
        if self.on_cleanup:
            callback, self.on_cleanup = self.on_cleanup, None
            callback()
        if self.fail_cleanup:
            raise RuntimeError("Test fake cleanup intentionally unavailable")
        return utterance["text"].removeprefix("嗯，")


@pytest.fixture
def env(tmp_path):
    providers = FakeProviders()
    app = create_app(tmp_path, providers=providers, start_worker=False, pairing_code="test-pair-code")
    with TestClient(app) as client:
        paired = client.post("/v1/pair", json={"code": "test-pair-code", "deviceName": "test phone"})
        assert paired.status_code == 200
        client.headers["Authorization"] = "Bearer " + paired.json()["deviceToken"]
        yield app, client, providers


def register(client, *, kind="memo", entry_id=None, audio=b"recorded fixture", title="Meeting"):
    metadata = {"id": entry_id or str(uuid4()), "title": title, "kind": kind,
                "createdAt": "2026-11-04T12:00:00Z", "durationMs": 1500,
                "parts": [{"index": 0, "sizeBytes": len(audio), "sha256": hashlib.sha256(audio).hexdigest()}]}
    response = client.post("/v1/entries", json=metadata)
    assert response.status_code == 200, response.text
    return metadata, audio


def process(app, client, metadata, audio):
    entry_id = metadata["id"]
    assert client.put(f"/v1/entries/{entry_id}/parts/0", content=audio).status_code == 200
    assert client.post(f"/v1/entries/{entry_id}/process").status_code == 200
    app.state.engine.run_pending()
    return client.get(f"/v1/entries/{entry_id}").json()


def current(entry, kind):
    revision_id = entry["currentRawId" if kind == "raw" else "currentCleanedId"]
    return next(r for r in entry["revisions"] if r["id"] == revision_id)


def test_auth_pairing_is_reusable_and_invalid_paths_are_rejected(env):
    app, client, _ = env
    tokens = {client.headers["Authorization"].removeprefix("Bearer ")}
    for name in ("other phone", "other phone", "third phone"):
        response = client.post("/v1/pair", json={"code": "test-pair-code", "deviceName": name})
        assert response.status_code == 200
        token = response.json()["deviceToken"]
        assert token not in tokens
        tokens.add(token)
    for token in tokens:
        assert client.get("/v1/entries", headers={"Authorization": "Bearer " + token}).status_code == 200
    app.state.service.issue_pairing("replacement")
    assert client.post("/v1/pair", json={"code": "test-pair-code", "deviceName": "phone"}).status_code == 401
    assert client.post("/v1/pair", json={"code": "replacement", "deviceName": "phone"}).status_code == 200
    # Rotating the invitation must not invalidate existing device credentials.
    for token in tokens:
        assert client.get("/v1/entries", headers={"Authorization": "Bearer " + token}).status_code == 200
    assert client.get("/v1/entries", headers={"Authorization": "Bearer wrong"}).status_code == 401
    assert client.get("/v1/entries/not-a-uuid").status_code == 422
    assert "deviceToken" not in client.get("/v1/capabilities").text


def test_upload_size_and_digest_verification_and_idempotency(env):
    app, client, _ = env
    metadata, audio = register(client)
    root = f"/v1/entries/{metadata['id']}"
    assert client.post(root + "/process").status_code == 409
    assert client.put(root + "/parts/0", content=b"wrong digest").status_code == 400
    assert client.get(root).json()["receivedParts"] == []
    assert client.put(root + "/parts/1", content=audio).status_code == 404
    for _ in range(2):
        assert client.put(root + "/parts/0", content=audio).status_code == 200
    assert client.get(root).json()["receivedParts"] == [0]
    assert client.post("/v1/entries", json=metadata).status_code == 200
    assert client.post("/v1/entries", json=dict(metadata, kind="meeting")).status_code == 409


def test_memo_pipeline_skips_diarization_keeps_both_versions_and_avoids_duplicate_jobs(env):
    app, client, providers = env
    metadata, audio = register(client)
    root = f"/v1/entries/{metadata['id']}"
    client.put(root + "/parts/0", content=audio)
    for _ in range(3):
        assert client.post(root + "/process").status_code == 200
    app.state.engine.run_pending()
    entry = client.get(root).json()
    assert entry["status"] == "ready"
    assert entry["audioVerified"] is True
    assert providers.calls.count("transcribe") == 1
    assert "diarize" not in providers.calls
    assert entry["speakers"] == []
    assert len(entry["revisions"]) == 2
    assert current(entry, "raw")["utterances"][0]["text"].startswith("嗯，")
    assert current(entry, "cleaned")["sourceRawId"] == entry["currentRawId"]
    assert current(entry, "cleaned")["utterances"][0]["id"] == current(entry, "raw")["utterances"][0]["id"]
    assert client.get(root + "/audio").content == b"fake audio fixture"
    client.post(root + "/process")
    app.state.engine.run_pending()
    assert providers.calls.count("transcribe") == 1


def test_cleanup_failure_preserves_raw_and_retry_does_not_retranscribe(env):
    app, client, providers = env
    providers.fail_cleanup = True
    metadata, audio = register(client)
    entry = process(app, client, metadata, audio)
    raw_id = entry["currentRawId"]
    assert entry["status"] == "failed"
    assert raw_id and entry["currentCleanedId"] is None
    assert entry["error"]["stage"] == "cleaning"
    providers.fail_cleanup = False
    client.post(f"/v1/entries/{entry['id']}/retry")
    app.state.engine.run_pending()
    result = client.get(f"/v1/entries/{entry['id']}").json()
    assert result["status"] == "ready"
    assert result["currentRawId"] == raw_id
    assert providers.calls.count("transcribe") == 1


def test_edits_conflicts_idempotency_and_explicit_regeneration(env):
    app, client, _ = env
    metadata, audio = register(client)
    entry = process(app, client, metadata, audio)
    root = f"/v1/entries/{entry['id']}"
    raw = current(entry, "raw")
    edit = {"id": str(uuid4()), "kind": "raw", "baseRevisionId": raw["id"], "origin": "edit",
            "utterances": [dict(raw["utterances"][0], text="下周一 Monday meeting。") ]}
    response = client.post(root + "/revisions", json=edit)
    assert response.status_code == 200, response.text
    result = response.json()
    assert result["needsUpdate"] is True
    assert result["currentCleanedId"] == entry["currentCleanedId"]
    assert client.post(root + "/revisions", json=edit).status_code == 200
    assert client.post(root + "/revisions", json=dict(edit, id=str(uuid4()))).status_code == 409
    changed = dict(edit, utterances=[dict(edit["utterances"][0], text="changed")])
    assert client.post(root + "/revisions", json=changed).status_code == 409
    assert len(client.get(root).json()["revisions"]) == 3
    assert client.post(root + "/cleanup", json={"rawRevisionId": result["currentRawId"]}).status_code == 200
    app.state.engine.run_pending()
    regenerated = client.get(root).json()
    assert len(regenerated["revisions"]) == 4
    assert regenerated["needsUpdate"] is False
    assert current(regenerated, "cleaned")["sourceRawId"] == edit["id"]


def test_meeting_speaker_operations_and_memo_rejection(env):
    app, client, providers = env
    metadata, audio = register(client, kind="meeting")
    entry = process(app, client, metadata, audio)
    root = f"/v1/entries/{entry['id']}"
    assert "diarize" in providers.calls
    speaker = entry["speakers"][0]["id"]
    rename = {"requestId": str(uuid4()), "operation": "rename", "speakerId": speaker, "name": "小王"}
    assert client.post(root + "/speakers", json=rename).json()["speakers"][0]["name"] == "小王"
    assert client.post(root + "/speakers", json=rename).status_code == 200
    raw = current(entry, "raw")
    split = {"requestId": str(uuid4()), "operation": "split", "speakerId": speaker,
             "utteranceIds": [raw["utterances"][0]["id"]], "newName": "Alice", "baseRawId": raw["id"]}
    result = client.post(root + "/speakers", json=split)
    assert result.status_code == 200, result.text
    assert result.json()["needsUpdate"] is True
    assert len(result.json()["speakers"]) == 2
    assert client.post(root + "/speakers", json=split).status_code == 200
    memo, audio = register(client)
    memo = process(app, client, memo, audio)
    assert client.post(f"/v1/entries/{memo['id']}/speakers", json=rename).status_code == 409


def test_restart_recovers_job_and_credentials_and_deletion_tombstone(env, tmp_path):
    app, client, providers = env
    metadata, audio = register(client)
    root = f"/v1/entries/{metadata['id']}"
    client.put(root + "/parts/0", content=audio)
    client.post(root + "/process")
    restarted = create_app(tmp_path, providers=providers, start_worker=False)
    with TestClient(restarted) as other:
        other.headers["Authorization"] = client.headers["Authorization"]
        restarted.state.engine.run_pending()
        assert other.get(root).json()["status"] == "ready"
        assert other.delete(root).status_code == 200
        assert restarted.state.service.db.execute("SELECT COUNT(*) FROM jobs WHERE entry_id=?", (metadata["id"],)).fetchone()[0] == 0
        assert not restarted.state.service.entry_dir(metadata["id"]).exists()
        assert other.delete(root).status_code == 200
        assert other.get(root).status_code == 410
        assert other.post("/v1/entries", json=metadata).status_code == 410
        assert other.get("/v1/entries").json()["entries"] == []


def test_cancel_and_reprocess_preserve_all_revisions(env):
    app, client, providers = env
    metadata, audio = register(client)
    entry = process(app, client, metadata, audio)
    root = f"/v1/entries/{entry['id']}"
    originals = {r["id"] for r in entry["revisions"]}
    client.post(root + "/reprocess")
    client.post(root + "/cancel")
    app.state.engine.run_pending()
    assert client.get(root).json()["status"] == "cancelled"
    client.post(root + "/reprocess")
    app.state.engine.run_pending()
    result = client.get(root).json()
    assert result["status"] == "ready"
    assert originals < {r["id"] for r in result["revisions"]}


def test_cleanup_does_not_replace_an_edit_made_while_it_runs(env):
    app, client, providers = env
    metadata, audio = register(client)
    entry = process(app, client, metadata, audio)
    root = f"/v1/entries/{entry['id']}"
    cleaned = current(entry, "cleaned")
    edit_id = str(uuid4())
    def edit_during_cleanup():
        payload = {"id": edit_id, "kind": "cleaned", "baseRevisionId": cleaned["id"],
                   "sourceRawId": entry["currentRawId"], "origin": "edit",
                   "utterances": [dict(cleaned["utterances"][0], text="My careful edit") ]}
        assert client.post(root + "/revisions", json=payload).status_code == 200
    providers.on_cleanup = edit_during_cleanup
    client.post(root + "/cleanup", json={"rawRevisionId": entry["currentRawId"]})
    app.state.engine.run_pending()
    result = client.get(root).json()
    assert result["currentCleanedId"] == edit_id
    assert len(result["revisions"]) == 4


def test_diarization_failure_keeps_raw_and_resumes_without_transcription(env):
    app, client, providers = env
    original = providers.diarize
    def unavailable(*args):
        raise RuntimeError("Test diarizer deliberately unavailable")
    providers.diarize = unavailable
    metadata, audio = register(client, kind="meeting")
    entry = process(app, client, metadata, audio)
    assert entry["error"]["stage"] == "diarizing"
    assert entry["currentRawId"] is not None
    providers.diarize = original
    client.post(f"/v1/entries/{entry['id']}/retry")
    app.state.engine.run_pending()
    assert client.get(f"/v1/entries/{entry['id']}").json()["status"] == "ready"
    assert providers.calls.count("transcribe") == 1


def test_cancel_during_cleanup_does_not_publish_a_cleaned_revision(env):
    app, client, providers = env
    metadata, audio = register(client)
    providers.on_cleanup = lambda: client.post(f"/v1/entries/{metadata['id']}/cancel")
    entry = process(app, client, metadata, audio)
    assert entry["status"] == "cancelled"
    assert entry["currentRawId"] is not None
    assert entry["currentCleanedId"] is None


def test_corrupt_verified_part_is_detected_before_processing(env):
    app, client, providers = env
    metadata, audio = register(client)
    root = f"/v1/entries/{metadata['id']}"
    client.put(root + "/parts/0", content=audio)
    (app.state.service.entry_dir(metadata["id"]) / "part-0000.m4a").write_bytes(b"X" * len(audio))
    assert client.post(root + "/process").status_code == 409
    entry = client.get(root).json()
    assert entry["audioVerified"] is False
    assert entry["receivedParts"] == []
    assert providers.calls == []


def test_text_edits_cannot_rewrite_source_audio_anchors(env):
    app, client, _ = env
    metadata, audio = register(client)
    entry = process(app, client, metadata, audio)
    raw = current(entry, "raw")
    value = {"id": str(uuid4()), "kind": "raw", "baseRevisionId": raw["id"], "origin": "edit",
             "utterances": [dict(raw["utterances"][0], startMs=20)]}
    assert client.post(f"/v1/entries/{entry['id']}/revisions", json=value).status_code == 422


def test_committed_model_revision_and_resume_pointer_are_atomic(env, tmp_path):
    app, client, providers = env
    metadata, audio = register(client)
    root = f"/v1/entries/{metadata['id']}"
    client.put(root + "/parts/0", content=audio)
    client.post(root + "/process")
    store = app.state.service
    job = store.claim_job()
    raw = store.add_model_revision(job, "raw", providers.transcribe(None), expected_raw=None)
    # Simulate process termination immediately after the raw transaction commits,
    # before the controller has an opportunity to save a second checkpoint.
    restarted = create_app(tmp_path, providers=providers, start_worker=False)
    with TestClient(restarted) as other:
        other.headers["Authorization"] = client.headers["Authorization"]
        restarted.state.engine.run_pending()
        result = other.get(root).json()
    assert result["currentRawId"] == raw["id"]
    assert result["status"] == "ready"
    assert providers.calls.count("transcribe") == 1
    assert len(result["revisions"]) == 2


def test_expired_pairing_code_cannot_be_used(env):
    app, client, _ = env
    code = app.state.service.issue_pairing("expiring", lifetime=600)
    assert client.post("/v1/pair", json={"code": code, "deviceName": "first phone"}).status_code == 200
    with app.state.service.db:
        app.state.service.db.execute("UPDATE pairing SET expires=0")
    assert client.post("/v1/pair", json={"code": code, "deviceName": "phone"}).status_code == 401


def test_real_https_pair_upload_process_and_revision_roundtrip(tmp_path):
    """Real HTTPS sockets and FFmpeg-independent fake AI, not a model-quality test."""
    import httpx
    import uvicorn
    from autominutes.security import certificate
    try:
        listener = socket.socket()
        listener.bind(("127.0.0.1", 0))
    except PermissionError:
        pytest.skip("This runner cannot bind loopback sockets")
    port = listener.getsockname()[1]
    listener.close()
    app = create_app(tmp_path, providers=FakeProviders(), pairing_code="https-fixture-code")
    cert, key, _ = certificate(tmp_path / "tls")
    config = uvicorn.Config(app, host="127.0.0.1", port=port, ssl_certfile=str(cert), ssl_keyfile=str(key), log_level="error")
    server = uvicorn.Server(config)
    thread = threading.Thread(target=server.run, daemon=True)
    thread.start()
    deadline = time.monotonic() + 5
    while not server.started and thread.is_alive() and time.monotonic() < deadline:
        time.sleep(0.02)
    try:
        assert server.started, "HTTPS service did not start"
        with httpx.Client(base_url=f"https://127.0.0.1:{port}", verify=ssl.create_default_context(cafile=str(cert)), trust_env=False) as client:
            response = client.post("/v1/pair", json={"code": "https-fixture-code", "deviceName": "HTTPS test"})
            assert response.status_code == 200
            client.headers["Authorization"] = "Bearer " + response.json()["deviceToken"]
            metadata, audio = register(client)
            root = f"/v1/entries/{metadata['id']}"
            assert client.put(root + "/parts/0", content=audio).status_code == 200
            assert client.post(root + "/process").status_code == 200
            deadline = time.monotonic() + 5
            result = client.get(root).json()
            while result["status"] not in ("ready", "failed") and time.monotonic() < deadline:
                time.sleep(0.02)
                result = client.get(root).json()
            assert result["status"] == "ready"
            raw = current(result, "raw")
            edit = {"id": str(uuid4()), "kind": "raw", "baseRevisionId": raw["id"], "origin": "edit",
                    "utterances": [dict(raw["utterances"][0], text="Corrected over HTTPS") ]}
            assert client.post(root + "/revisions", json=edit).json()["needsUpdate"] is True
    finally:
        server.should_exit = True
        thread.join(timeout=5)
        assert not thread.is_alive()


@pytest.mark.parametrize("kind", ["memo", "meeting"])
def test_cleanup_receives_a_self_correction_spanning_same_speaker_asr_fragments(env, kind):
    """Fake cleanup asserts its full input; this tests grouping, not LLM semantics."""
    app, client, providers = env
    first, second = str(uuid4()), str(uuid4())
    fragments = [{"id": first, "startMs": 0, "endMs": 400, "speakerId": None, "text": "let's meet tomorrow."},
                 {"id": second, "startMs": 450, "endMs": 1000, "speakerId": None, "text": "wait, this Friday."}]
    providers.transcribe = lambda _: fragments
    providers.diarize = lambda _, items: ([dict(u, speakerId="one") for u in items], [{"id": "one", "name": "Speaker 1"}])
    inputs = []
    def fake_cleanup(utterance):
        inputs.append(utterance["text"])
        assert "tomorrow" in utterance["text"] and "wait, this Friday" in utterance["text"]
        return "let's meet this Friday."
    providers.cleanup = fake_cleanup
    metadata, audio = register(client, kind=kind)
    result = process(app, client, metadata, audio)
    raw = current(result, "raw")["utterances"]
    cleaned = current(result, "cleaned")["utterances"]
    assert len(inputs) == len(raw) == len(cleaned) == 1
    assert raw[0]["id"] == cleaned[0]["id"] == first
    assert (raw[0]["startMs"], raw[0]["endMs"]) == (0, 1000)
    assert raw[0]["text"] == "let's meet tomorrow. wait, this Friday."
    assert cleaned[0]["text"] == "let's meet this Friday."


def test_cleanup_keeps_different_speakers_proposals_separate(env):
    app, client, providers = env
    fragments = [{"id": str(uuid4()), "startMs": 0, "endMs": 400, "speakerId": None, "text": "let's meet tomorrow."},
                 {"id": str(uuid4()), "startMs": 450, "endMs": 1000, "speakerId": None, "text": "wait, this Friday."}]
    providers.transcribe = lambda _: fragments
    providers.diarize = lambda _, items: ([dict(items[0], speakerId="one"), dict(items[1], speakerId="two")],
                                         [{"id": "one", "name": "Speaker 1"}, {"id": "two", "name": "Speaker 2"}])
    inputs = []
    providers.cleanup = lambda item: (inputs.append(item["text"]) or item["text"])
    metadata, audio = register(client, kind="meeting")
    result = process(app, client, metadata, audio)
    assert inputs == ["let's meet tomorrow.", "wait, this Friday."]
    assert [u["text"] for u in current(result, "cleaned")["utterances"]] == inputs
    assert [u["speakerId"] for u in current(result, "cleaned")["utterances"]] == ["one", "two"]


@pytest.mark.parametrize("operation", ["cleanup", "reprocess"])
def test_job_request_id_prevents_reexecution_after_response_loss_and_restart(env, tmp_path, operation):
    app, client, providers = env
    metadata, audio = register(client)
    result = process(app, client, metadata, audio)
    root = f"/v1/entries/{metadata['id']}"
    payload = {"requestId": str(uuid4())}
    if operation == "cleanup":
        payload["rawRevisionId"] = result["currentRawId"]
    assert client.post(root + "/" + operation, json=payload).status_code == 200
    app.state.engine.run_pending()
    count = len(providers.calls)
    assert client.get(root).json()["status"] == "ready"
    restarted = create_app(tmp_path, providers=providers, start_worker=False)
    with TestClient(restarted) as other:
        other.headers["Authorization"] = client.headers["Authorization"]
        assert other.post(root + "/" + operation, json=payload).status_code == 200
        restarted.state.engine.run_pending()
        assert len(providers.calls) == count
        assert other.post(root + "/cancel", json={"requestId": payload["requestId"]}).status_code == 409
        if operation == "cleanup":
            assert other.post(root + "/cleanup", json=dict(payload, rawRevisionId=str(uuid4()))).status_code == 409


def test_old_cancel_command_does_not_cancel_a_new_job_when_response_is_retried(env):
    app, client, _ = env
    metadata, audio = register(client)
    result = process(app, client, metadata, audio)
    root = f"/v1/entries/{result['id']}"
    client.post(root + "/reprocess", json={"requestId": str(uuid4())})
    cancellation = {"requestId": str(uuid4())}
    assert client.post(root + "/cancel", json=cancellation).json()["status"] == "cancelled"
    assert client.post(root + "/reprocess", json={"requestId": str(uuid4())}).json()["status"] == "queued"
    assert client.post(root + "/cancel", json=cancellation).json()["status"] == "queued"
    app.state.engine.run_pending()
    assert client.get(root).json()["status"] == "ready"


def test_retry_command_is_idempotent_after_recovery(env):
    app, client, providers = env
    providers.fail_cleanup = True
    metadata, audio = register(client)
    entry = process(app, client, metadata, audio)
    assert entry["status"] == "failed"
    providers.fail_cleanup = False
    root = f"/v1/entries/{entry['id']}"
    command = {"requestId": str(uuid4())}
    assert client.post(root + "/retry", json=command).status_code == 200
    app.state.engine.run_pending()
    count = len(providers.calls)
    assert client.post(root + "/retry", json=command).status_code == 200
    app.state.engine.run_pending()
    assert len(providers.calls) == count


def test_oversized_chunked_pairing_json_is_bounded_before_validation(tmp_path):
    app = create_app(tmp_path, providers=FakeProviders(), start_worker=False, pairing_code="bounded-test-code")
    def chunks():
        yield b'{"code":"'
        for _ in range(34):
            yield b"X" * (512 * 1024)
        yield b'","deviceName":"test phone"}'
    with TestClient(app) as client:
        response = client.post("/v1/pair", content=chunks(), headers={"Content-Type": "application/json"})
        assert "content-length" not in response.request.headers
        assert response.status_code == 413
        assert len(response.content) < 200
        assert "X" not in response.text
        # The expired/used credential handler was not reached and bounded chunks
        # replay correctly for a legitimate pairing request afterward.
        valid = client.post("/v1/pair", content=iter([b'{"code":"bounded-test-code",', b'"deviceName":"phone"}']),
                            headers={"Content-Type": "application/json"})
        assert valid.status_code == 200


def test_disk_delete_failure_retains_tombstone_and_retries_audio_removal(env, monkeypatch):
    app, client, _ = env
    from autominutes import store as store_module
    metadata, audio = register(client)
    entry = process(app, client, metadata, audio)
    root = f"/v1/entries/{entry['id']}"
    directory = app.state.service.entry_dir(entry["id"])
    original_rmtree = store_module.shutil.rmtree
    attempts = []
    def fail_first_removal(path, *args, **kwargs):
        attempts.append(Path(path))
        if len(attempts) == 1:
            raise PermissionError("injected filesystem denial")
        return original_rmtree(path, *args, **kwargs)
    monkeypatch.setattr(store_module.shutil, "rmtree", fail_first_removal)
    response = client.delete(root)
    assert response.status_code == 503
    assert response.headers["retry-after"] == "5"
    assert directory.exists()
    assert client.get(root).status_code == 410
    assert client.post("/v1/entries", json=metadata).status_code == 410
    assert app.state.service.db.execute("SELECT COUNT(*) FROM jobs WHERE entry_id=?", (entry["id"],)).fetchone()[0] == 0
    assert app.state.service.db.execute("SELECT data FROM entries WHERE id=?", (entry["id"],)).fetchone()[0] is None
    assert client.delete(root).status_code == 200
    assert not directory.exists()
    assert client.delete(root).status_code == 200
    assert len(attempts) == 3


def test_delivery_is_independent_of_inference(env):
    app, client, providers = env
    metadata, audio = register(client)
    root = f"/v1/entries/{metadata['id']}"
    assert client.post(root + "/complete").status_code == 409
    assert client.get(root + "/parts/0/audio").status_code == 409
    assert client.put(root + "/parts/0", content=audio).status_code == 200
    first = client.post(root + "/complete").json()
    assert first["status"] == "received"
    assert first["audioVerified"] is True
    assert client.post(root + "/complete").json()["receivedAt"] == first["receivedAt"]
    assert client.get(root + "/parts/0/audio").content == audio
    assert client.get(root + "/parts/1/audio").status_code == 404
    assert app.state.service.db.execute("SELECT count(*) FROM jobs").fetchone()[0] == 0
    assert providers.calls == []
    # Downstream processing remains an explicit, independent action.
    assert client.post(root + "/process").json()["status"] == "queued"
    assert client.post(root + "/complete").json()["status"] == "queued"


def test_original_audio_requires_authentication(env):
    _, client, _ = env
    metadata, audio = register(client)
    root = f"/v1/entries/{metadata['id']}"
    client.put(root + "/parts/0", content=audio)
    client.headers.pop("Authorization")
    assert client.get(root + "/parts/0/audio").status_code == 401
    assert client.post(root + "/complete").status_code == 401
