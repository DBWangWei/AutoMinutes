# Audio capture and delivery implementation

The Android application is an audio intake client. ASR, diarization and teaching
feedback belong to downstream services. Ordinary recordings remain local until
explicitly selected. Live delivery is a separate explicit opt-in for any scenario, including lab meetings.
A receiving space is a persistent destination; discussions and groups are optional.

## Acceptance checklist

- [x] Save ordinary recordings locally; explicit single/batch upload selection.
- [x] Delivery acknowledgement independent of inference; authenticated original
  part retrieval. Contract tests verify idempotency, missing audio and auth.
- [x] Receiving-space invitation, optional discussion/group link and QR; remembered human-readable target.
- [x] Scoped member credentials, receiver ownership and separate scoped Agent access.
- [x] Explicit live capture: bounded finalized chunks, resumable
  upload, heartbeats, reconnect catch-up, final completeness acknowledgement.
- [x] Receiver view: discussion history and optional group capture/upload progress and freshness, audio
  access, evidence-linked downstream Agent feedback (no fabricated insights).
- [x] Remove phone speaker/memo/meeting choice and transcript editing workflows.
- [x] Redesign native UI using consulted design references; simplify capture,
  library, upload status and classroom joining.
- [x] Import existing audio without mislabeling original format; original export.
  System-picker MP3 import/export hash round trip verified in emulator.
- [x] Playback controls, rename and clearly scoped deletion.
- [x] Trusted public HTTPS invitation path plus local pinned-TLS fallback;
  document deploy configuration and actual deployment limitations.
- [x] Emulator walkthrough and screenshots; server isolation/recovery tests.
- [x] Commit and push verified implementation to limafang/AutoMinutes.

## Compatibility and validation

The new phone client uses POST /complete instead of /process. Upgrade the server
first. Existing processing APIs remain for downstream consumers. The current
pairing credential grants global access and is NOT a classroom student role.
Do not reuse it for group isolation. Test classroom changes against an isolated
data directory; preserve the running phone receiver and its real recordings.

## Implementation acceptance evidence

- Android build, unit tests and lint pass; server suite has 53 passing tests.
- Emulator: invitation joining, live receipt before Stop, receiver outage and
  automatic catch-up across screen lock, MP3 import/export byte identity.
- A 20-second explicitly seeded playback fixture verified pause persistence and
  seeking to the middle followed by pause. Local rename persisted. Deleting an
  uploaded test recording removed the phone directory while server metadata and
  all original audio hashes remained unchanged.
- Browser: stable login, ungrouped space, named discussion, invitation QR,
  explicitly labelled feedback fixture, and evidence-linked audio playback.
- SSH push to the requested fork is available and remote commits are verified.

The implemented system is configurable infrastructure. Real analysis quality
requires a configured ASR/analysis consumer; no Doubao account or model credentials
were supplied and no automatic model-generated confusion report is claimed here.
Public-host deployment files are included; provisioning a host/domain and an
actual public deployment have not been performed. Docker runtime validation is
limited by the currently stopped Docker daemon. These operational limitations
are documented rather than represented as completed deployment/model tests.
