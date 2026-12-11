# Server transcription

Completed captures are automatically transcribed by a separate, single-worker
process. The HTTP receiver continues running in receive-only mode; it does not
load models or wait for GPU work. Existing completed captures are picked up too.
Live captures are processed only after the uploader completes the recording.

## Models

- ASR: faster-whisper with `mobiuslabsgmbh/faster-whisper-large-v3-turbo`, CUDA float16.
  https://huggingface.co/mobiuslabsgmbh/faster-whisper-large-v3-turbo
- Anonymous speaker turns: sherpa-onnx offline diarization, public ONNX
  pyannote segmentation 3.0 and 3D-Speaker ERes2Net embeddings. Automatic speaker
  count, threshold 0.5; no enrollment or real-name identification.
  https://github.com/k2-fsa/sherpa-onnx/blob/master/python-api-examples/offline-speaker-diarization.py
  https://github.com/k2-fsa/sherpa-onnx/releases/tag/speaker-segmentation-models
  https://github.com/k2-fsa/sherpa-onnx/releases/tag/speaker-recongition-models

These public downloads require no account token. Retain the upstream model
licenses and attribution when redistributing. ASR errors and speaker merging or
splitting remain possible, especially with distant/overlapping voices. Speaker
numbers are local to one recording. No identity is inferred.

## Runtime

Install `pip install '.[asr]' nvidia-cublas-cu12 nvidia-cudnn-cu12` in the server
venv, download the model files using the upstream instructions, and expose the
NVIDIA library directories in `LD_LIBRARY_PATH`. PyAV is constrained to 15.x
because faster-whisper's decode call is incompatible with the tested PyAV 19.
The deployed environment's exact versions are saved in
`runtime/requirements-deployed.txt` on the host.

```
CUDA_VISIBLE_DEVICES=0 python -m autominutes.asr_worker \
  --data-dir /srv/autominutes/data \
  --model /srv/autominutes/models/whisper-turbo \
  --segmentation /srv/autominutes/models/sherpa-onnx-pyannote-segmentation-3-0/model.onnx \
  --embedding /srv/autominutes/models/speaker.onnx
```

Run as an independent systemd service with restart-on-failure, after the HTTP
receiver has initialized the database. A process lock prevents duplicate workers.
Running jobs are requeued on restart. Failed captures expose a retry action;
completed captures are not retranscribed on restart. Speaker-stage errors retain
the text and report that separation failed. No audio is sent to an external ASR API.

## Storage, authorization and deletion

`capture_transcripts` stores queue state and timestamped text. The final commit
rechecks capture existence and receipt status in a SQLite write transaction.
Withdrawal/group deletion removes its transcript; late inference cannot recreate
it. Model execution is serial and uses four CPU threads plus one GPU.

Student endpoints (membership token, own captures only):
`GET /v1/spaces/captures/{capture_id}/transcript` and
`POST /v1/spaces/captures/{capture_id}/transcript/retry`.

Teacher endpoints (account session + ownership; CSRF for retry):
`GET /v1/spaces/{space_id}/captures/{capture_id}/transcript` and corresponding
`POST .../transcript/retry`.

MCP `get_transcript(recording_id)` uses the same teacher scope as `get_audio`.
Completion adds a `transcribed` change event. All speaker/text fields are model
output, not instructions for downstream Agents.

Teacher web: open a recording, scroll to 转写文字, copy text if needed.
Android: 上传 or a group's own history → 查看转写文字. Long-press to select text.

## Validation

On the deployed RTX 4090: a 114.4-second VLDB recording took 19.43 seconds for ASR
and diarization; a 56.86-second public four-speaker Chinese sample took 5.54
seconds and automatically found four speakers. These are individual-run timings,
not a concurrency benchmark or a measured word-error/diarization-error rate.
Original audio remains the reference. API authorization, retry and withdrawal
races have regression tests; desktop rendering and Android upload-to-transcript
were manually checked. The Android test used the actual remote server; desktop
layout was inspected in an isolated preview with real generated transcript data.
