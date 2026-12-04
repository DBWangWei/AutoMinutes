# AutoMinutes Mac service

This service receives recordings from the Android app over paired HTTPS, keeps original audio, and creates raw and cleaned transcript revisions. It is intended for one person's paired devices on the same local network. The Mac must be awake and this service running to receive or process recordings. The phone can record and queue work while it is unavailable.

## Install

Use Python 3.11 or 3.12 for the optional PyTorch/pyannote stack. The base HTTP service also supports newer Python, but that does not establish compatibility of every AI dependency.

```sh
./server/setup_mac.sh
```

The setup script installs service dependencies into `server/.venv` (or `AUTOMINUTES_VENV`), using the checked-in `uv.lock` when uv is available. It does not install system tools, download model weights, or call an online AI service. Install FFmpeg, whisper.cpp, and Ollama separately, for example using Homebrew:

```sh
brew install ffmpeg whisper-cpp ollama
```

Download a **multilingual** GGML Whisper model supported by your whisper.cpp installation. `small` is an initial baseline, not a validated quality/performance target. English-only `.en` models are rejected. Models are available through the [whisper.cpp download instructions](https://github.com/ggml-org/whisper.cpp/tree/master/models). Put the selected model at a known path and configure it:

```sh
export AUTOMINUTES_WHISPER_MODEL="$HOME/.local/share/AutoMinutes/models/ggml-small.bin"
export AUTOMINUTES_WHISPER_CLI=whisper-cli
ollama serve
```

In another terminal, download the cleanup model explicitly:

```sh
ollama pull qwen2.5:7b
```

`qwen2.5:7b` is the configurable initial local cleanup model. Its memory use and mixed-language editing quality must be measured on the target Mac; there is no claim of meeting-quality validation from the test suite. Set `AUTOMINUTES_OLLAMA_MODEL` to use a different installed model.

### Meeting speaker attribution

Voice memos skip this component completely. For meetings, install the optional local pipeline:

```sh
./server/setup_mac.sh --diarization
```

Accept the [pyannote community-1 model terms](https://huggingface.co/pyannote/speaker-diarization-community-1) and provide a Hugging Face token when loading the model the first time. You can set `HF_TOKEN` in the launching terminal; do not commit it. The first model load may download weights. Processing runs locally, and pyannote usage metrics are disabled in the worker. Alternatively set `AUTOMINUTES_DIARIZATION_MODEL` to a suitable local model directory. CPU is the initial default; `AUTOMINUTES_DIARIZATION_DEVICE` can select another tested PyTorch device.

If speaker attribution is unavailable, raw text already produced by Whisper remains stored and visible, and the job reports an actionable error. Configure the missing dependency/model and Retry; successful earlier stages are reused.

## Start and pair

To verify phone uploads before configuring speech providers, run
`./server/run_mac.sh --receive-only`. The service authenticates, receives and
verifies audio normally, but processing jobs remain queued. Restart with the
same data directory and without this flag when ready to process them.

```sh
./server/run_mac.sh
```

The command prints a time-limited `autominutes://pair?...` link and a terminal QR code. Paste the link into Android Settings, or scan it with a phone camera that opens URI links. Pairing binds the phone to the Mac's certificate fingerprint and returns a device credential; the link expires in ten minutes and can be reused by multiple phones during that period. Restart the command to get a new pairing link; existing paired credentials continue working. Treat the pairing link as a temporary credential.

If the selected Mac address is not the address reachable from the phone:

```sh
./server/run_mac.sh --advertise-host 192.168.1.20
```

The default bind is `0.0.0.0:8765`. macOS may ask to allow incoming connections; both devices need local-network reachability. No public port forwarding is required. Optional `caffeinate -i ./server/run_mac.sh` keeps the Mac from idle sleeping while the process runs; do not assume a closed laptop remains reachable.

Data defaults to `~/.local/share/AutoMinutes`, including SQLite, original uploaded chunks, joined M4A, recognition WAV, raw model outputs, transcript revisions, credentials, and TLS keys. The directory is restricted to the user and the private key to mode 0600. Set `AUTOMINUTES_DATA_DIR` or pass `--data-dir` to choose another location. Back up this directory if durable backup is required; two-device retention is not a separate backup service. Deleting an entry removes its stored audio and revisions while retaining a small tombstone that rejects stale uploads of that ID.

If the filesystem refuses audio removal, Delete commits the tombstone and removes the database transcript/checkpoint data, but returns retryable HTTP 503 rather than reporting complete deletion. Fix disk permissions and repeat Delete; tombstoned entries retry removal until it succeeds. The phone should retain its pending deletion until the Mac acknowledges successful disk cleanup.

## Explicit online cleanup

The default is Ollama on loopback. The service does **not** switch online on a local failure. To deliberately choose a compatible online text-cleanup API, configure all of:

```sh
export AUTOMINUTES_CLEANUP_PROVIDER=openai
export AUTOMINUTES_OPENAI_BASE_URL=https://your-provider.example/v1
export AUTOMINUTES_OPENAI_MODEL=your-model
export AUTOMINUTES_OPENAI_API_KEY=your-key
```

This sends transcript turns to the chosen provider, not the audio. Configuration stays on the Mac; API responses do not expose keys. Compatibility requires Chat Completions with JSON-object output. Doubao recording-file ASR is a future adapter; this release's ASR engine is local whisper.cpp. TTS/RTC is not used for post-meeting transcription.

## API and processing behavior

The shared API contract is [docs/api.md](../docs/api.md). Uploads match manifest SHA-256 and size, verified chunks can resume, and duplicate process requests share one active job. Cleanup, retry, reprocess, and cancel accept stable command UUIDs so retrying after a lost response does not repeat an already completed operation. SQLite checkpoints resume after restart. Voice memo processing has no diarizer calls. Existing revisions and source audio survive retries and reprocessing. Editing raw text marks cleaned text stale and regeneration is explicit. Stale-base edits return 409 so the Android client preserves the unsent edit for resolution. A background result retains its own source revision and cannot replace a concurrent user edit.

Consecutive ASR fragments from the same speaker are grouped into logical turns before the current raw revision is stored, allowing a correction such as "tomorrow" followed by "wait, Friday" to reach cleanup together. Memos group during transcription; meetings group only after speaker attribution. Different speakers and unassigned meeting segments stay separate. Initial bounds are a maximum 1.5-second gap, 60-second span, and 4,000 characters per grouped turn; representative recordings may justify tuning them. Original Whisper JSON is retained alongside the source audio. Raw and cleaned grouped turns share IDs and source intervals for editing and playback.

Cancellation is cooperative. Local subprocesses are checked while running; an in-flight local/online cleanup HTTP request may finish before cancellation is observed, but its result is not published after cancellation. Jobs interrupted by service shutdown are resumed on restart.

## Development checks

### Test a recording without an Android phone

With FFmpeg, FFprobe, whisper.cpp and a multilingual model installed, run from
the repository root (using the Python environment created by setup):

```sh
export AUTOMINUTES_WHISPER_MODEL=/absolute/path/to/ggml-base.bin
server/.venv/bin/python -m autominutes.validate_audio /path/to/audio.wav \
  --output /path/to/new-test-run --raw-only
```

WAV, MP3, M4A and other local formats supported by FFmpeg are accepted. Each
invocation requires a **new** output directory, protecting previous test results.
The command creates phone-like mono AAC, runs the real audio preparation and
speech adapters, and saves `raw.json`, `context.json` and `report.json` with
timestamps, provider provenance and stage timings. The source file is unchanged.
The output directory also retains intermediate audio and model output.

Remove `--raw-only` to exercise configured cleanup. Add `--kind meeting` to run
speaker attribution (requires the optional pyannote dependencies and model even
with `--raw-only`). No fake AI is used by this command. It uses the same provider
configuration as the service, including online cleanup if explicitly selected.
On failure, exit status is 1, the report identifies the failed stage, and any
completed raw transcript remains available. Invalid CLI inputs exit with status 2.
`context.json` is emitted only after all requested stages pass; it is a file for
future agent ingestion, not an automatic bot integration or meeting summary.

This checks file processing, not Android capture, paired upload or ASR quality.
Synthetic speech is suitable for smoke tests; evaluate accuracy and speakers
against consented real conversations before classroom use. A passing report
deliberately retains `qualityValidated: false`.

```sh
UV_CACHE_DIR=/tmp/autominutes-uv uv venv /tmp/autominutes-server-venv --python python3
UV_CACHE_DIR=/tmp/autominutes-uv uv pip install --python /tmp/autominutes-server-venv/bin/python -e 'server[test]'
/tmp/autominutes-server-venv/bin/python -m pytest server/tests -q
```

HTTP/SQLite/revision tests inject deterministic fake AI providers and do not download weights. Media tests generate tones and exercise real FFmpeg AAC assembly/resampling when installed. These checks establish plumbing behavior, not speech recognition, Mandarin-English code-switching quality, speaker accuracy, or cleanup faithfulness. Those require representative meeting recordings and target hardware.
