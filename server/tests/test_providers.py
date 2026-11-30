"""Actual media plumbing plus mocked network/CLI outputs; these are not ASR-quality tests."""
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import wave

import httpx
import pytest

from autominutes.providers import LocalProviders
from autominutes.security import certificate, pairing_uri


def test_actual_ffmpeg_joins_aac_without_reencoding_and_decodes_for_recognition(tmp_path):
    if not shutil.which("ffmpeg") or not shutil.which("ffprobe"):
        pytest.skip("FFmpeg/FFprobe not installed")
    for index, frequency in enumerate((440, 660)):
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", f"sine=frequency={frequency}:duration=0.5",
                        "-ar", "24000", "-ac", "1", "-c:a", "aac", "-b:a", "48k", str(tmp_path / f"part-{index:04d}.m4a")], check=True)
    provider = LocalProviders()
    original, pcm = provider.prepare_audio({"parts": [{"index": 0}, {"index": 1}]}, tmp_path)
    assert original.stat().st_size > 0
    with wave.open(str(pcm)) as recording:
        assert recording.getframerate() == 16000
        assert recording.getnchannels() == 1
        assert recording.getsampwidth() == 2
        assert 1 <= recording.getnframes() / 16000 <= 1.2


def test_timestamped_whisper_cli_adapter_uses_multilingual_transcription(tmp_path, monkeypatch):
    model = tmp_path / "ggml-small.bin"
    model.write_bytes(b"test fake model marker, not a real model")
    monkeypatch.setenv("AUTOMINUTES_WHISPER_MODEL", str(model))
    provider = LocalProviders()
    calls = []
    def fake_cli(arguments, directory):
        calls.append(arguments)
        (tmp_path / "whisper.json").write_text(json.dumps({"transcription": [{"offsets": {"from": 10, "to": 900}, "text": " 我们 Friday meeting。 "}]}))
    monkeypatch.setattr(provider, "run", fake_cli)
    result = provider.transcribe(tmp_path / "recognition.wav")
    assert result[0]["text"] == "我们 Friday meeting。"
    assert result[0]["startMs"] == 10
    assert calls[0][calls[0].index("-l") + 1] == "auto"
    assert "-tr" not in calls[0]
    assert "-ojf" in calls[0]


def test_english_only_model_is_rejected(tmp_path, monkeypatch):
    model = tmp_path / "ggml-base.en.bin"
    model.write_bytes(b"not a model")
    monkeypatch.setenv("AUTOMINUTES_WHISPER_MODEL", str(model))
    with pytest.raises(RuntimeError, match="English-only"):
        LocalProviders().transcribe(tmp_path / "audio.wav")


def test_cleanup_rejects_bad_json_and_never_changes_to_cloud(monkeypatch):
    requests = []
    transport = httpx.MockTransport(lambda request: (requests.append(str(request.url)) or httpx.Response(200, json={"message": {"content": "not JSON"}})))
    real_client = httpx.Client
    monkeypatch.setattr(httpx, "Client", lambda **kwargs: real_client(transport=transport))
    monkeypatch.setenv("AUTOMINUTES_OPENAI_API_KEY", "test-secret-not-used")
    with pytest.raises(RuntimeError, match="malformed JSON"):
        LocalProviders().cleanup({"text": "嗯，Friday。"})
    assert requests == ["http://127.0.0.1:11434/api/chat"]


def test_cleanup_preserves_source_by_returning_only_validated_text(monkeypatch):
    def response(request):
        payload = json.loads(request.content)
        assert payload["stream"] is False
        assert payload["format"] == "json"
        return httpx.Response(200, json={"message": {"content": '{"text":"我们 Friday 再讨论。"}'}})
    real_client = httpx.Client
    monkeypatch.setattr(httpx, "Client", lambda **kwargs: real_client(transport=httpx.MockTransport(response)))
    assert LocalProviders().cleanup({"text": "嗯，我们 Friday 再讨论。"}) == "我们 Friday 再讨论。"


def test_local_cleanup_cannot_be_routed_to_a_remote_ollama_host(monkeypatch):
    monkeypatch.setenv("AUTOMINUTES_OLLAMA_URL", "https://example.com")
    with pytest.raises(ValueError, match="loopback"):
        LocalProviders()


def test_tls_fingerprint_is_stable_and_private_key_permissions_are_restricted(tmp_path):
    from cryptography import x509
    from cryptography.hazmat.primitives.serialization import Encoding
    cert, key, fingerprint = certificate(tmp_path)
    assert len(fingerprint) == 64
    assert hashlib.sha256(x509.load_pem_x509_certificate(cert.read_bytes()).public_bytes(Encoding.DER)).hexdigest() == fingerprint
    assert key.stat().st_mode & 0o777 == 0o600
    assert certificate(tmp_path)[2] == fingerprint
    assert "fingerprint=" + fingerprint in pairing_uri("192.168.1.5", 8765, fingerprint, "test")
