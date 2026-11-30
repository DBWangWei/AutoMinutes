# AutoMinutes

Android meeting and voice-memo recorder with a Mac-hosted speech-processing service. Record offline on the phone, then automatically transfer over the same local network when the paired Mac is available. All AI runs on the Mac by default.

## What is implemented

- Recorder-first Android UI with pause/resume, a microphone foreground notification, and post-stop review.
- Optional **Multiple speakers**, unchecked by default. Change it during capture or before Save: unchecked saves a voice memo, checked saves a meeting. The final selection applies to the whole recording.
- Direct AAC/M4A capture, mono, targeting 24 kHz / 48 kbps (approximately 43 MB for two hours), with supported-rate fallback. Short finalized segments and atomic metadata support draft recovery; the active unfinished segment may be lost after an abrupt interruption.
- Save automatically queues verified, resumable upload to the paired Mac. The phone retains recordings while the Mac is unavailable.
- Mac pipeline: FFmpeg → multilingual whisper.cpp → local speaker diarization for meetings only → local Ollama cleanup. Speaker labels are anonymous until renamed; intended support is up to four speakers.
- Raw and cleaned transcripts, source timestamps/playback, paragraph editing, speaker rename/merge/split/reassignment, revision history and restore, and explicit regeneration after raw edits.
- Offline TXT, Markdown, PDF, and self-contained HTML5 export of the selected revision.
- Retain audio on both devices; remove phone audio only after Mac verification; explicit deletion propagates to the Mac with a tombstone that prevents stale uploads from restoring it.
- Paired HTTPS, a pinned Mac certificate, and Android Keystore-encrypted device credentials. No account system or public internet endpoint is required.

This is the initial implementation. Build/test results establish software integration, not mixed Mandarin-English accuracy, speaker quality, phone battery use, or live microphone behavior. See [validation](docs/validation.md) for collected evidence and remaining device/model gates.

## Start the Mac service

Follow [server/README.md](server/README.md) to install FFmpeg, whisper.cpp, a **multilingual** Whisper model, Ollama plus a cleanup model, and the optional pyannote model/dependencies needed for meetings. Voice memos skip pyannote.

```sh
./server/setup_mac.sh
# Configure model paths and install local models as described in server/README.md.
./server/run_mac.sh
```

The service prints a one-time pairing link and QR code. Open **Settings** in Android and paste the link, or scan it with a phone camera that can open the pairing URI. Both devices must reach each other on the same local network. Keep the Mac awake and service running to process; recording does not require a connection.

The default speech engine is local whisper.cpp. Optional online text cleanup requires explicit configuration on the Mac and has no automatic fallback. Doubao file ASR is a future provider adapter; TTS/RTC is not part of this post-meeting pipeline.

## Build/install Android

Requires JDK 17 and Android SDK platform 35. Open `android/` in Android Studio, or configure the SDK through `ANDROID_HOME`/`android/local.properties`, then:

```sh
./scripts/build_android.sh
# Or, from android/:
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

APK: `android/app/build/outputs/apk/debug/app-debug.apk`. This is a debug build for development and device testing.

```sh
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

Minimum Android version is 8.0 (API 26). Runtime microphone and, on recent Android versions, notification permission are requested when starting capture. Allow microphone access to record.

## Use

1. Tap **Record**. Select **Multiple speakers** if another person joins; you can also change it after stopping.
2. **Stop**, review audio/title, then **Save**. Unpaired or unreachable Macs leave the recording queued locally.
3. Open **Recordings** to follow transfer/processing and open the transcript. **Cleaned** opens by default, and **Raw** remains available if cleanup fails.
4. Tap a timestamp to hear its source audio. **Edit** corrects one paragraph; **More** contains speakers, history, regeneration, and storage/deletion actions.
5. Correcting Raw marks Cleaned **Needs update**. Generate a new cleaned revision when desired; earlier edits remain in History.
6. **Share** exports the selected raw or cleaned revision with optional timestamps and meeting speaker names.

If phone and Mac edits conflict, both revisions remain available. Choose **Keep local edits** to submit the phone's edits against the newer Mac base, or **Use Mac version** to select the Mac revision; local historical text remains preserved.

## Development

[Design](docs/plans/2026-11-04-autominutes-design.md) · [API](docs/api.md) · [Implementation plan](docs/plans/2026-11-04-autominutes-implementation.md) · [Domain glossary](CONTEXT.md)

Server tests inject explicit fake AI providers, with separate real FFmpeg/TLS plumbing checks. They never represent successful speech recognition or cleanup inference. Installation does not silently download model weights or send meeting content to cloud services. Browser automation was not used.
