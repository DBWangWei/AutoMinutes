# A stable receiving address

A receiving space belongs to a server. Invitations carry its HTTPS origin and a
space/group invitation, so participants do not type IP addresses or certificates.
For normal classroom use, prefer a fixed public hostname: campus Wi-Fi often
blocks communication between two devices on the same network. A phone can then
upload over Wi-Fi or mobile data; the teacher can use the same dashboard anywhere.
A public host/domain is not provisioned by this repository.

## Public HTTPS with Docker Compose

Use a Linux server with Docker Compose, a domain you control pointing to that
server, and inbound TCP ports 80/443 available. The receiver's HTTP port is only
on the internal Compose network and is not published to the host.

```sh
cp deploy/.env.example deploy/.env
# Edit AUTOMINUTES_DOMAIN in deploy/.env.
docker compose --env-file deploy/.env -f deploy/compose.yaml up --build -d
# This output contains a private receiver login link. Keep it private.
docker compose --env-file deploy/.env -f deploy/compose.yaml logs receiver
```

Caddy obtains/renews a trusted certificate. Open the private Receiver dashboard
link from the logs. Create a space, leave groups blank for general meetings or
supply one name per classroom group, and show the invitation QR. Install the
Android app before opening its `autominutes://join` link. Public invitations omit
certificate fingerprints and Android validates the hostname and trusted chain.

Use `docker compose ... ps` to confirm health. A healthy receiver proves HTTP
readiness only; also test the public HTTPS URL and a phone upload before class.
This configuration is supplied but has not been deployed to a real public host
in this workspace. No cloud account or domain has been configured here.

The named `recordings` volume includes original audio, database, and private
`receiver-token`. Back up the entire volume consistently (stop the receiver for a
filesystem copy); retain ownership and permissions. The receiver-token preserves
access to existing spaces when opening a new browser session. Do not share the
receiver link with students; share space invitations instead. Restarting the
service preserves existing student and Agent credentials.

## Local Mac testing

Run `python -m autominutes --receive-only --advertise-host <Mac-LAN-IP>` inside the
server environment. The CLI prints a private dashboard link and a legacy pairing
link. Use the dashboard to create receiving-space invitations. Local invitations
pin the receiver certificate, while the desktop browser may require trusting the
local certificate. Keep the same data directory to preserve the certificate and
receiver identity. If the Mac changes address, regenerate invitations after
restarting with the new address; existing phones must reconnect to that endpoint.
A stable domain avoids this inconvenience.

## Processing and feedback

Receive-only deployment requires no Whisper, diarization, or LLM models. Uploaded
bytes are stored and acknowledged independently of processing. Create a scoped
Agent credential in the dashboard and use `/v1/spaces/{id}/context` to read ordered
original audio and submit evidence-linked feedback (see `api.md`). The current
framework does not automatically produce analysis without a configured consumer.

Online mode uploads sealed parts, not every microphone sample. In the emulator,
a 48 kbps capture produced its first segment in roughly 30 seconds; encoding and
network conditions affect actual latency. Ordinary recordings and imported audio
remain local until explicitly selected for upload.
