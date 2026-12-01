# AutoMinutes

An Android audio intake app and a receiver service for lab meetings, everyday
conversations and classroom discussion. Record locally or import existing audio,
then choose what to upload. Explicit live mode delivers finalized segments while
recording. Transcription, speaker separation and interpretation belong downstream.

## Current development version

- Chinese capture/library/groups UI; background capture, pause/resume and
  recovery of playable segments. Ordinary recordings stay local until selected.
- Nested teacher-owned groups, reusable/rotatable invitation links and
  QR codes. Public HTTPS uses platform trust; local receivers use certificate pins.
- Opt-in live upload, immutable part manifests, size/SHA-256 verification and
  receipt independent of AI processing. Selected space credentials are frozen per
  recording so retries do not follow later destination changes.
- Local playback with pause/seek, local-only rename, original-part export and
  local-first audio import (64 MiB per imported file, up to two hours, supported
  device codecs). Non-M4A imports currently require a receiving space for upload.
- Teacher accounts with username/password registration and login. Each teacher
  manages their own nested groups, invitations, member activity and original audio.
  Student upload history and withdrawal preserve phone originals.
- Space-scoped Agent credentials and JSON context including original-audio URLs,
  part offsets, hashes and feedback citations. Agent feedback is producer-supplied;
  the service does not invent summaries or student confusion.

A [reference Agent consumer](docs/agent-consumer.md) supports local transcription
and an explicitly configured analysis endpoint. No real analysis provider is
configured in this workspace.

**Still in development:** full playback/device validation and
verification on a real public host. Existing local Whisper/Ollama processing
APIs remain available before account migration; once a teacher account exists,
legacy direct pairing/shared-entry APIs are disabled. Group audio is never processed automatically. Doubao ASR credentials are not required for audio delivery.
See [implementation checklist](docs/classroom-plan.md), [API](docs/api.md),
[design](docs/design.md), [deployment](docs/deployment.md) and [validation](docs/validation.md).

## Start a receiver without AI models

```sh
cd server
python3 -m venv .venv
.venv/bin/pip install -e .
.venv/bin/python -m autominutes --receive-only --advertise-host YOUR_LAN_IP
```

Open the **Teacher dashboard** URL printed by the CLI, register a teacher account,
and sign in. Create groups/subgroups and share their invitation links or QR codes
with students. Each teacher only sees their own groups and audio. No receiver key
is required for normal registration or login.

Upgrading an existing installation: after registering, open **账号设置 → 导入旧版组**
and provide the old dashboard link or the existing `receiver-token` file contents.
Only groups owned by that credential are moved to the signed-in account. Student
memberships, invitations and audio remain intact; another teacher cannot claim
those groups again. Legacy directly paired audio files remain on disk; this group
migration does not convert the old shared-entry library into group recordings.

For local testing, phone and receiver must be mutually reachable; some campus
Wi-Fi networks isolate clients. Public deployments need a reachable HTTPS origin
and `AUTOMINUTES_PUBLIC_URL`. The repo does not provision a public host/domain.
Keep the receiver awake while collecting audio. Recording itself works offline.
For optional legacy speech processing, see [server setup](server/README.md).

## Build/install Android

Requires JDK 17 and Android SDK platform 35. Open `android/` in Android Studio, or configure the SDK through `ANDROID_HOME`/`android/local.properties`, then:

```sh
./scripts/build_android.sh
# Or, from android/:
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

APK: `android/app/build/outputs/apk/debug/app-debug.apk`. This is a debug build for development and device testing.

For a self-contained toolchain, set `AUTOMINUTES_TOOLCHAIN` to a directory
containing `sdk/` and `java/amazon-corretto-17.jdk/Contents/Home/`. The build
script uses these only when `ANDROID_HOME` and `JAVA_HOME` are not already set.
The default temporary-toolchain location remains `/tmp/autominutes-toolchain`.

```sh
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

Minimum Android version is 8.0 (API 26). Runtime microphone and, on recent Android versions, notification permission are requested when starting capture. Allow microphone access to record.

## Use

1. Tap **Record**. Select **Multiple speakers** if another person joins; you can also change it after stopping.
2. **Stop**, review audio/title, then **Save on phone**. Every new recording stays local.
3. In **Recordings**, select the recordings you want and tap **Upload selected**. You can also open one recording and tap **Upload to Mac**. Selected uploads wait locally if the Mac is unreachable.
4. Open **Recordings** to follow transfer/processing and open the transcript. **Cleaned** opens by default, and **Raw** remains available if cleanup fails.
5. Tap a timestamp to hear its source audio. **Edit** corrects one paragraph; **More** contains speakers, history, regeneration, and storage/deletion actions.
6. Correcting Raw marks Cleaned **Needs update**. Generate a new cleaned revision when desired; earlier edits remain in History.
7. **Share** exports the selected raw or cleaned revision with optional timestamps and meeting speaker names.

If phone and Mac edits conflict, both revisions remain available. Choose **Keep local edits** to submit the phone's edits against the newer Mac base, or **Use Mac version** to select the Mac revision; local historical text remains preserved.

## Development

To test real speech processing before using a phone, see the
[audio-file validation command](server/README.md#test-a-recording-without-an-android-phone).
It accepts local recordings and retains timestamped transcripts and stage reports.

[Design](docs/plans/2026-11-04-autominutes-design.md) · [API](docs/api.md) · [Implementation plan](docs/plans/2026-11-04-autominutes-implementation.md) · [Domain glossary](CONTEXT.md)

Server tests inject explicit fake AI providers, with separate real FFmpeg/TLS plumbing checks. They never represent successful speech recognition or cleanup inference. Installation does not silently download model weights or send meeting content to cloud services. Browser automation was not used.

### Group intake and teacher dashboard

The receiver web page now manages nested groups: create a root group, create
subgroups (for example course → class session → discussion group), rename groups,
generate reusable invitation links / QR codes, inspect member activity, play audio,
and delete recordings or an entire group subtree. Child-group contents are shown
by selecting that child in the tree. Automatic analysis is not part of this UI.

On Android, **组** keeps multiple encrypted membership credentials. The recording
screen and local recording list/detail have a destination selector. Live capture
freezes its destination at start; manual uploads freeze it when submitted. Joining
again on the same installation reuses an existing membership when available.
The group page queries server membership status and the student's own upload
history, including recordings whose local copy was deleted.

**撤销 / 删除上传** deletes the server copy and retains the phone's original audio.
Offline deletion uses a persistent retry queue. Finish an active recording before
withdrawing it. After deletion succeeds, the local recording may be uploaded to
another group using a new upload ID. **删除手机上的录音** only removes the phone copy.
The server retains a small deletion record so delayed retries cannot restore audio.
Deleting a group also deletes its descendants and server recordings; it does not
remove audio stored on phones or copies already downloaded by other consumers.

Memberships are device credentials, not cross-device student accounts. Reinstalling
or clearing application data loses access to that installation's upload history;
the teacher can still manage those recordings. Update both server and APK together.
Existing recordings and legacy space APIs are retained; database additions are
applied automatically when the server starts.

### Teacher account operations

Passwords use salted scrypt hashes; browser sessions use HttpOnly cookies, expire
after seven days and require CSRF validation for writes. HTTPS deployments use
Secure cookies. Logout revokes a session; changing the password revokes all prior
sessions. No teacher password or session token is stored in browser localStorage.
Registration and authentication attempts are rate-limited. Set
`AUTOMINUTES_ALLOW_REGISTRATION=false` to close self-registration after onboarding.

For a forgotten password, the server operator can run this locally (passwords are
entered through hidden prompts, never command-line arguments):

```sh
python -m autominutes.accounts TEACHER_USERNAME --data-dir /path/to/receiver-data
```

This resets the password and revokes that teacher's sessions without changing
ownership or recordings. Email verification/reset, billing, storage quotas and
cross-device student accounts are not implemented. Back up the database together
with original audio and TLS material. Public deployment requires HTTPS.
