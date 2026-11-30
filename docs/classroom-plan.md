# Audio capture and delivery implementation

The Android application is an audio intake client. ASR, diarization and teaching
feedback belong to downstream services. Ordinary recordings remain local until
explicitly selected. Live delivery is a separate explicit opt-in for any scenario, including lab meetings.
A receiving space is a persistent destination; discussions and groups are optional.

## Acceptance checklist

- [x] Save ordinary recordings locally; explicit single/batch upload selection.
- [x] Delivery acknowledgement independent of inference; authenticated original
  part retrieval. Contract tests verify idempotency, missing audio and auth.
- [ ] Receiving-space invitation, optional discussion/group link and QR; remembered human-readable target.
- [x] Scoped member credentials, receiver ownership and separate scoped Agent access.
- [x] Explicit live capture: bounded finalized chunks, resumable
  upload, heartbeats, reconnect catch-up, final completeness acknowledgement.
- [ ] Receiver view: discussion history and optional group capture/upload progress and freshness, audio
  access, evidence-linked downstream Agent feedback (no fabricated insights).
- [x] Remove phone speaker/memo/meeting choice and transcript editing workflows.
- [ ] Redesign native UI using inspected design references; simplify capture,
  library, upload status and classroom joining.
- [x] Import existing audio without mislabeling original format; original export.
  System-picker MP3 import/export hash round trip verified in emulator.
- [ ] Playback controls, rename and clearly scoped deletion.
- [x] Trusted public HTTPS invitation path plus local pinned-TLS fallback;
  document deploy configuration and actual deployment limitations.
- [ ] Emulator walkthrough and screenshots; server isolation/recovery tests.
- [ ] Commit and push verified implementation to limafang/AutoMinutes.

## Compatibility and validation

The new phone client uses POST /complete instead of /process. Upgrade the server
first. Existing processing APIs remain for downstream consumers. The current
pairing credential grants global access and is NOT a classroom student role.
Do not reuse it for group isolation. Test classroom changes against an isolated
data directory; preserve the running phone receiver and its real recordings.
