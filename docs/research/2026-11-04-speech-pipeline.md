# Speech processing and recording research

Checked: 2026-11-04. Evidence is documentation and source-code inspection, not a running pipeline, device benchmark, or recognition-quality evaluation. No web-fetch scripts were used; the user asked that the skill not be used.

## Preferred processing approach

The phone records and retains audio. After recording stops, a Mac service coordinates transcription, speaker attribution, and LLM cleanup, then returns both transcript versions and their relationship to the recording.

The user has added a voice memo mode for a single speaker. This uses the same recording, transcription, cleanup, and revision workflow while skipping speaker diarization and attribution entirely. Meeting mode retains the speaker pipeline described below.

| Mac processing choice | Benefits | Costs and missing pieces |
| --- | --- | --- |
| Local models | Can keep meeting content on personal devices and work without external speech services after model setup | Model setup and Mac processing resources; local diarization and cleanup need their own engines |
| Online providers | Managed recognition and potentially integrated speaker clustering | Account setup, network availability, usage costs, and meeting data sent to the selected provider |
| A Mac service with replaceable local/online providers | Supports both choices behind a shared meeting format; reusable by a future Mac app | Needs capability checks and consistent timestamps, speaker labels, errors, and provenance across providers |

The third approach is preferred and matches the user's request. Mac-local Whisper is the selected default transcription provider for version 1; a local Mac LLM is now the selected default cleanup route. Online providers are an explicit alternative, with no automatic switch from local cleanup to cloud processing. ASR, diarization, and cleanup may have different providers; the particular local cleanup and diarization models remain to be evaluated.

## Findings from the supplied links

### EMQX and Volcengine RTC

[The supplied EMQX quick start](https://docs.emqx.com/en/emqx/latest/develop/emqx-ai/rtc-services/volcengine-rtc/quick-start.html) builds a real-time voice agent with RTC, streaming ASR, TTS, LLM callbacks, and MCP/MQTT tools. It distinguishes ASR from TTS. Its public callback requirement applies to that real-time agent architecture; it does not establish a requirement to expose AutoMinutes' Mac service publicly.

For this app's selected post-meeting workflow, use file transcription rather than introducing the whole RTC agent stack.

### The supplied Doubao page is TTS

[The supplied Doubao page](https://docs.volcengine.com/docs/lake-ai-service/text-to-speech-doubao-speech-large-model?lang=en) describes a Lake AI Service operator wrapping speech synthesis. It accepts text and produces audio. It is not the transcription API needed by AutoMinutes.

### Relevant Doubao file-recognition API

[Doubao recording-file recognition, standard HTTP API](https://docs.volcengine.com/docs/doubao-voice/large-model-recording-file-recognition-standard-version-api?lang=zh) documents an asynchronous submit/query workflow:

- Supply an audio URL and query the recognition job afterward.
- When `language` is not supplied, the documented supported speech includes Mandarin and English, plus specified dialects. This alone does not prove good recognition when languages switch within a sentence; test representative meetings.
- `enable_speaker_info=true` requests speaker clustering. The provider says results are better below 10 speakers and explicitly notes limitations when volume or distance changes significantly.
- `show_utterances=true` returns utterance text and start/end timestamps in milliseconds.
- `enable_ddc` is optional readability smoothing that removes disfluencies and repetitions. Keep it false for the original ASR output; perform editorial cleanup as a separate stage and store both versions.
- `enable_itn` defaults to true, so ASR text may already normalize spoken numbers and similar forms. A raw transcript means the preserved ASR result before our editorial cleanup; it is not a guarantee of literal verbatim speech. Keep the source recording and record provider settings.
- The documented audio containers are `raw`, `wav`, `mp3`, and `ogg`, with raw/Opus encoding configuration. Do not assume direct AAC/M4A support for this endpoint. Decode or convert on the Mac when necessary.
- The audio URL must be readable by the provider. A private LAN address on the Mac is insufficient. The integration needs a suitable provider-readable audio location, such as a temporary object-store URL, with access lasting long enough for the job.
- The documentation includes a file-size limit below 512 MB. This is not independent proof that any proposed 2-hour workflow meets all service constraints; check the selected service version and test long recordings.

## Pigeon reuse: verified source evidence

The sibling repository `../weiw-pigeon` contains commit `2ce9109` (`feat: release Pigeon 1.0.3 with local voice`). The version notes explicitly describe local `whisper.cpp` on the presenting Mac.

Relevant files:

- `docs/versions/1.0.3/README.md`, especially its Local Whisper runtime section.
- `typst-to-pigeon/assets/pigeon-template/scripts/setup_voice.py`.
- `typst-to-pigeon/assets/pigeon-template/scripts/whisper-helper/main.cpp` and `CMakeLists.txt`.
- `typst-to-pigeon/assets/pigeon-template/scripts/voice_worker.py`.
- `typst-to-pigeon/assets/pigeon-template/scripts/serve.py`.

Useful patterns include pinned downloads with checksum verification, native arm64 setup on macOS, a persistent helper that keeps the model loaded, subprocess isolation, bounded input, and explicit ready/error states.

The existing helper is not a drop-in meeting engine:

- Setup pins `whisper.cpp` 1.9.5 and an English-only `base.en` model. AutoMinutes needs a suitable multilingual model and mixed-language evaluation.
- GPU inference is disabled in `main.cpp`, and Metal is disabled in its CMake configuration. Reuse should not assume that Pigeon's existing runtime uses Apple GPU acceleration.
- It takes short PCM blocks (at most 192,000 samples, about 12 seconds at 16 kHz), fixes the configured language, disables timestamps, and joins recognized segments into one text response.
- It provides no meeting-wide speaker diarization or stable speaker identity mapping.
- Its HTTP service binds to loopback and validates localhost access. An Android-to-Mac service needs its own paired network interface; simply using Pigeon's endpoint does not make it phone-accessible.
- The original 1.0.3 version notes say recordings and transcripts are not persisted. AutoMinutes explicitly requires persistence and offline recovery.

Use Pigeon as an implementation reference for a local provider adapter, keeping AutoMinutes independent of its presentation server. The sibling checkout was inspected read-only; no code was copied, built, installed, or run.

[Upstream whisper.cpp](https://github.com/ggml-org/whisper.cpp) documents Apple Silicon acceleration through Metal/Core ML. Its CLI documents 16-bit WAV input and an FFmpeg conversion example using 16 kHz mono PCM. Conversion, if needed, belongs on the Mac. [Whisper](https://github.com/openai/whisper) provides multilingual speech recognition; local speaker diarization remains a separate capability, for which [pyannote.audio](https://github.com/pyannote/pyannote-audio) is one candidate to evaluate.

## Proposed phone recording profile

Recommended baseline to evaluate: AAC-LC in an M4A container, mono, 24 kHz, target 48 kbps. Record directly through Android's media encoding facilities; do not first save a large PCM file and then run a separate compression pass.

| Candidate | Approximate size for 2 hours | Trade-off |
| --- | ---: | --- |
| AAC-LC, mono, 24 kHz, 48 kbps in M4A | 43.2 MB | Preferred baseline: Android encoder support and straightforward playback/sharing |
| Opus, mono, 24 kbps in Ogg | 21.6 MB | Smaller speech recording; platform encoding starts at Android 10 and actual encoding cost and quality need comparison |
| PCM, mono, 16 kHz, 16-bit WAV | 230.4 MB | Simple uncompressed recording but substantially larger storage and transfer |

Sizes use decimal MB, exclude container overhead, and assume the stated bitrate. They are arithmetic estimates, not measured file sizes.

[Android's supported-format table](https://developer.android.com/media/platform/supported-formats) lists AAC-LC encoding/decoding, M4A support, mono support, and standard sampling rates between 8 and 48 kHz. It lists Opus encoding from Android 10. [The MediaRecorder guide](https://developer.android.com/media/platform/mediarecorder) documents capturing and encoding microphone input directly.

These sources establish platform support, not that this exact profile has the lowest battery use or preserves recognition and diarization quality on the target phone. Do not assume AAC is hardware-accelerated on every device. Inspect supported configurations and measure actual settings, CPU, battery, distant/quiet speech, and speaker attribution. If the proposed sampling rate is unsupported or the profile fails quality checks, choose a supported profile based on that evidence.

Compare AAC with Opus on the target phone before fixing a release default. Speaker attribution must be evaluated as well as words: a small file and an understandable playback sample do not establish reliable speaker clustering. Retain original source audio and perform provider-specific decoding/resampling on the Mac.

## Recommended behavior while the Mac is unavailable

The user has confirmed that recording must succeed and audio must remain on the phone when the server is closed or unreachable. The following details are proposed design behavior for review:

1. Save the recording and its meeting metadata locally before any transfer is required.
2. Use a durable waiting queue that survives app restarts. A meeting can remain playable and renameable while waiting; previously downloaded transcripts remain accessible.
3. Once the Mac is reachable, transfer using retry/resume support. Check completion and audio integrity; use stable meeting/job identifiers so a retried transfer does not create duplicate work or duplicate paid provider jobs.
4. Preserve the local recording after transfer. Do not delete the phone's only copy merely because an upload request completed. The final retention policy is still open.
5. Persist processing progress and finished results on the Mac. Losing phone connectivity after a successful upload should not cancel the job; the phone can download results later.
6. Distinguish waiting for the Mac, transferring, processing, ready, and failed/retryable states. Keep an explicit manual retry, and use OS-scheduled, bounded retries rather than continuous polling that drains the phone battery. Immediate background execution is subject to Android scheduling.
7. If an online provider fails, retain all audio and completed stages. Do not silently switch to an external provider or restart a billable job without tracking its existing identifier.
8. Recording durability must address interrupted or unfinalized M4A containers. Evaluate short, independently finalized segments with one continuous audio timeline; ensure segmentation introduces no missing audio. The segment duration and capture strategy are not yet chosen or tested.

Subsequent decisions select same-local-network access for version 1, Mac-local Whisper for transcription, and a local Mac LLM for cleanup by default. Reprocessing must preserve existing edits in earlier revisions; raw-text corrections mark the cleaned version as needing an explicit regeneration. Retain audio on both devices until deletion, offering removal of phone audio after the Mac verifies its copy. Pairing, upload network policy, detailed revision relationships, particular cleanup and diarization models, and edit ownership/conflicts remain open. UI design and development remain subsequent stages.
