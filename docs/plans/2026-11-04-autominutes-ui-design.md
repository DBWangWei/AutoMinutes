# AutoMinutes Android UI design

Status: recorder-first navigation, the optional Multiple speakers designation, automatic queuing after Save, transcript reading, paragraph editing, and secondary speaker/history controls are confirmed. The user delegated remaining UI choices and authorized implementation. See the [consolidated design](2026-11-04-autominutes-design.md) and [implementation plan](2026-11-04-autominutes-implementation.md).

## Navigation alternatives

| Approach | Main screen | Benefits | Trade-off |
| --- | --- | --- | --- |
| Recorder first (chosen) | Ready-to-record home screen, with a secondary Recordings destination | Start capture immediately, and designate multiple speakers if another person joins | Existing transcripts and queued jobs are reached through Recordings |
| Shared library | Meetings and voice memos together, with a Record action | Existing recordings, processing status, and transcripts are prominent | Recording begins from the library |
| Separate workspaces | Meetings and Voice memos have separate top-level destinations | Each mode has an obvious dedicated space | More navigation for features that largely behave the same |

## Confirmed navigation and capture designation

The recorder is the initial screen, with an explicit Record button; opening the app does not itself activate the microphone. A secondary Recordings destination contains saved meetings and voice memos together. Settings provide pairing and processing preferences; a readable Mac connection indicator opens connection details.

Each new recording starts with Multiple speakers unchecked. The user can check or uncheck it during recording, while paused, or after stopping and before saving. This supports a recording that begins with one person and later includes another. Changing the designation preserves the current capture and does not restart recording.

At Save, the final designation classifies the entire recording:

| Multiple speakers | Saved type | Mac processing |
| --- | --- | --- |
| Unchecked | Voice memo | Transcription and cleanup; skip speaker diarization and attribution |
| Checked | Meeting | Transcription, speaker diarization/attribution, and cleanup |

Checking the box is not a marker for when a second speaker entered: speaker attribution operates over the full recording, including the part captured before the box was checked. The designation is manual; an unchecked recording follows the single-speaker path even if the user forgot to check it. Later reclassification of an already saved entry has not been specified.

The user's before-save requirement makes Stop and Save separate actions. Stop opens a review screen; Save finalizes the designation. Captured audio is written to local storage throughout recording as a recoverable draft, so this distinction does not delay audio persistence until Save.

## Recorder and review layouts

Before recording:

```text
AutoMinutes                           Settings
Mac: connected / unavailable

                 00:00
              [ Record ]

                 Recordings
```

During recording, including while paused:

```text
Recording                             00:12:34
              [ input level ]

[ ] Multiple speakers

        [ Pause / Resume ]   [ Stop ]
```

After stopping:

```text
Review recording

Title: [ Recording title                 ]
Duration: 12:34
[ Play ] ---------------------- 00:00

[ ] Multiple speakers
Saved as: Voice memo / Meeting

        [ Discard ]          [ Save ]
```

The checkbox state carries over from recording to review. An automatically supplied title keeps Save available without typing. Discard asks for confirmation and removes the unsaved phone draft. On restart, recover playable finalized audio without restarting the microphone; report that the unfinished segment may be missing.

Save automatically queues the finalized entry for Mac processing and transfers it when the paired Mac is reachable on the same local network. The recording remains on the phone while waiting. The user confirmed this behavior.

## Screen responsibilities

### Library

- Reopen saved recordings, completed transcripts, and entries awaiting processing.
- Use a shared Recordings list for voice memos and meetings; returning to the recorder does not require selecting a capture mode.
- Show title, saved type, date, duration, and processing status.
- Show whether the Mac is reachable without obstructing local recording.
- Keep queued entries visible after restarting the app.

### Recording

- Show elapsed time and a lightweight input-level indicator.
- Provide a Multiple speakers checkbox during recording, while paused, and on review before Save. Start each recording unchecked.
- Provide Pause/Resume and Stop controls. Stop leads to review with playback, title, the checkbox, Save, and Discard.
- Keep capture controls available from an Android recording notification when the app is backgrounded; detailed lifecycle behavior needs device validation.
- Save finalizes Voice memo or Meeting using the current checkbox state, then shows the entry with readable transfer/processing status.
- Saving automatically queues Mac processing; the app transfers when the paired Mac is reachable on the same local network.
- Persist audio and draft designation changes so an interrupted app session can recover the captured draft; recovery does not automatically restart the microphone.

### Recording and transcript detail

- Display the title, mode, processing status, and audio playback controls when local audio is available.
- Offer Raw and Cleaned views once those results exist. Opening a readable raw result must not depend on successful cleanup.
- Confirmed default: open Cleaned when available, with Raw one tap away. If cleanup is pending or has failed, open the available raw transcript and show the cleanup status.
- Confirmed playback interaction: tapping a timestamp seeks to that audio segment when the recording is available locally.
- Meeting transcripts show speaker names and timestamps; voice memo transcripts use timestamps without speaker labels or speaker management.
- Offer text editing, sharing, revision history, and explicit regeneration.
- After raw-text edits, show "Needs update" on the cleaned transcript while keeping its content readable.
- If phone audio has been removed, show that audio remains on the Mac and make retrieval depend on Mac availability. Transcript reading and editing remain available locally.

Confirmed reading layout:

```text
Project discussion                    More

[ Cleaned ]  [ Raw ]

00:18 - Speaker 1
我们这周 Friday 再讨论。

00:24 - Speaker 2
好的，我会准备 demo。

[ Play audio ]       [ Edit ] [ Share ]
```

### Confirmed editing interaction

- Tap Edit to enter edit mode, then select an utterance or paragraph to correct its text. Use the same interaction for raw and cleaned text; voice memos omit the speaker field.
- Keep the selected paragraph's timestamp as a link to its source audio interval. Edited or paraphrased wording is not a claim of word-for-word alignment with the recording.
- Save edits creates a new transcript revision; Cancel leaves the existing revision unchanged. Preserve the original generated text in history.
- The reading view remains text-focused; show editing and speaker-correction controls after entering edit mode.
- Corrected raw text marks Cleaned as "Needs update" and offers explicit regeneration. Editing cleaned text alone does not change Raw.

Confirmed meeting edit form:

```text
Edit utterance

00:18
Speaker: [ Speaker 1 v ]
Text:    [ 我们这周 Friday 再讨论。       ]

[ Cancel ]                    [ Save edits ]
```

### Speaker correction and revision history

- Speaker correction is available only for meetings: rename, reassign speech, and merge or split speaker labels.
- History distinguishes the raw and cleaned revision selected for reading or sharing.
- New processing or cleanup results preserve previous edited revisions.
- Speaker controls: use the utterance's Speaker field to correct attribution; put Rename, Merge, and Split under Manage speakers. Rename changes that speaker's display name across both transcript views of the recording.
- History controls: a History entry under More lists revisions and allows opening an earlier version. Restoring an earlier version creates a new revision rather than erasing later edits.
- Attribution changes that alter turn grouping mark the derived cleaned version as needing an update; a display-name change alone does not require LLM regeneration. Editing an older snapshot requires Restore as new first. Conflicts preserve local history and offer Keep local edits or Use Mac version; retaining text restores its shared source before replaying the edit.

### Share/export

- Select raw or cleaned text and the intended revision.
- Offer TXT, Markdown, PDF, and standalone HTML5.
- Let the user choose timestamp visibility and, for meetings, speaker-name visibility.
- Use the Android share sheet after preparing the chosen export.
- HTML5 opens offline and preserves mixed Mandarin-English text.

### Connection and storage settings

- Pair with the user's Mac and explain when it is unavailable or not yet paired.
- Use the same local network in version 1.
- Show Whisper transcription and local LLM cleanup as the default processing routes; online choices must be explicit.
- Offer "Remove phone copy" only after verification of a stored Mac copy, and distinguish it from deletion of the whole entry.
- Settings accepts the Mac's one-time pairing URI or an external-camera deep link, pins its TLS certificate, and stores the device token through Android Keystore. Provider configuration belongs to the Mac. WorkManager persists upload/edit/deletion requests and retries when the Mac is unavailable.

## Implementation status

The user approved the core interactions and delegated remaining UI choices. These flows are implemented in the Android app; device validation remains open. See [validation](../validation.md) for the actual software checks and the remaining microphone, model, and share-sheet acceptance work.
