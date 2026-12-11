"""Real media conversion with explicitly fake AI; not speech-quality evidence."""
import json
import shutil
import subprocess

import pytest

from autominutes.providers import LocalProviders
from autominutes.validate_audio import validate_audio


class FakeSpeech(LocalProviders):
    def transcribe(self, pcm):
        return [{"id": "u1", "startMs": 0, "endMs": 300, "speakerId": None, "text": "明天讨论。"}]

    def diarize(self, pcm, utterances):
        raise RuntimeError("test diarization unavailable")

    def cleanup(self, utterance):
        raise RuntimeError("test cleanup unavailable")

    def provenance(self, stage):
        return {"provider": "explicit-test-fake"}


@pytest.fixture
def audio(tmp_path):
    if not shutil.which("ffmpeg") or not shutil.which("ffprobe"):
        pytest.skip("FFmpeg/FFprobe not installed")
    path = tmp_path / "input.wav"
    subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i",
                    "sine=frequency=440:duration=0.5", str(path)], check=True)
    return path


def test_raw_only_exports_context_without_requiring_cleanup(audio, tmp_path):
    output = tmp_path / "result"
    result = validate_audio(audio, output, raw_only=True, providers=FakeSpeech())
    assert result["status"] == "passed"
    context = json.loads((output / "context.json").read_text())
    assert context["raw"][0]["text"] == "明天讨论。"
    assert context["cleaned"] is None
    assert result["qualityValidated"] is False
    with pytest.raises(FileExistsError):
        validate_audio(audio, output, raw_only=True, providers=FakeSpeech())


@pytest.mark.parametrize("kind,stage", [("memo", "cleaning"), ("meeting", "diarizing")])
def test_failure_retains_raw_and_reports_failed_stage(audio, tmp_path, kind, stage):
    output = tmp_path / "result"
    result = validate_audio(audio, output, kind=kind, providers=FakeSpeech())
    assert result["status"] == "failed"
    assert result["stages"][stage]["status"] == "failed"
    assert json.loads((output / "raw.json").read_text())[0]["text"] == "明天讨论。"
    assert json.loads((output / "report.json").read_text()) == result
    assert not (output / "context.json").exists()


def test_invalid_audio_creates_failure_report(tmp_path):
    source = tmp_path / "bad.wav"
    source.write_text("not audio")
    output = tmp_path / "result"
    result = validate_audio(source, output, providers=FakeSpeech())
    assert result["status"] == "failed"
    assert result["stages"]["preparing"]["status"] == "failed"
    assert not (output / "raw.json").exists()
