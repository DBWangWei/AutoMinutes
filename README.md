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

For Codex and other MCP clients, see [teacher audio MCP](docs/mcp.md).

For raw audio access from any Agent, see [HTTP audio access](docs/audio-access.md).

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

1. In **录音**, record or import audio. Ordinary recordings stay on the phone;
   stop, review the title/audio and choose **保存在手机**.
2. In **组**, scan a teacher's QR code or open/paste an invitation link. You may
   belong to multiple groups; the list shows each membership and its group path.
3. Select local recordings or open a recording and choose **选择组并上传**.
   Choose a target for this upload; there is no global active destination.
4. For live delivery, choose **开始录音 → 选择组，边录边传**, then select a group.
   Finalized original chunks upload approximately every 10 seconds. Recording
   continues locally offline and resumes delivery when connectivity returns.
5. In **上传**, inspect your upload history, retry a failed transfer, or withdraw
   a server copy. Withdrawal preserves local audio; local deletion is separate.
6. Teachers use the group tree, recording table and playback detail pane to
   browse audio. Normal recordings have no submission/completeness badge. An
   ongoing live capture shows **进行中**; interruption details appear in the player.

Speaker separation, transcription and downstream analysis are server/Agent
responsibilities and are not part of the mobile intake flow.

## Development

To test real speech processing before using a phone, see the
[audio-file validation command](server/README.md#test-a-recording-without-an-android-phone).
It accepts local recordings and retains timestamped transcripts and stage reports.

[Design](docs/plans/2026-11-04-autominutes-design.md) · [API](docs/api.md) · [Implementation plan](docs/plans/2026-11-04-autominutes-implementation.md) · [Domain glossary](CONTEXT.md)

Server tests inject explicit fake AI providers, with separate real FFmpeg/TLS plumbing checks. They never represent successful speech recognition or cleanup inference. Installation does not silently download model weights or send meeting content to cloud services. The intake redesign has also been exercised through browser automation and an Android emulator.

### Group intake and teacher dashboard

The receiver web page now manages nested groups: create a root group, create
subgroups (for example course → class session → discussion group), rename groups,
generate reusable invitation links / QR codes, inspect member activity, play audio,
and delete recordings or an entire group subtree. Select a child in the tree or include child-group recordings from its parent. Automatic analysis is not part of this UI.

On Android, **组** keeps multiple encrypted membership credentials. The recording
screen and local recording list/detail have a destination selector. Live capture
freezes its destination at start; manual uploads freeze it when submitted. Joining
again on the same installation reuses an existing membership when available.
The group page queries membership status. The separate **上传** page shows the
student's own upload history, including recordings whose local copy was deleted.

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
with original audio, the `invitation-key` file and TLS material. Public deployment requires HTTPS.
