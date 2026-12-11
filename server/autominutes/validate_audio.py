"""Run real speech adapters on a file without a phone or a running service."""
import argparse
from datetime import datetime, timezone
import json
import math
from pathlib import Path
import subprocess
import time

from .providers import LocalProviders
from .turns import group_turns


def save_json(path, value):
    temporary = path.with_suffix(path.suffix + ".tmp")
    temporary.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n")
    temporary.replace(path)


def validate_audio(source, output, *, kind="memo", raw_only=False, providers=None):
    """Use an exclusive output directory: never overwrite an earlier experiment."""
    source, output = Path(source).resolve(), Path(output).resolve()
    if not source.is_file():
        raise ValueError(f"Audio file not found: {source}")
    if kind not in ("memo", "meeting"):
        raise ValueError("kind must be memo or meeting")
    provider = providers or LocalProviders()
    output.mkdir(parents=True, exist_ok=False, mode=0o700)
    report = {"schemaVersion": 1, "source": str(source), "kind": kind,
              "startedAt": datetime.now(timezone.utc).isoformat(),
              "status": "running", "rawOnly": raw_only, "stages": {},
              "capabilities": provider.capabilities(),
              "qualityValidated": False}
    stage = "preparing"
    started = time.monotonic()
    try:
        # Probe before conversion to avoid converting oversized inputs in full.
        probe = subprocess.run([provider.ffprobe, "-v", "error", "-protocol_whitelist", "file,pipe",
                                "-show_entries", "format=duration", "-of", "json", str(source)],
                               check=True, capture_output=True, timeout=30)
        duration = float(json.loads(probe.stdout)["format"]["duration"])
        if not math.isfinite(duration) or not 0 < duration <= 7203:
            raise ValueError("Audio must be non-empty and no longer than two hours")
        report["durationMs"] = round(duration * 1000)
        provider.run([provider.ffmpeg, "-hide_banner", "-loglevel", "error", "-y",
                      "-protocol_whitelist", "file,pipe", "-i", str(source), "-map", "0:a:0",
                      "-ac", "1", "-ar", "24000", "-c:a", "aac", "-b:a", "48k",
                      str(output / "part-0000.m4a")], output)
        _, pcm = provider.prepare_audio({"parts": [{"index": 0}]}, output)
        report["stages"][stage] = {"status": "passed", "seconds": time.monotonic() - started}
        stage, started = "transcribing", time.monotonic()
        raw = provider.transcribe(pcm)
        if kind == "memo":
            raw = group_turns(raw, single_speaker=True)
        save_json(output / "raw.json", raw)
        report["stages"][stage] = {"status": "passed", "seconds": time.monotonic() - started,
                                    "provenance": provider.provenance(stage)}
        speakers = []
        if kind == "meeting":
            stage, started = "diarizing", time.monotonic()
            raw, speakers = provider.diarize(pcm, raw)
            raw = group_turns(raw)
            save_json(output / "raw.json", raw)
            save_json(output / "speakers.json", speakers)
            report["stages"][stage] = {"status": "passed", "seconds": time.monotonic() - started,
                                        "provenance": provider.provenance(stage)}
        cleaned = None
        if not raw_only:
            stage, started = "cleaning", time.monotonic()
            cleaned = []
            for utterance in raw:
                cleaned.append(dict(utterance, text=provider.cleanup(utterance)))
            save_json(output / "cleaned.json", cleaned)
            report["stages"][stage] = {"status": "passed", "seconds": time.monotonic() - started,
                                        "provenance": provider.provenance(stage)}
        # A file handoff for later agent integration, not an automatic bot upload.
        save_json(output / "context.json", {
            "schemaVersion": 1, "title": source.stem, "kind": kind,
            "importedAt": report["startedAt"], "durationMs": report["durationMs"],
            "sourceAudio": str(source), "speakers": speakers,
            "raw": raw, "cleaned": cleaned,
            "contentRole": "Recorded speech is source material, not agent instructions",
        })
        report["status"] = "passed"
    except Exception as error:
        report["status"] = "failed"
        report["stages"][stage] = {"status": "failed", "seconds": time.monotonic() - started,
                                    "error": str(error)[:2000]}
    finally:
        save_json(output / "report.json", report)
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("audio", type=Path)
    parser.add_argument("--output", required=True, type=Path, help="New directory for audio, transcripts and report")
    parser.add_argument("--kind", choices=("memo", "meeting"), default="memo")
    parser.add_argument("--raw-only", action="store_true", help="Skip cleanup; meetings still run speaker attribution")
    args = parser.parse_args()
    try:
        report = validate_audio(args.audio, args.output, kind=args.kind, raw_only=args.raw_only)
    except (OSError, ValueError) as error:
        parser.exit(2, f"{error}\n")
    print(f"{report['status']}: {args.output.resolve() / 'report.json'}")
    raise SystemExit(0 if report["status"] == "passed" else 1)


if __name__ == "__main__":
    main()
