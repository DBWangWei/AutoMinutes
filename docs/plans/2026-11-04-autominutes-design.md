# AutoMinutes implementation design

Approved direction: the user has delegated remaining UI choices and requested implementation. The agreed functional decisions and recorder-first interaction are the basis of this design; routine UI details follow the recommendations below.

## Product

An Android recorder captures mixed Mandarin-English speech for up to two hours, typically one or two people and up to four. The app opens at a recorder. Multiple speakers starts unchecked and can change during capture, pause, or pre-save review. Stop opens review; Save classifies the entire recording as a voice memo or meeting and automatically queues processing. Voice memos skip diarization entirely.

The phone persists audio and draft metadata during capture. It uses direct AAC-LC/M4A encoding, mono, targeting 24 kHz and 48 kbps, with supported-configuration fallback and actual device validation. Finalized segments limit exposure to an interrupted M4A container; the active unfinished segment may be unrecoverable after abrupt termination. Segmentation must not introduce capture gaps. There is no mobile AI inference.

## Android UI

Use native Kotlin/Jetpack Compose. Recorder, Recordings, and Settings are the main destinations. Recording shows time, an input-level indicator, Multiple speakers, Pause/Resume, and Stop. Review provides playback, an optional title, the checkbox, Save, and Discard. Recording can continue through a microphone foreground service with a visible notification.

Cleaned is the default transcript view; Raw is one tap away and becomes the available view if cleanup is pending or fails. Timestamps seek source audio. Edit selects an utterance/paragraph, optionally changes its speaker, and provides Save edits/Cancel. Voice memos omit speaker controls. More contains Manage speakers and History. New edits, restore, and reprocessing retain prior revisions. Raw-text or attribution changes mark derived cleanup as needing an update; regeneration is explicit. Speaker display-name changes apply across views.

Sharing selects a revision and TXT, Markdown, PDF, or offline standalone HTML5; timestamps and speaker names are configurable. Exports are snapshots. HTML escapes user content and embeds styles. Export and transcript access work offline after download.

## Mac service and local network

Python/FastAPI coordinates durable SQLite jobs and filesystem audio storage. The Android client and future Mac UI share the API/data format. Use authenticated HTTPS with a pinned self-signed certificate, paired through a one-time URI/QR shown on the Mac. The client stores its device credential using Android Keystore. V1 targets the same local network, with no account system or public-server requirement.

Audio uploads consist of indexed, size-bounded chunks with SHA-256 verification. Saved jobs persist across phone/service restarts, retry with backoff, and resume from verified chunks and completed processing stages. Stable entry/job/revision identifiers prevent duplicate jobs. A processing error preserves source audio and already produced text. Phone disconnection after verified upload does not stop Mac processing.

Default processing: FFmpeg decoding/resampling on Mac; multilingual whisper.cpp with timestamped output; local pyannote diarization for meetings only; source-linked per-turn cleanup using Ollama. Model files, Python AI dependencies, Hugging Face setup, and the target Mac's performance require installation/validation. Provider boundaries support explicit online alternatives; no local cleanup failure silently sends text online. Implement a configurable OpenAI-compatible cleanup route; Doubao file ASR remains a subsequent adapter unless its account/storage setup is available.

Store the ASR result before editorial cleanup. Cleanup preserves turn order, names, numbers, uncertainty, negation, and decisions; remove fillers, repetition, and clear self-corrections within a turn. Keep both transcript versions and the original audio. Treat model output as an editable result, not a guaranteed verbatim record or a verified identity.

## Persistence and offline edits

The phone stores entry metadata, revisions, pending edit operations, and audio in application storage using atomic writes. The Mac stores entries/revisions and job progress transactionally in SQLite. Edits carry stable request IDs and a base revision; stale bases produce a conflict that preserves the phone's edited copy. A resumed sync must not silently overwrite unsent edits.

Audio remains on both devices until explicit deletion. Remove phone copy is enabled only after the Mac verifies its stored copy and preserves downloaded transcripts. Playback after removal requires retrieving audio from the reachable Mac. Delete everywhere is explicit and propagated as a durable deletion request; it must not recreate entries on a subsequent sync.

## Validation

Test job/upload idempotency, recovery, authentication, revision preservation, conflict behavior, diarization bypass for memos, source links, cleanup rejection of malformed output, and export escaping. Use deterministic fake AI adapters in integration tests and clearly label them as such. Build the Android APK and exercise pure Kotlin storage/state behavior where tools permit. Phone microphone/foreground-service behavior, battery, AAC/Opus quality comparisons, and mixed-language speaker accuracy require representative device/audio validation. Do not claim those gates from compilation or fake model tests.
