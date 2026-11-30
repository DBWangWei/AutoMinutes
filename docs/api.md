# AutoMinutes API v1

All routes except `GET /health` and `POST /v1/pair` require `Authorization: Bearer <deviceToken>`. Runtime transport is HTTPS; Android validates the leaf certificate SHA-256 fingerprint obtained from the time-limited pairing URI.

Pairing URI: `autominutes://pair?host=<LAN IP>&port=8765&fingerprint=<lowercase SHA256 hex>&code=<time-limited secret>`. `POST /v1/pair` body `{code, deviceName}` returns `{deviceToken}`. GET `/v1/capabilities` returns readiness/default provider information without secrets.

## Data shapes

Entry input: `{id,title,kind,createdAt,durationMs,parts}` where kind is `memo` or `meeting`; parts is `[{index,sizeBytes,sha256}]` in continuous source order. Indices start at zero. Created timestamps are ISO 8601 strings.

Entry output additionally contains `status`, `audioVerified`, `receivedParts` (integer indices), `speakers` (`[{id,name}]`), `revisions`, `currentRawId`, `currentCleanedId`, `needsUpdate`, and optional `error` (`{stage,message}`). Status is `waiting_upload`, `queued`, `transcribing`, `diarizing`, `cleaning`, `ready`, `failed`, or `cancelled`.

Revision: `{id,kind,createdAt,sourceRawId,parentId,origin,utterances}`. Revision kind is `raw` or `cleaned`; origin is `model`, `edit`, or `restore`. Nullable fields may be omitted. Utterance: `{id,startMs,endMs,speakerId,text}`. Speaker IDs can be null; voice memos do not have speaker labels. Transcript snapshots preserve all original revisions.

## Entries, uploads, jobs

- `POST /v1/entries`: idempotently register the entry and manifest; return Entry. A conflicting manifest for the same ID is rejected.
- `GET /v1/entries`: return `{entries:[Entry]}`.
- `GET /v1/entries/{id}`: return Entry, including verified `receivedParts` for resumption.
- `PUT /v1/entries/{id}/parts/{index}`: upload the raw binary part; its manifest size and SHA-256 must match. Return `{index,sizeBytes,sha256}` after durable verification.
- `POST /v1/entries/{id}/process`: verify complete audio and idempotently schedule processing; return Entry. A duplicate queued/running request must not create a second job. A ready entry requires explicit reprocess to rerun.
- `POST /v1/entries/{id}/retry`: optional body `{requestId}`; resume incomplete stages and return Entry.
- `POST /v1/entries/{id}/reprocess`: optional body `{requestId}`; explicitly create new processing results, preserving old revisions; return Entry.
- `POST /v1/entries/{id}/cancel`: optional body `{requestId}`; request cancellation and retain existing audio/results; return Entry.
- `POST /v1/entries/{id}/cleanup`: body `{rawRevisionId,requestId?}`; explicitly schedule cleanup for that raw revision and preserve previous cleaned revisions; return Entry.
- `GET /v1/entries/{id}/audio`: download the joined original recording (normally M4A) once assembled. No original source deletion occurs during processing.
- `DELETE /v1/entries/{id}`: delete the entry/audio/results on the Mac. Keep a deletion marker so a stale upload cannot recreate that ID. The phone keeps a pending deletion until acknowledged.

If source audio removal fails, DELETE still commits the tombstone and clears transcript/job-checkpoint data, but returns retryable HTTP 503 with `Retry-After`. Repeating DELETE on the tombstoned ID retries filesystem removal; 200 acknowledges that cleanup succeeded (or the files were already absent).

## Edits

- `POST /v1/entries/{id}/revisions`: `{id,kind,baseRevisionId,sourceRawId,origin,utterances}`. Accept edits/restores as new immutable revisions; the supplied base must match the current revision of that kind. Return Entry. Repeated identical revision IDs are idempotent; differing content is rejected. Stale bases return HTTP 409, preserving both the user's local draft and server data.
- `POST /v1/entries/{id}/speakers`: operation body with `requestId` for idempotency. `rename` uses `{operation,speakerId,name}`; `merge` uses `{operation,speakerId,targetId,baseRawId}`; `split` uses `{operation,speakerId,utteranceIds,newName,baseRawId}`; `reassign` uses `{operation,utteranceIds,targetId,baseRawId}`. Return Entry. Attribution operations create a raw revision, preserve text/source links, and mark cleanup stale; rename updates display metadata without running the LLM.

The source raw revision of cleanup is explicit. Background results do not replace concurrent user edits. Errors are actionable and never trigger automatic cloud fallback.

Job command `requestId`, when supplied, is a stable UUID retained by the client across retries. Repeating an accepted command after response loss returns the current Entry without scheduling another run, even if the original run has completed or failed. Reusing the same request ID with a different operation or body returns 409. A deliberate new user action uses a new request ID; requests without IDs retain the original compatibility behavior.

### Audio delivery without inference

`POST /v1/entries/{id}/complete` verifies all manifest sizes and SHA-256 hashes
and acknowledges durable receipt with `audioVerified: true`, `receivedAt`, and
`status: received`. It is idempotent, refuses missing/damaged parts with 409,
and does not enqueue ASR. Existing processing states are preserved. New phone
uploads use this endpoint; downstream services explicitly invoke `/process` if
needed. Deploy the updated server before installing the updated phone client.

`GET /v1/entries/{id}/parts/{index}/audio` returns an original received M4A part
without waiting for assembly or inference. It requires the existing bearer
credential; missing uploads return 409 and invalid indices return 404. The
entry's ordered manifest supplies SHA-256 hashes for consumers. Existing pairing
credentials currently grant server-wide access; classroom student credentials
must be scoped before classroom deployment.

### Receiving spaces and discussions (foundation)

A receiving space is a persistent destination such as a research lab or teacher.
Groups are optional. A discussion is an optional occasion within a space, such
as a weekly meeting or classroom activity. Ordinary local recordings do not
require any of these resources. Live uploading is intended as an explicit option
for any discussion, not only classrooms.

Receiver credentials currently use existing paired-device tokens. Member tokens
are separate and cannot call legacy recording APIs or receiver overview APIs.
Space ownership belongs to the creating receiver credential.

- `POST /v1/spaces` (receiver): `{title, groups?: ["Group 1", ...]}` returns an ID
  and invitations. Omitting groups creates one ungrouped invitation. Invitations
  are reusable until space closure, returned only on creation and hashed at rest.
- `GET /v1/spaces` (receiver): lists owned receiving spaces.
- `POST /v1/spaces/join`: `{invitation, deviceName}` returns a member deviceToken,
  memberId, spaceId and spaceTitle; groupId/groupName are null when ungrouped.
- `POST /v1/spaces/heartbeat` (member): `{state, recordedMs}`; state is idle,
  recording, paused, uploading or finished. This is device-reported progress,
  not proof of audio receipt or AI analysis.
- `GET /v1/spaces/{id}` (owner): member progress, lastSeen (Unix seconds) and
  stale (>45 seconds). Invitations and credentials are excluded.
- `POST /v1/spaces/{id}/discussions` (owner): `{id: UUID, title}` creates an
  occasion idempotently. Reusing its ID with conflicting metadata returns 409.
- `GET /v1/spaces/{id}/discussions` (owner): discussion history.
- `POST /v1/spaces/{id}/close` (owner): disables admission and heartbeats;
  metadata/history remain available to the owner.

The earlier experimental classroom API was never deployed and has been replaced
by this general model. Live audio endpoints, scoped member audio access, Android
joining, receiver UI, invitation rotation and public deployment remain pending.

### Incremental audio delivery

Member bearer credentials use `/v1/spaces/captures`:

1. POST `{id, title, createdAt, discussionId?: UUID}` starts a recording. The
   destination and optional group come from membership, not client-supplied IDs.
2. POST `/{id}/parts` with `{index, sizeBytes, sha256, durationMs}` appends an
   immutable contiguous manifest entry. Identical repeats are idempotent.
3. PUT `/{id}/parts/{index}` streams original M4A bytes; size and hash are checked
   before durable replacement. Repeated identical uploads are safe.
4. GET `/{id}` returns declared and received parts for reconnect catch-up.
5. POST `/{id}/complete` with `{partCount}` verifies all files and acknowledges
   receipt. It refuses missing files/count mismatch and freezes the manifest.

Members cannot inspect or modify another member's capture. Owners can list
`GET /v1/spaces/{spaceId}/captures` and download each arrived original part at
`/{captureId}/parts/{index}/audio`, even before final completion. No inference is
scheduled. Capture part manifests support an optional `extension` (default m4a): m4a,
mp4, mp3, wav, ogg, flac, aac or webm. Original bytes and extension are preserved
on download with an appropriate MIME type. Android import is local-first, limited
to 64 MiB and two hours, and requires a format playable on the device. Imported
non-M4A audio currently uploads through receiving spaces, not legacy pairing. Space closure rejects new captures and membership heartbeats but allows existing
captures to finish uploading and be acknowledged.

Android invitations use:
`autominutes://join?server=<URL-encoded HTTPS origin>&invitation=<opaque invitation>`.
For local self-signed receivers, also supply `fingerprint=<SHA-256 leaf cert>`.
Without a fingerprint the client uses system CA trust and hostname validation;
HTTP and redirects are not accepted. Space credentials are stored encrypted in
`space.enc`, separately from legacy pairing. The connection screen supports joining/checking/leaving. Selected saved recordings
now route to this space; each recording snapshots encrypted destination credentials
so later space changes do not redirect retries. Live capture routing is implemented behind an explicit default-off toggle;
end-to-end emulator verification is in progress. Do not distribute this intermediate APK as a complete
space-upload release.

### Agent context and evidence-linked feedback

Receiver/owner calls `POST /v1/spaces/{spaceId}/agent-token` to issue a credential
restricted to one space. The token is returned once and hashed at rest. It cannot
create/close spaces, issue credentials, or inspect other spaces. All Agent tokens
for a space can be revoked with `DELETE /v1/spaces/{spaceId}/agent-tokens`.

`GET /v1/spaces/{spaceId}/context` accepts receiver or scoped Agent credentials.
It returns schemaVersion, capture metadata, received part hashes, ordered offsets,
authenticated audioPath values and producer-supplied feedback. In-progress captures
are explicitly distinguishable from complete receipts. Audio and feedback remain
untrusted source content; context instructions are explanatory, not an injection
security boundary for consuming agents.

`POST /v1/spaces/{spaceId}/captures/{captureId}/feedback` accepts:
`{id, producer, summary, evidence: [{partIndex,startMs,endMs}], questions:
[{text,evidence:[...]}]}`. Evidence times are relative to their audio part. Every
reference must be within an already received part. Feedback is append-only and
idempotent by ID; conflicts return 409. The service validates provenance links,
not the correctness of the producer's interpretation. No analysis is generated
unless a downstream Agent actually submits it. An automatic provider runner and
teacher-facing view are still pending.

### Receiver dashboard

The existing Python service now serves its dashboard at `/`. It includes receiving
space creation, optional groups, reusable invitation QR codes, member status,
original audio playback and evidence-linked Agent feedback. It uses same-origin
requests and a restrictive CSP, and renders user/Agent text as text nodes.

The CLI prints a private Receiver dashboard link using a stable credential saved
as `receiver-token` in the data directory (mode 0600). Opening this link restores
the same identity and spaces after browser or server restarts. The URL fragment
is consumed and removed immediately; browser persistence is limited to the tab
session. Back up the data directory, including this credential. Ordinary phone
pairing links are not dashboard login links. Space ownership is tied to the
receiver credential. Invitations can be rotated at `POST /v1/spaces/{id}/invitations`;
previous invite links stop admitting new members but existing member tokens stay
valid. The CLI supplies the advertised local origin and certificate fingerprint;
reverse-proxy deployments can configure `AUTOMINUTES_PUBLIC_URL=https://...`.
The receiver UI is repository-hosted, not a separately deployed Sites website.

Discussion-specific invitations: `POST /v1/spaces/{id}/invitations?discussionId=UUID`
validates the discussion belongs to the space and associates newly issued invites
with it. Join responses include optional discussionId/discussionTitle; Android
stores them with the destination credential snapshot and uploads capture metadata
accordingly. Omitting the parameter yields general-purpose space invitations.
Existing memberships and pending uploads retain their previous destination.
