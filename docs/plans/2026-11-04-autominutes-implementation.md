# AutoMinutes Implementation Plan

> **For Codex:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Execute in this session, using subagent-driven-development for independent implementation and review. The user has authorized implementation and delegated UI choices; do not stop for further routine UI questions.

**Goal:** Deliver a buildable Android recorder and a runnable Mac-hosted transcription/cleanup service with durable offline behavior.

**Architecture:** Native Android captures/persists AAC audio and synchronizes over pinned HTTPS to a paired Mac. The Mac persists jobs and transcript revisions, runs local Whisper/diarization/Ollama adapters, and exposes a client-independent API. Audio and all revisions remain available through failure/retry paths.

**Tech Stack:** Kotlin, Jetpack Compose, Android foreground service and WorkManager, OkHttp, native PDF export; Python 3.11+, FastAPI, SQLite, pytest, FFmpeg, whisper.cpp, optional pyannote.audio, Ollama.

---

## Task checklist

- [x] 1. Freeze API/data contract and create server package.
- [x] 2. Implement persistent upload/job/revision engine and local AI adapters; verify meaningful server tests.
- [x] 3. Create Android build, local models/storage, and secure API client.
- [x] 4. Implement recorder foreground service, draft/review flow, and resumable background sync.
- [x] 5. Implement transcript editing/speakers/history, offline export, and connection/storage settings.
- [x] 6. Run integration/build checks, review specification compliance, then code quality; fix findings.
- [x] 7. Document installation, produce an APK if the SDK/toolchain can be obtained, and report native/model verification boundaries.

## Task 1: Contract and server foundation

Create `docs/api.md`, `server/pyproject.toml`, `server/autominutes/`, and `server/tests/`. The contract uses camelCase JSON, UUID entry/revision IDs, milliseconds for source intervals, and immutable revision snapshots. Pairing is one-time and subsequent entry operations require a device bearer token.

Run contract fixtures through authenticated HTTP tests before implementing the mobile client. Ensure uploaded audio cannot be accepted as verified solely from an HTTP success without matching its manifest digest and size.

## Task 2: Durable server and processing

Create `server/autominutes/store.py`, `api.py`, `pipeline.py`, `providers.py`, `security.py`, and `__main__.py` (module organization may be adjusted without changing ownership or contract). Start with tests for restart recovery, duplicate upload/process requests, partial failure, memo diarization bypass, revisions and stale-base edits. Run `UV_CACHE_DIR=/tmp/autominutes-uv uv run --project server pytest server/tests -q` using a temporary project environment if required by the sandbox.

Keep adapters injected in tests; default runtime adapters invoke real local tools and report concrete setup failures. Group bounded consecutive fragments from the same speaker into a source-linked turn (after diarization for meetings). Cleanup consumes one such turn at a time and preserves its IDs, attribution, and source interval. Existing Pigeon code informs pinned install/native-worker patterns, but its English-only short-clip helper is not the meeting engine.

## Task 3: Android project and persistence

Create `android/settings.gradle.kts`, root/app Gradle files, manifest/resources, and `android/app/src/main/java/com/autominutes/`. Use minimum API 26 and a current supported compile SDK. Implement atomic local metadata, audio manifests and checksums, revision snapshots, pending edits, and Keystore-encrypted pairing credentials. Protect unsubmitted local edits during server refreshes.

Provision build tools under `/tmp` if they are absent. Do not install tools into unrelated user directories. Run the Gradle debug build and unit tests; record any external download/build restriction exactly.

## Task 4: Capture and sync

Create `RecordingService.kt` and `SyncWorker.kt`. Request microphone/notification permissions with explanations; start a microphone foreground service from the visible app. Persist draft mode/audio as capture proceeds. Pause preserves the same recording. Stop finalizes and enters review; Save supplies the final kind and schedules upload/processing. Use native direct AAC encoding and finalized chunk rollover if supported, reporting interruption rather than claiming unfinalized audio is intact.

Verify state handling and upload resumption with tests. Actual screen-off recording, interruptions, gapless rollover, and battery are device gates.

## Task 5: UI, editing, sharing

Create Compose screens in `MainActivity.kt` or focused screen files. Recorder first, secondary shared Recordings list, Settings pairing; recorded UI choices are in the design. Implement raw/cleaned views, timestamp seeks, one-paragraph editing, revisions, speaker management, status/retry/regeneration, and deletion with explicit scope. Export TXT/Markdown/escaped standalone HTML5/native PDF from local data. Use FileProvider/Android share sheet.

Do not introduce remote accounts, mobile inference, or live transcription. Add meaningful tests for stale cleanup after raw edits and export escaping/source-selection behavior rather than tests that mirror Compose layout.

## Task 6: Integration and review

Test an actual authenticated HTTP upload and transcript/revision roundtrip using explicit deterministic test providers. Use two-stage review: specification compliance, then code quality/security/reliability. Recheck changed failure paths after fixes. Run full server tests and the debug APK build once the code stabilizes.

## Task 7: Handoff

Create `README.md`, runnable server setup/start commands, `.env.example` without secrets, and reproducible test/build commands. Keep generated environments, caches, certificates, data, provider credentials, and model downloads out of source control. Report completed artifacts and distinguish compilation, fake-provider integration, real-model inference, and phone validation.

Git metadata is currently read-only in this environment. Source work remains in the authorized workspace; commits/worktree metadata must not be claimed if those operations are blocked. Browser automation, if used, belongs under `/tmp` as instructed by the user.

## Verification outcome

Initial implementation and handoff are complete. The debug APK builds; 17 Android tests and 35 server tests pass; Android lint has no errors (six warnings). Specification and reliability review findings were fixed, including cross-fragment turn cleanup, command replay, changed-source conflict recovery, historical editing/restoration, streamed JSON bounds, and retryable physical deletion. A separate actual-HTTP contract smoke checks the Android restore/replay sequence against server validators. See [validation](../validation.md) for evidence, APK checksum, and remaining real-device/model gates. No release-readiness or meeting-quality claim is made.
