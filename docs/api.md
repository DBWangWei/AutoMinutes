# AutoMinutes API v1

All routes except `GET /health` and `POST /v1/pair` require `Authorization: Bearer <deviceToken>`. Runtime transport is HTTPS; Android validates the leaf certificate SHA-256 fingerprint obtained from the one-time pairing URI.

Pairing URI: `autominutes://pair?host=<LAN IP>&port=8765&fingerprint=<lowercase SHA256 hex>&code=<one-time secret>`. `POST /v1/pair` body `{code, deviceName}` returns `{deviceToken}`. GET `/v1/capabilities` returns readiness/default provider information without secrets.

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
