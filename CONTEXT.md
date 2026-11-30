# AutoMinutes

AutoMinutes captures meetings and voice memos and produces raw and cleaned transcripts that users can review, edit, and share.

## Language

**Meeting**:
A recorded conversation together with its speakers and transcripts.

**Voice memo**:
A recording of one person speaking, together with its raw and cleaned transcripts. Speaker attribution is unnecessary because the recording has a single speaker.

**Recording**:
The captured audio of a meeting or voice memo, retained as the source for transcription and review.

**Recording draft**:
Captured audio awaiting the user's final choice of voice memo or meeting before saving the entry. Its type can change without starting a new recording.

**Awaiting processing**:
A meeting or voice memo whose recording is saved but whose transcript has not yet been produced. An unavailable processing service does not prevent recording.

**Speaker**:
A voice distinguished within a meeting, initially represented by an anonymous label that the user can rename. A label does not establish a person's real-world identity.
_Avoid_: Verified identity, recognized person

**Speaker attribution**:
The assignment of a stretch of speech to a speaker within the meeting.

**Speaker correction**:
A user's correction to speaker attribution, including reassigning speech or merging or splitting speaker labels.

**Raw transcript**:
The speech-to-text account of a meeting or voice memo, before editorial cleanup.

**Cleaned transcript**:
A separate account derived from the raw transcript that removes fillers, redundancy, and clear self-corrections while preserving the sequence and intended meaning. In meetings, cleanup operates within each speaker's turn and preserves speaker attribution.
_Avoid_: Raw transcript, meeting summary

**Turn**:
A contribution by one speaker in the sequence of a meeting's discussion.

**Transcript revision**:
A retained version of a raw or cleaned transcript. Editing or reprocessing can produce a newer revision without losing an earlier one.

**Needs update**:
The status of a cleaned transcript whose source raw text has since been corrected. It remains readable while the user decides whether to generate a new cleaned revision.
