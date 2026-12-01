# Teacher audio MCP

AutoMinutes provides a read-only Streamable HTTP MCP server using the official
MCP Python SDK. It does not transcribe, summarize, select interests, or send alerts.
Open **Agent / MCP 接入** directly in the teacher sidebar (or the mobile header).
Choose **生成并复制给 Agent** to create a named credential and copy a setup prompt
containing the endpoint, credential, and public certificate. Give it only to the
Agent you authorize. The prompt asks the Agent to persist client configuration
and verify with list_groups/list_recordings, without starting audio analysis.
If clipboard access is denied, the page selects the prompt for manual copying.
The secret-bearing prompt is cleared when the dialog closes; it is not stored in
browser storage and cannot be reconstructed from the server token hash.
Credentials include all groups owned by that teacher, their subgroups, and future
groups. Credentials can be named and revoked individually. Tokens are stored as
hashes; their full values are shown only on creation. Teacher passwords are not
MCP credentials and must not be supplied to an Agent.

Tools: `list_groups`, `list_recordings`, `get_recording`, `get_audio`, `get_changes`.
All enforce ownership. Group and recording lists support pagination; get_changes
provides durable event cursors across the teacher's groups, including withdrawals.
Audio remains in its original encoding. get_audio returns an expiring, revocable
five-minute URL with byte size/hash; it supports Range downloads. Whoever holds
this short-lived URL can download that part: do not publish it. The Agent chooses
its own audio-reading tools. There is no mandatory client download script.

## LAN setup without changing existing phone pairings

The existing receiver may use a certificate pinned by phones that contains only
localhost. Replacing it would invalidate those pins. Run a narrow TLS gateway for
MCP and its audio downloads on a separate port instead:

```sh
python -m autominutes --receive-only --advertise-host LAN_IP --data-dir /private/receiver
# Second terminal, same server machine:
python -m autominutes.mcp_gateway --data-dir /private/receiver --advertise-host LAN_IP --port 8770
```

The gateway issues a certificate including LAN_IP, localhost and 127.0.0.1. It
forwards only MCP and temporary audio-download routes to the local receiver using
verified HTTPS. It does not inject a credential: every Agent supplies its own.
It writes mcp-gateway.json so the teacher page displays the correct endpoint and
serves the corresponding public certificate. Existing phone TLS files are unchanged.
If the server IP changes, rerun the gateway with the new address, download its new
certificate, and update client configuration. Prefer a stable LAN address.

On a colleague's computer (same reachable LAN), log into the teacher page with
that colleague's account, create a credential, and download the public certificate.
Never copy the server's private key. The configuration is:

```sh
export CODEX_CA_CERTIFICATE="/path/to/autominutes-receiver.pem"
export AUTOMINUTES_MCP_TOKEN="YOUR_OWN_TEACHER_AGENT_TOKEN"
codex mcp add autominutes --url https://LAN_IP:8770/mcp/ --bearer-token-env-var AUTOMINUTES_MCP_TOKEN
codex
```

The two environment variables must be available to the Codex process; restarting
a desktop app from the Dock does not necessarily inherit terminal variables.
Other MCP clients should trust the public certificate using their own TLS settings
and send a Bearer token. Do not disable certificate validation. Same-machine
clients can use https://localhost:8770/mcp/ with the same certificate.

The teacher UI remains on port 8765. A campus Wi-Fi that isolates devices will
still prevent cross-computer connections; TLS cannot fix network reachability.
For production, a normal HTTPS reverse proxy and valid hostname certificate can
serve /mcp/ and /v1/agent-audio/ directly; the LAN gateway is unnecessary.

## Continuous intake

Start with list_recordings and save the first page's eventCursor. Fetch any
required recordings and parts, then poll get_changes after that cursor. Persist
progress after successful handling and deduplicate by event ID/recording/part.
An audio event is available before the whole recording is complete. Stop using
withdrawn recordings. MCP does not itself keep an Agent awake or push unsolicited
notifications; the Agent must run a monitoring task and choose how to notify.
