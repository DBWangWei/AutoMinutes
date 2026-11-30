"""Run the optional heavyweight local diarizer outside the web-service process."""
import argparse
import json
import os
from pathlib import Path


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--audio", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    os.environ["PYANNOTE_METRICS_ENABLED"] = "0"
    try:
        from pyannote.audio import Pipeline
        import torch
    except ImportError:
        raise SystemExit("Local speaker attribution is not installed. Use Python 3.11+ and pip install '.[diarization]'; see server/README.md")
    model = os.environ.get("AUTOMINUTES_DIARIZATION_MODEL", "pyannote/speaker-diarization-community-1")
    token = os.environ.get("HF_TOKEN")
    try:
        pipeline = Pipeline.from_pretrained(model, token=token)
        device = os.environ.get("AUTOMINUTES_DIARIZATION_DEVICE", "cpu")
        pipeline.to(torch.device(device))
        result = pipeline(str(args.audio), min_speakers=1, max_speakers=4)
        annotation = getattr(result, "speaker_diarization", result)
        # Prefer exclusive diarization when supplied to avoid assigning one token to
        # simultaneous speakers; retain the original overlap output on disk as well.
        exclusive = getattr(result, "exclusive_speaker_diarization", annotation)
        turns = [{"startMs": round(turn.start * 1000), "endMs": round(turn.end * 1000), "speakerId": speaker}
                 for turn, _, speaker in exclusive.itertracks(yield_label=True)]
        temporary = args.output.with_suffix(".tmp")
        temporary.write_text(json.dumps(turns))
        temporary.replace(args.output)
    except Exception as error:
        raise SystemExit("Local pyannote attribution failed. Accept community-1 model terms and configure HF_TOKEN or a local model path. " + str(error)[:500]) from None


if __name__ == "__main__":
    main()
