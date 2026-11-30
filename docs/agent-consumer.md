# Connecting an Agent to a receiving space

The phone is an intake client. Any Agent can consume the authenticated JSON context
at `/v1/spaces/{spaceId}/context`, download original audio parts and publish
summary/questions with part-relative evidence intervals. Create a space-scoped
Agent token in the receiver dashboard; it cannot manage other spaces or issue
credentials. Keep tokens in environment/secret configuration, not a repository.

A reference consumer is included for local Whisper ASR and an explicitly selected
OpenAI-compatible text-analysis endpoint:

```sh
export AUTOMINUTES_AGENT_TOKEN='your-space-scoped-token'
export AUTOMINUTES_WHISPER_MODEL='/absolute/path/to/multilingual-model.bin'
# Optional. Omitting these produces local transcript artifacts without feedback.
export AUTOMINUTES_ANALYSIS_URL='https://your-provider.example/v1'
export AUTOMINUTES_ANALYSIS_MODEL='your-model'
export AUTOMINUTES_ANALYSIS_KEY='your-provider-key'
python -m autominutes.consume_space \
  --url https://your-receiver.example \
  --space SPACE_UUID --cache /private/path/agent-cache --watch
```

Install FFmpeg and whisper.cpp on the consumer machine. The receiver itself can
remain receive-only. `--watch` checks every 30 seconds after each processing pass;
omit it for a single pass. Local testing can use `https://localhost:8765` with
`--ca-file /path/to/receiver/tls/server-cert.pem`; certificate and hostname checks
remain enabled. A remote server URL and remote analysis endpoint require HTTPS.
No automatic fallback sends data to a different provider.

The cache retains original audio, per-part ASR JSON, a combined `transcript.json`,
and the last published feedback. Size/hash mismatch aborts before transcription.
Successful part transcripts are reused; a changed capture or completion state
can produce a new feedback revision. Duplicate successful passes do not republish.
For long transcripts above this reference consumer's 120k-character input limit,
use an Agent with hierarchical/chunked summarization. Do not run multiple consumer
processes against the same cache directory concurrently.

The analysis service receives transcript text only when explicitly configured.
Feedback must cite received audio intervals; this validates links, not semantic
accuracy. No emotion inference, grading, speaker identification or teaching-material
management is implemented here. A production ASR provider (including Doubao) can
replace local transcription without changing the mobile upload contract.

Current validation uses deterministic test providers for consumer orchestration,
cache behavior, publication idempotency and corrupt-download rejection. Real
end-to-end model analysis has not been verified here: no analysis endpoint/model
credentials were supplied. Existing local audio-transcription tests are separate
from this new consumer's analysis path.
