# AutoMinutes 0.1.0 validation

Checked on 2026-11-04. This is a development build for device and model acceptance testing.

## Collected evidence

| Check | Result | Boundary |
| --- | --- | --- |
| Android debug APK | Built successfully | Compilation and packaging; no phone installation performed |
| Android JVM tests | 17 passed, 0 failed/skipped | AtomicFile persistence through repository recreation, final memo/meeting selection, verified Mac audio-removal guard, revision preservation/stale cleanup, conflict recovery across changed anchors/raw sources, local-only history restoration, and TXT/Markdown/HTML export behavior |
| Android lint | 0 errors, 6 warnings | Five dependency-update notices and the custom certificate trust-manager warning; exact SHA-256 leaf pinning is implemented, but Android TLS was not exercised on a device |
| Mac service tests | 35 passed, 0 failed/skipped | Durable uploads/jobs/revisions, pairing/authentication, restart recovery, command idempotency, memo diarization bypass, source-linked turn grouping, conflicts, cancellation, bounded request bodies, and retryable deletion |
| HTTPS integration | Passed inside server suite | Actual Uvicorn HTTPS, self-signed certificate/fingerprint, pairing, upload, process, and revision HTTP roundtrip; deterministic fake AI |
| Conflict contract smoke | Passed | Actual HTTP validators accept restore-then-edit after new Raw anchors, a newer Cleaned source, and restoration of local-only historical text; fake AI and Python HTTP client, not Android device integration |
| Audio plumbing | Passed inside server suite | Actual FFmpeg-generated AAC tones, concatenation without AAC re-encoding, and mono 16 kHz PCM decoding; no speech-quality evidence |
| Shell scripts and CLI | Syntax/help checks passed | Setup/build/start scripts parse; service CLI loads and prints help |

The server run emitted one Starlette/httpx deprecation warning from its test client. Gradle reported that its optional analytics settings could not be written outside the workspace; the build, tests, and lint completed successfully. Neither warning was suppressed.

## Reproduce

From the repository root, with JDK 17 and Android SDK platform 35 installed:

```sh
./scripts/build_android.sh
```

The script runs `:app:assembleDebug :app:testDebugUnitTest :app:lintDebug`. The wrapper pins Gradle 8.9 with its distribution SHA-256. Robolectric's SDK cache and lock are isolated under the app build directory; the shell's HOME is unchanged. Source/build settings target API 35 and support API 26+.

For the Mac service:

```sh
UV_CACHE_DIR=/tmp/autominutes-uv uv venv /tmp/autominutes-server-venv --python python3
UV_CACHE_DIR=/tmp/autominutes-uv uv pip install --python /tmp/autominutes-server-venv/bin/python -e 'server[test]'
/tmp/autominutes-server-venv/bin/python -m pytest server/tests -q
```

The collected server run used Python 3.13. The optional real pyannote stack was not installed for these tests; its documented setup route uses Python 3.11 or 3.12. All AI outputs in automated tests are explicitly fake. The runtime adapters call real whisper.cpp, pyannote, and Ollama when configured; a missing dependency/model produces a visible error and retains completed work. No cloud fallback occurs.

## APK

The debug APK is [app-debug.apk](../android/app/build/outputs/apk/debug/app-debug.apk). Install on a test phone with:

```sh
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

Size: 11,012,377 bytes. SHA-256:

```text
987b5aa5ff428fd61e915b505eae3a967da3fbe2698327b9e6a61dfd2cc0fd44
```

This artifact uses a development signing key. Release signing/distribution has not been configured.

## Remaining acceptance work

Use the intended Android phone and Mac, with the [local model setup](../server/README.md) complete:

1. Start an unpaired/offline voice memo, pause/resume, turn the screen off, stop, review, and save. Restart the app and confirm audio/designation survive. Start another recording, select Multiple speakers after another person joins, and verify the final selection applies to the entire recording.
2. Pair over the same LAN using the Mac's URI/QR. Make the Mac unavailable during upload, then restore connectivity. Confirm processing resumes without duplicate jobs; confirm cleanup failure still exposes Raw.
3. Record representative Mandarin-English speech, including switching languages within a sentence, clear self-corrections spanning ASR fragments, two-speaker disagreement, up to four speakers, quiet speech, and overlap. Compare audio, raw, speaker assignments, and cleaned text. Uncertain/overlapping speech and phone placement can affect accuracy.
4. Record across several native AAC rollover boundaries and a two-hour session. Measure gaps, actual file size/sample rate, foreground recording under screen-off/background conditions, battery use, and interruption recovery. Finalized segments are recoverable; abrupt termination can lose the unfinished segment. The target is mono AAC-LC at 24 kHz/48 kbps, with supported-rate fallback; the approximately 43 MB/two-hour size is an estimate.
5. Edit Raw and Cleaned offline, cause a concurrent Mac revision, and exercise both conflict choices, history restore, regeneration, speaker rename/reassignment/merge/split, and timestamp seeks. Historical editing first restores a new revision; keeping offline edits preserves shared source anchors.
6. Open exported TXT, Markdown, PDF, and standalone HTML5 on the phone. Verify mixed-language text, multipage PDF layout, share-sheet permissions, and offline opening. JVM tests cover text/HTML generation; native PDF rendering and Android sharing remain device gates.
7. Verify Remove phone copy only after Mac verification, audio retrieval when reachable, and Delete everywhere with the Mac offline and after reconnecting. Failed physical deletion must remain retryable.

No physical-phone capture, Android UI/browser rehearsal, real Whisper/diarization/LLM inference, Mac model memory/performance, or mixed-language meeting-quality validation was performed. No model weights were silently downloaded. Browser automation was not used. These gates remain open; automated checks are not release acceptance.
