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
# Logs show the teacher dashboard URL.
docker compose --env-file deploy/.env -f deploy/compose.yaml logs receiver
```

Caddy obtains/renews a trusted certificate. Open the teacher dashboard URL,
register an account, and sign in. Create groups/subgroups and show their invitation
QR codes. Each teacher has a separate group and audio library. Install the
Android app before opening its `autominutes://join` link. Public invitations omit
certificate fingerprints and Android validates the hostname and trusted chain.

Use `docker compose ... ps` to confirm health. A healthy receiver proves HTTP
readiness only; also test the public HTTPS URL and a phone upload before class.
This configuration is supplied but has not been deployed to a real public host
in this workspace. No cloud account or domain has been configured here.

The named `recordings` volume includes original audio, account/password hashes,
sessions and group memberships. Back up the entire volume consistently (stop the
receiver for a filesystem copy); retain ownership and permissions. Teachers sign
in with their own accounts, while students use group invitations. Restarting the
service preserves accounts, unexpired sessions, student and Agent credentials.
Set `AUTOMINUTES_ALLOW_REGISTRATION=false` in deploy/.env to close registration.
For password recovery, use the local operator command in the root README.
Existing receiver-token files are retained only for one-time legacy group claims.

## Local Mac testing

Run `python -m autominutes --receive-only --advertise-host <Mac-LAN-IP>` inside the
server environment. The CLI prints the dashboard URL. Register or sign in to create group invitations.
Legacy direct pairing is disabled once teacher accounts exist. Local invitations
pin the receiver certificate, while the desktop browser may require trusting the
local certificate. Keep the same data directory to preserve the certificate and
receiver identity. If the Mac changes address, regenerate invitations after
restarting with the new address; existing phones must reconnect to that endpoint.
A stable domain avoids this inconvenience.

## Processing and feedback

Receive-only deployment requires no Whisper, diarization, or LLM models. Uploaded
bytes are stored and acknowledged independently of processing. Create a scoped
Agent credential using the authenticated API and use `/v1/spaces/{id}/context` to read ordered
original audio and submit evidence-linked feedback (see `api.md`). The current
framework does not automatically produce analysis without a configured consumer.

Online mode uploads sealed parts, not every microphone sample. In the emulator,
a 48 kbps capture produced its first segment in roughly 30 seconds; encoding and
network conditions affect actual latency. Ordinary recordings and imported audio
remain local until explicitly selected for upload.
