import argparse
import fcntl
import os
from pathlib import Path

import uvicorn

from .api import create_app
from .security import certificate, lan_host, pairing_uri


def main():
    parser = argparse.ArgumentParser(description="AutoMinutes Mac processing service (paired local-network HTTPS)")
    parser.add_argument("--host", default="0.0.0.0", help="Interface to listen on")
    parser.add_argument("--advertise-host", default=None, help="Mac LAN address reachable by the phone")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--data-dir", type=Path, default=Path(os.environ.get("AUTOMINUTES_DATA_DIR", "~/.local/share/AutoMinutes")).expanduser())
    parser.add_argument("--no-qr", action="store_true")
    parser.add_argument("--http", action="store_true", help="Serve HTTP behind a trusted HTTPS reverse proxy; requires AUTOMINUTES_PUBLIC_URL")
    parser.add_argument("--receive-only", action="store_true", help="Receive and verify audio; leave processing jobs queued")
    args = parser.parse_args()
    if not 1 <= args.port <= 65535:
        parser.error("port must be between 1 and 65535")
    if args.http and not os.environ.get("AUTOMINUTES_PUBLIC_URL", "").startswith("https://"):
        parser.error("--http requires AUTOMINUTES_PUBLIC_URL=https://your-domain")
    args.data_dir.mkdir(parents=True, exist_ok=True, mode=0o700)
    # A second service process must not reset or claim the first one's jobs.
    lock_descriptor = os.open(args.data_dir / "service.lock", os.O_WRONLY | os.O_CREAT, 0o600)
    try:
        fcntl.flock(lock_descriptor, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError:
        os.close(lock_descriptor)
        parser.exit(1, "AutoMinutes is already running with this data directory.\n")
    app = create_app(args.data_dir, start_worker=not args.receive_only)
    cert, key, fingerprint = certificate(app.state.service.directory / "tls")
    host = args.advertise_host or lan_host()
    app.state.connection = {"origin": f"https://{host}:{args.port}", "fingerprint": fingerprint}
    uri = pairing_uri(host, args.port, fingerprint, app.state.pairing_code)
    print("\nAutoMinutes: start the Android app and paste this pairing link, or open it using your phone's QR camera.")
    print("Pairing link can be used by multiple phones, repeatedly, for 10 minutes. Restart this command to replace it.")
    if not args.http:
        print(uri, flush=True)
    receiver = app.state.service.receiver_token()
    dashboard_origin = os.environ.get("AUTOMINUTES_PUBLIC_URL", app.state.connection["origin"]).rstrip("/")
    print(f"Receiver dashboard (keep private): {dashboard_origin}/#receiver={receiver}", flush=True)
    if not args.no_qr and not args.http:
        try:
            import qrcode
            qr = qrcode.QRCode(border=1)
            qr.add_data(uri)
            qr.make(fit=True)
            qr.print_ascii(invert=True)
        except (ImportError, UnicodeError):
            print("Use the printed pairing link.")
    print(f"\nData directory: {app.state.service.directory}")
    if args.receive_only:
        print("Receive-only mode: audio is verified and retained; processing stays queued until restarted without --receive-only.")
    print("Models and source audio stay on this Mac by default. Keep the Mac awake for processing.", flush=True)
    try:
        uvicorn.run(app, host=args.host, port=args.port, ssl_certfile=None if args.http else str(cert), ssl_keyfile=None if args.http else str(key),
                    ssl_ciphers="TLSv1.2+HIGH:!aNULL:!eNULL", access_log=False)
    finally:
        os.close(lock_descriptor)


if __name__ == "__main__":
    main()
