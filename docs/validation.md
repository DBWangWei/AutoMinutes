# AutoMinutes 0.1.0 validation

## Follow-up: 2026-11-30

Rebuilt with JDK 17, SDK 35 and Gradle 8.9. Assemble, all 17 JVM tests and
lint passed (0 errors, the same 6 warnings). The following checks used an
Android 15 ARM64 emulator with host audio disabled, ADB UI interaction, and a
separate HTTPS test service with real media/storage but explicitly fake AI:

- Runtime permissions, pause/resume, background/screen-off recording, save,
  force-stop and app restart retained a 75-second AAC recording and its hash.
- Real paired HTTPS upload and receipt verification matched the source file.
- A second recording crossed a segment boundary; force-stop and restart
  recovered two playable segments totaling 140.544 seconds and retained the
  meeting designation. This does not guarantee recovery of every unfinished
  segment on every device.
- Saving while the Mac service was stopped retained the audio; restoring the
  service caused automatic upload of both segments with one processing job.
- Found and fixed a LAN-only scheduling defect: WorkManager's `CONNECTED`
  constraint requires validated internet on API 26+, even when the paired Mac
  is reachable. Sync now attempts the pinned endpoint and retries failures.
  Existing jobs from an older APK need **Check Mac** once to replace their old
  constraints. Status polling still uses linear backoff and may lag the server.

These checks do not establish acoustic quality, real diarization/cleanup,
physical-phone behavior, two-hour endurance, battery use or call/Bluetooth
interruption handling. The earlier results and remaining acceptance work below
are retained as the historical 2026-11-04 baseline; its APK hash is not the new
build's hash. The new debug APK SHA-256 is
`8fcfb8bb7993f4c8bb0041153b895238cf016701b7cdba81ef76df01dbbeb037`.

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

## Receiving dashboard and stable identity

- Python contract suite: 49 tests passed after adding stable receiver identity.
- Identity test recreates the service against the same data directory, verifies
  the receiver token remains unchanged and prior spaces remain accessible.
- Chrome browser verification against an isolated localhost preview: login,
  creation of an ungrouped lab space, invitation URL/QR rendering and empty-state
  display passed. Screenshot inspected for desktop layout. Preview invitation
  fingerprint is explicitly synthetic and is not a working device invitation.
- The primary in-app browser timed out twice; existing Chrome DevTools was used
  instead. No user production receiver data was modified.

## Deployment configuration

- Docker Compose configuration validates with `deploy/.env.example`.
- CLI rejects `--http` unless a public HTTPS origin is explicitly configured.
- Container build/run remains unverified: Docker CLI is installed but the daemon
  was not running (`docker.sock` missing). No public deployment was performed.
- After heartbeat updates, Android assemble/unit tests/lint pass; Python suite
  remains 49 passing tests. Live capture sends periodic status even while paused.

## Live recovery and original-file round trip

Emulator tests on the receiving-space flow (isolated service/data):
- While the receiver was stopped, capture continued with the screen locked;
  finalized audio remained local and receivedParts stayed empty.
- After the same receiver data directory was restarted, WorkManager delivered
  both segments without a manual retry. Final receipt was `received`; both
  segment lengths and SHA-256 hashes matched, and FFmpeg decoded both fully.
  Recovery followed WorkManager backoff rather than immediate reconnection.
- System file picker imported a three-second MP3 tone fixture. It stayed
  `local_only`, uploadRequested=false, preserved its .mp3 extension and original
  SHA-256. This is a transport/playback fixture, not ASR accuracy evidence.
- Original export opened Android's share chooser (no recipient selected). The
  exported MP3 hash exactly matched the original source.

## Discussion and feedback browser walkthrough

Chrome verified creation/selection of a named discussion and generation of its
invitation. An isolated test member uploaded an actual three-second MP3 tone,
then explicitly labelled fixture feedback was published through the API. The
receiver view displayed the correct discussion, receipt, summary, question,
producer label and evidence link. Clicking the evidence link emitted a browser
`playing` event with duration=3 and readyState=4. This verifies presentation and
playback, not real model interpretation.

SSH push succeeded to limafang/AutoMinutes branch `codex/audio-intake`; the remote
head was checked against local HEAD. HTTPS CLI and connector write paths remain
unavailable, but the existing SSH key provides the authorized push path.

## Local playback and deletion walkthrough

A 20-second synthetic MP3 fixture was seeded only into the test emulator to make
playback timing observable. UI playback reached one second, paused, and retained
that position across another snapshot. Seeking to the middle and pausing yielded
12/20 seconds. The separately imported three-second fixture was renamed through
the UI and persisted as `renamed-fixture`. Local deletion was then tested on an
uploaded outage-recovery recording: the phone entry directory disappeared while
the server retained `received` status and both original SHA-256 hashes.

Direct legacy uploads now also snapshot encrypted destination credentials before
queueing, matching receiving-space behavior. Android build, tests and lint pass
after this change; existing pre-snapshot legacy records retain compatibility.
