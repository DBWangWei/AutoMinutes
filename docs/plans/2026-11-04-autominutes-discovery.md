# AutoMinutes product discovery

Status: the user approved the functional direction, recorder-first reading/editing interactions, delegated remaining UI choices, and requested implementation. Development is underway; hardware/model/device validation remains separate.

## Requested sequence

1. Establish major functionality through brainstorming and document-based grilling.
2. Determine and approve the UI.
3. Plan development, then implement.

## Discovery checklist

- [x] Explore the repository, existing documentation, and recent history.
- [x] Resolve the V1 scope and operating conditions; keep hardware and quality checks as validation gates.
- [x] Compare two or three viable approaches and recommend one.
- [x] Present and validate the major functional design in sections.
  - [x] Capture, processing, and core functionality, including voice memo mode.
  - [x] Retention, preservation of edits, cleanup regeneration, and sharing formats.
- [x] Present and validate the main UI design; remaining routine choices delegated by the user.
- [x] Save the approved design and prepare a development plan.

## User requirements

- Android application that records speech during a meeting.
- Voice memo mode records one person and produces transcripts without speaker identification.
- Attribute utterances to speakers and transcribe the meeting.
- Use an LLM to remove obvious fillers and redundancy and resolve clear verbal corrections, such as "let's meet tomorrow, wait, this Friday" to "let's meet this Friday."
- Store both the raw transcript and the reorganized transcript.
- Users can reopen, edit, and share either transcript.

## Confirmed decisions

### Capture modes

- Use recorder-first navigation, with no mandatory mode selection before recording.
- Each recording starts with "Multiple speakers" unchecked. Users can change it during recording or after stopping and before saving.
- At Save, unchecked means Voice memo and checked means Meeting. The final choice applies to the whole recording; checking it partway through is not a timestamped speaker-change marker.
- Stop and Save are distinct: Stop leads to a review stage where the designation can still be changed. Audio is already persisted locally as a draft throughout capture.
- Meeting mode: typically 1 or 2 speakers, up to 4; automatic speaker attribution followed by user naming and correction.
- Voice memo mode: one person speaking; skip speaker diarization and attribution entirely rather than running them with a speaker count of one.
- Voice memos do not need anonymous speaker labels or speaker correction controls. The implemented UI follows this single-speaker presentation.
- Both modes support mixed Mandarin-English speech, post-recording processing, raw and cleaned transcripts, playback, editing, revision preservation, and sharing.
- Both use phone-local recording and the Mac processing service, including queuing when the Mac is unavailable. The 2-hour capture target applies to both modes unless revisited.

### Capture and processing

- Version 1 records locally and processes after the meeting.
- The recording environment is an in-person meeting captured through the phone's microphone.
- Support recordings up to 2 hours long.
- The phone handles recording and meeting access, playback, editing, and sharing.
- Offload all AI processing, including speech recognition, speaker attribution, and LLM cleanup, to a service on the user's MacBook Pro. Do not run AI inference on the Android device; conserving phone battery is an explicit priority.
- Save finalizes the capture designation and automatically queues the recording for Mac processing. Transfer runs when the paired Mac is reachable on the same local network; recordings remain on the phone while waiting.
- Version 1 connects the phone to the Mac over the same local network. Remote access is deferred until pairing, authentication, encryption, and firewall/NAT behavior are designed.
- Structure the processing service and meeting data format for reuse by a future Mac application. A Mac interface and capture integration will still require their own implementation.
- This is an architectural decision, not evidence that a processing pipeline has been validated. Mac hardware, model choices, quality, processing time, and storage requirements remain unresolved.

### Mac processing providers

- The preferred architecture supports either a local Whisper engine on the Mac or an online speech-recognition provider invoked by the Mac, such as Doubao ASR.
- The phone still performs no AI inference, regardless of which provider the Mac uses.
- Provider choice for transcription, speaker attribution, and LLM cleanup are distinct decisions. A local transcription engine alone does not establish a fully local processing pipeline.
- Mac-local Whisper is the default transcription engine for version 1. Online ASR remains an explicit alternative, not the default.
- A local Mac LLM is the default cleanup route. Support an optional online cleanup API, selected explicitly, with no automatic switch from local cleanup to cloud processing.
- The particular local LLM, its hardware requirements, and its mixed-language cleanup quality remain to be evaluated. This decision chooses the processing location, not a validated model.
- If local cleanup cannot run, retain the raw transcript and show cleanup as unavailable or pending. Do not silently send transcript text online.
- The Mac owns provider configuration. The implementation supports explicitly configured online text cleanup; local Whisper remains the ASR route.
- Existing Pigeon 1.0.3 code is a source of reusable setup and worker patterns, not a ready-made meeting pipeline. See the linked research note for verified details and gaps.

### Recording when the Mac is unavailable

- Recording must work while the Mac is closed, sleeping, stopped, or unreachable.
- Store the original audio on the phone; retain it while waiting to process.
- Use a compact recording format that balances storage, encoding cost, transcription quality, and speaker-attribution quality.
- The research recommendation is direct AAC-LC recording in M4A, mono, 24 kHz, targeting 48 kbps (about 43.2 MB for 2 hours before container overhead). This profile is proposed and requires device and recognition-quality validation.
- Queue and transfer behavior, retention after successful transfer, and restart recovery are detailed as design recommendations in the research note rather than established implementation behavior.

### Speakers

- Typical meetings have 1 or 2 speakers; version 1 must support up to 4.
- Assign anonymous labels automatically, such as "Speaker 1" and "Speaker 2."
- Let the user rename speakers and correct attribution.
- Names are user-provided labels; automatic identification of known people across meetings is not a confirmed requirement.
- These speaker features apply to meeting mode; voice memos skip this stage.

### Editing and reprocessing

- Transcript reading opens Cleaned by default, with Raw one tap away. Open the available raw transcript when cleanup is pending or has failed.
- Timestamps seek to the relevant source audio segment when local audio is available. Meeting views show speaker labels; voice memo views omit them.
- The approved reading layout keeps audio playback, Edit, and Share accessible.
- The user approved per-utterance/paragraph editing with preserved audio links, a speaker selector for meetings, and Save edits/Cancel. Manage speakers and History are secondary controls.
- If a user edits either transcript, later reprocessing creates a new revision and preserves the edited revision. Reprocessing never silently overwrites user edits.
- Correcting raw transcript text marks the cleaned version as "Needs update."
- Cleanup regeneration runs only when requested and creates a new revision, preserving existing cleaned edits.

### Audio retention

- Retain original audio on both the phone and Mac until the user explicitly deletes it.
- Offer "Remove phone copy" only after the Mac has verified a complete stored copy.
- Removing the phone audio copy keeps transcripts on the phone and leaves the Mac audio copy available for later retrieval or reprocessing when the Mac is reachable.
- Remove phone copy retains transcripts and Mac audio. Delete everywhere queues a durable deletion that propagates when the Mac is reachable; a Mac tombstone rejects stale uploads.

### Sharing and export

- Provide plain text, Markdown, PDF, and HTML5 exports.
- Let the user choose the raw or cleaned transcript revision and whether to include timestamps and, for meetings, speaker names.
- Voice memos omit speaker labels.
- HTML5 export is a standalone, mobile-readable document that opens offline in a browser. Include the styles needed to display the transcript without external web dependencies and preserve mixed Mandarin-English text.
- Treat export as a snapshot of the selected revision; later edits to the recording's transcripts do not silently change an exported file.

### Approved first functional section

- Start, pause/resume, and stop recording; show storage and Mac connection status. Following the recorder-first choice, Stop opens pre-save review rather than saving immediately.
- Save audio on the phone before attempting transfer; queue it when the Mac is unavailable.
- Expose processing progress and job retry/cancel controls, with recovery from the last completed stage.
- Mac processing decodes/resamples audio as needed, transcribes with multilingual Whisper, attributes speakers for meetings only, and creates a separate cleaned transcript.
- Preserve timestamps, source relationships, provider/settings provenance, and provider confidence information where available. Do not fabricate confidence scores for engines that do not supply them.
- Meeting mode permits speaker renaming, reassignment, merging, and splitting.
- Users can open, edit, and share raw or cleaned transcripts; reprocessing preserves existing edits as revisions.
- Errors include recording interruption, insufficient storage, unavailable Mac, transfer failure, model/provider failure, and partial processing. Cleanup failure leaves the raw transcript available.
- Voice memo mode uses this workflow while bypassing speaker attribution.

## Pending question

No UI question is pending. The user requested implementation using recommended remaining settings. Target phone and Mac hardware were requested optionally to guide device/model checks; implementation does not wait for that answer.

## Confirmed languages

- Support mixed Mandarin-English speech, including switching languages within a sentence.
- Language switching must not, by itself, create a new speaker label.
- Transcription and cleanup must be evaluated on representative mixed-language recordings; monolingual results alone will not establish support.

## Confirmed cleanup scope

- Clean each speaker's turn while preserving the discussion and its sequence.
- Remove fillers, redundancy, and clear self-corrections within a turn.
- Preserve proposals, disagreement, and later agreement across speakers, even when the final outcome differs from an earlier proposal.
- Rewriting the entire conversation around final outcomes is outside the selected cleanup mode.
- A separate final-outcome summary has not been requested for version 1.

## Remaining validation

The architecture, UI, provider configuration ownership, revision rules, pairing, synchronization, deletion, and exports are now implemented. See the [consolidated design](2026-11-04-autominutes-design.md), [API](../api.md), and [validation evidence](../validation.md).

The remaining acceptance work needs target hardware and representative recordings: screen-off microphone capture, interruptions and recovery, two-hour capture and rollover gaps, encoding/battery cost, mixed Mandarin-English recognition, speaker attribution, cleanup faithfulness, Mac model memory/performance, and actual PDF/share-sheet behavior. No further UI approval is pending.

## UI design handoff

The user delegated remaining routine UI choices and authorized implementation. Recorder, Recordings, and Settings use native Compose; More holds speaker/history/storage actions. The [UI design](2026-11-04-autominutes-ui-design.md) records the final behavior.

## Workspace evidence

- At discovery start, the repository contained only `.gitignore` and Git metadata.
- No application code, existing domain documents, or repository-specific agent instructions were found.

## Recorded architecture decision

See [0001: Mac-hosted AI processing](../adr/0001-mac-hosted-ai-processing.md) for the battery and cross-platform reuse rationale.

See [speech processing and recording research](../research/2026-11-04-speech-pipeline.md) for directly checked provider documentation, the audio-format comparison, proposed offline behavior, and the Pigeon reuse assessment.
