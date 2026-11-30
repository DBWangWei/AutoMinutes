"""SQLite transactions serialize entry/revision/job mutations and retain tombstones."""
import copy
import hashlib
import json
import os
from pathlib import Path
import secrets
import shutil
import sqlite3
import threading
import time
from datetime import datetime, timezone
from uuid import uuid4

from fastapi import HTTPException


def now():
    return datetime.now(timezone.utc).isoformat()


def digest(path):
    result = hashlib.sha256()
    with Path(path).open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            result.update(block)
    return result.hexdigest()


def request_hash(value):
    return hashlib.sha256(json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


class Store:
    def __init__(self, directory):
        self.directory = Path(directory).expanduser().resolve()
        self.directory.mkdir(parents=True, exist_ok=True, mode=0o700)
        os.chmod(self.directory, 0o700)
        self.lock = threading.RLock()
        self.db = sqlite3.connect(self.directory / "autominutes.sqlite3", check_same_thread=False)
        self.db.row_factory = sqlite3.Row
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.execute("PRAGMA foreign_keys=ON")
        self.db.execute("PRAGMA secure_delete=ON")
        self.db.executescript("""
        CREATE TABLE IF NOT EXISTS entries(id TEXT PRIMARY KEY, data TEXT, deleted INTEGER NOT NULL DEFAULT 0);
        CREATE TABLE IF NOT EXISTS tokens(hash TEXT PRIMARY KEY, device TEXT NOT NULL, created REAL NOT NULL);
        CREATE TABLE IF NOT EXISTS pairing(hash TEXT PRIMARY KEY, expires REAL NOT NULL);
        CREATE TABLE IF NOT EXISTS requests(entry_id TEXT, request_id TEXT, digest TEXT NOT NULL,
          PRIMARY KEY(entry_id,request_id));
        CREATE TABLE IF NOT EXISTS jobs(id TEXT PRIMARY KEY, entry_id TEXT NOT NULL, state TEXT NOT NULL,
          data TEXT NOT NULL, created REAL NOT NULL);
        CREATE UNIQUE INDEX IF NOT EXISTS one_active_job ON jobs(entry_id) WHERE state IN ('queued','running');
        """)
        # A previous process may have stopped after saving a partial stage.
        self.db.execute("UPDATE jobs SET state='queued' WHERE state='running'")
        self.db.commit()

    def entry_dir(self, entry_id):
        # All external IDs pass through UUID validation at the HTTP boundary.
        path = self.directory / "audio" / entry_id
        if path.parent != self.directory / "audio":
            raise HTTPException(400, "Invalid entry ID")
        return path

    def _get(self, entry_id):
        row = self.db.execute("SELECT data,deleted FROM entries WHERE id=?", (entry_id,)).fetchone()
        if row is None:
            raise HTTPException(404, "Recording not found")
        if row["deleted"]:
            raise HTTPException(410, "Recording was deleted")
        return json.loads(row["data"])

    def get(self, entry_id):
        with self.lock:
            return self._get(entry_id)

    def _save(self, entry):
        self.db.execute("UPDATE entries SET data=? WHERE id=? AND deleted=0", (json.dumps(entry, ensure_ascii=False), entry["id"]))

    def list(self):
        with self.lock:
            rows = self.db.execute("SELECT data FROM entries WHERE deleted=0").fetchall()
            return sorted((json.loads(r[0]) for r in rows), key=lambda e: e["createdAt"], reverse=True)

    def register(self, metadata):
        with self.lock, self.db:
            row = self.db.execute("SELECT data,deleted FROM entries WHERE id=?", (metadata["id"],)).fetchone()
            if row:
                entry = self._get(metadata["id"])
                if any(entry[k] != v for k, v in metadata.items()):
                    raise HTTPException(409, "An entry with this ID has different metadata or audio manifest")
                return entry
            entry = dict(metadata, status="waiting_upload", audioVerified=False, receivedParts=[],
                         speakers=[], revisions=[], currentRawId=None, currentCleanedId=None,
                         needsUpdate=False, error=None)
            self.db.execute("INSERT INTO entries(id,data) VALUES(?,?)", (entry["id"], json.dumps(entry, ensure_ascii=False)))
            self.entry_dir(entry["id"]).mkdir(parents=True, exist_ok=True, mode=0o700)
            return entry

    def part(self, entry_id, index):
        entry = self.get(entry_id)
        if index < 0 or index >= len(entry["parts"]):
            raise HTTPException(404, "Audio part not found in manifest")
        return entry["parts"][index]

    def commit_part(self, entry_id, index, temporary):
        with self.lock, self.db:
            entry = self._get(entry_id)
            part = self.part(entry_id, index)
            destination = self.entry_dir(entry_id) / f"part-{index:04d}.m4a"
            if temporary.stat().st_size != part["sizeBytes"] or digest(temporary) != part["sha256"]:
                raise HTTPException(400, "Audio size or SHA-256 does not match the saved manifest")
            os.replace(temporary, destination)
            directory_fd = os.open(destination.parent, os.O_RDONLY)
            try:
                os.fsync(directory_fd)
            finally:
                os.close(directory_fd)
            entry["receivedParts"] = sorted(set(entry["receivedParts"]) | {index})
            self._save(entry)
            return part

    def verify_audio(self, entry_id):
        with self.lock, self.db:
            entry = self._get(entry_id)
            for part in entry["parts"]:
                path = self.entry_dir(entry_id) / f"part-{part['index']:04d}.m4a"
                if not path.is_file() or path.stat().st_size != part["sizeBytes"] or digest(path) != part["sha256"]:
                    entry["audioVerified"] = False
                    entry["receivedParts"] = [i for i in entry["receivedParts"] if i != part["index"]]
                    self._save(entry)
                    # Commit integrity state even though scheduling is refused.
                    self.db.commit()
                    raise HTTPException(409, "Audio upload incomplete or damaged; resend the missing part")
            entry["audioVerified"] = True
            entry["receivedParts"] = list(range(len(entry["parts"])))
            self._save(entry)
            return entry

    def receive(self, entry_id):
        """Acknowledge durable audio delivery without scheduling inference."""
        with self.lock, self.db:
            entry = self.verify_audio(entry_id)
            if entry["status"] == "waiting_upload":
                entry["status"] = "received"
            entry.setdefault("receivedAt", now())
            self._save(entry)
            return entry

    def receiver_token(self):
        """Stable local receiver identity, recoverable from the private data directory."""
        path = self.directory / "receiver-token"
        with self.lock, self.db:
            if path.exists():
                token = path.read_text().strip()
                if not token.startswith("amr_") or len(token) < 40:
                    raise RuntimeError("Invalid receiver-token file; restore it from your data backup")
            else:
                token = "amr_" + secrets.token_urlsafe(40)
                fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
                with os.fdopen(fd, "w") as output:
                    output.write(token)
                    output.flush()
                    os.fsync(output.fileno())
            os.chmod(path, 0o600)
            self.db.execute("INSERT OR IGNORE INTO tokens VALUES(?,?,?)",
                (hashlib.sha256(token.encode()).hexdigest(), "Receiver dashboard", time.time()))
            return token

    def issue_pairing(self, code=None, lifetime=600):
        code = code or secrets.token_urlsafe(32)
        with self.lock, self.db:
            self.db.execute("DELETE FROM pairing")
            self.db.execute("INSERT INTO pairing(hash,expires) VALUES(?,?)", (hashlib.sha256(code.encode()).hexdigest(), time.time() + lifetime))
        return code

    def pair(self, code, device):
        token = secrets.token_urlsafe(40)
        with self.lock, self.db:
            row = self.db.execute("SELECT expires FROM pairing WHERE hash=?", (hashlib.sha256(code.encode()).hexdigest(),)).fetchone()
            if not row or row[0] < time.time():
                raise HTTPException(401, "Pairing link expired or replaced; generate a new link on the Mac")
            self.db.execute("INSERT INTO tokens VALUES(?,?,?)", (hashlib.sha256(token.encode()).hexdigest(), device, time.time()))
        return token

    def authorized(self, token):
        with self.lock:
            return self.db.execute("SELECT 1 FROM tokens WHERE hash=?", (hashlib.sha256(token.encode()).hexdigest(),)).fetchone() is not None

    def revision(self, entry, revision_id, kind=None):
        for revision in entry["revisions"]:
            if revision["id"] == revision_id and (kind is None or revision["kind"] == kind):
                return copy.deepcopy(revision)
        raise HTTPException(404, "Transcript revision not found")

    @staticmethod
    def _needs_update(entry):
        cleaned = next((r for r in entry["revisions"] if r["id"] == entry["currentCleanedId"]), None)
        entry["needsUpdate"] = bool(cleaned and cleaned.get("sourceRawId") != entry["currentRawId"])

    def add_edit(self, entry_id, value):
        with self.lock, self.db:
            entry = self._get(entry_id)
            hash_value = request_hash(value)
            existing = self.db.execute("SELECT digest FROM requests WHERE entry_id=? AND request_id=?", (entry_id, value["id"])).fetchone()
            if existing:
                if existing[0] != hash_value:
                    raise HTTPException(409, "Revision ID already used for different content")
                return entry
            if any(r["id"] == value["id"] for r in entry["revisions"]):
                raise HTTPException(409, "Revision ID already belongs to an existing transcript")
            pointer = "currentRawId" if value["kind"] == "raw" else "currentCleanedId"
            if entry[pointer] != value["baseRevisionId"]:
                raise HTTPException(409, "This transcript changed on another device; your local edit is retained")
            base = self.revision(entry, value["baseRevisionId"], value["kind"])
            source_id = value.get("sourceRawId") if value["kind"] == "cleaned" else None
            if value["kind"] == "cleaned":
                if not source_id:
                    source_id = base.get("sourceRawId")
                self.revision(entry, source_id, "raw")
            self.validate_utterances(entry, value["utterances"])
            anchors = lambda items: {(u["id"], u["startMs"], u["endMs"]) for u in items}
            if value["origin"] == "edit" and anchors(value["utterances"]) != anchors(base["utterances"]):
                raise HTTPException(422, "Text edits must preserve utterance IDs and source audio intervals")
            if value["kind"] == "cleaned" and value["origin"] == "edit" and source_id != base.get("sourceRawId"):
                raise HTTPException(422, "A cleaned edit must retain its original raw source revision")
            if value["origin"] == "restore" and not any(
                r["kind"] == value["kind"] and r["utterances"] == value["utterances"]
                and (value["kind"] == "raw" or r.get("sourceRawId") == source_id)
                for r in entry["revisions"]
            ):
                raise HTTPException(422, "Restore must select an existing revision snapshot")
            new_revision = {"id": value["id"], "kind": value["kind"], "createdAt": now(),
                            "sourceRawId": source_id, "parentId": value["baseRevisionId"],
                            "origin": value["origin"], "utterances": value["utterances"]}
            entry["revisions"].append(new_revision)
            entry[pointer] = value["id"]
            self._needs_update(entry)
            self._save(entry)
            self.db.execute("INSERT INTO requests VALUES(?,?,?)", (entry_id, value["id"], hash_value))
            return entry

    @staticmethod
    def validate_utterances(entry, utterances):
        known = {s["id"] for s in entry["speakers"]}
        if len({u.get("speakerId") for u in utterances if u.get("speakerId")}) > 4:
            raise HTTPException(422, "Version 1 supports up to four active speakers")
        for utterance in utterances:
            if utterance["endMs"] > entry["durationMs"] + 3000:
                raise HTTPException(422, "Utterance extends beyond the source recording")
            if entry["kind"] == "memo" and utterance.get("speakerId") is not None:
                raise HTTPException(422, "Voice memos do not have speaker assignments")
            if utterance.get("speakerId") and utterance["speakerId"] not in known:
                raise HTTPException(422, "Unknown speaker assignment")

    def speaker_operation(self, entry_id, value):
        with self.lock, self.db:
            entry = self._get(entry_id)
            if entry["kind"] != "meeting":
                raise HTTPException(409, "Voice memos do not use speaker attribution")
            hash_value = request_hash(value)
            prior = self.db.execute("SELECT digest FROM requests WHERE entry_id=? AND request_id=?", (entry_id, value["requestId"])).fetchone()
            if prior:
                if prior[0] != hash_value:
                    raise HTTPException(409, "Speaker request ID was already used")
                return entry
            speakers = {s["id"]: s for s in entry["speakers"]}
            operation = value["operation"]
            source = value.get("speakerId")
            target = value.get("targetId")
            if source and source not in speakers or target and target not in speakers:
                raise HTTPException(404, "Speaker not found")
            if operation == "rename":
                speakers[source]["name"] = value["name"]
            else:
                if entry["currentRawId"] != value["baseRawId"]:
                    raise HTTPException(409, "Raw transcript changed; reload before correcting speakers")
                raw = self.revision(entry, value["baseRawId"], "raw")
                utterance_ids = set(value.get("utteranceIds", []))
                known_utterances = {u["id"] for u in raw["utterances"]}
                if not utterance_ids <= known_utterances:
                    raise HTTPException(422, "An utterance is not in this raw revision")
                if operation == "split":
                    if any(u.get("speakerId") != source for u in raw["utterances"] if u["id"] in utterance_ids):
                        raise HTTPException(422, "Split utterances must belong to the selected speaker")
                    target = "speaker-" + str(uuid4())
                    speakers[target] = {"id": target, "name": value["newName"]}
                for utterance in raw["utterances"]:
                    if operation == "merge" and utterance.get("speakerId") == source or operation in ("split", "reassign") and utterance["id"] in utterance_ids:
                        utterance["speakerId"] = target
                if len({u["speakerId"] for u in raw["utterances"] if u.get("speakerId")}) > 4:
                    raise HTTPException(422, "Version 1 supports up to four active speakers")
                # Keep merged IDs in metadata so historic revisions remain readable.
                raw.update(id=str(uuid4()), createdAt=now(), parentId=raw["id"], origin="edit")
                entry["revisions"].append(raw)
                entry["currentRawId"] = raw["id"]
                self._needs_update(entry)
            entry["speakers"] = list(speakers.values())
            self._save(entry)
            self.db.execute("INSERT INTO requests VALUES(?,?,?)", (entry_id, value["requestId"], hash_value))
            return entry

    def _command_seen(self, entry_id, request_id, command):
        if request_id is None:
            return False
        row = self.db.execute("SELECT digest FROM requests WHERE entry_id=? AND request_id=?", (entry_id, request_id)).fetchone()
        if row and row[0] != request_hash(command):
            raise HTTPException(409, "Command request ID was already used with a different body or operation")
        return row is not None

    def _remember_command(self, entry_id, request_id, command):
        if request_id is not None:
            self.db.execute("INSERT INTO requests VALUES(?,?,?)", (entry_id, request_id, request_hash(command)))

    def schedule(self, entry_id, mode="process", source_raw_id=None, request_id=None):
        with self.lock:
            entry = self._get(entry_id)
            command = {"operation": mode, "rawRevisionId": source_raw_id}
            if self._command_seen(entry_id, request_id, command):
                return entry
            active = self.db.execute("SELECT id FROM jobs WHERE entry_id=? AND state IN ('queued','running')", (entry_id,)).fetchone()
            if active:
                if mode in ("process", "retry"):
                    with self.db:
                        self._remember_command(entry_id, request_id, command)
                    return entry
                raise HTTPException(409, "Processing is already running for this recording")
            if mode in ("process", "retry") and entry["status"] == "ready":
                with self.db:
                    self._remember_command(entry_id, request_id, command)
                return entry
            if mode == "cleanup":
                self.revision(entry, source_raw_id, "raw")
            else:
                entry = self.verify_audio(entry_id)
            checkpoint = {}
            if mode in ("process", "retry"):
                prior = self.db.execute("SELECT data FROM jobs WHERE entry_id=? AND state IN ('failed','cancelled') ORDER BY created DESC LIMIT 1", (entry_id,)).fetchone()
                if prior:
                    checkpoint = json.loads(prior[0]).get("checkpoint", {})
            if mode == "cleanup":
                checkpoint = {"rawId": source_raw_id, "diarized": True}
            job = {"id": str(uuid4()), "entryId": entry_id, "mode": mode,
                   "rawAtStart": entry["currentRawId"], "cleanedAtStart": entry["currentCleanedId"],
                   "checkpoint": checkpoint, "cancelRequested": False, "stage": "queued"}
            with self.db:
                self.db.execute("INSERT INTO jobs VALUES(?,?,?,?,?)", (job["id"], entry_id, "queued", json.dumps(job), time.time()))
                entry.update(status="queued", error=None)
                self._save(entry)
                self._remember_command(entry_id, request_id, command)
            return entry

    def claim_job(self):
        with self.lock, self.db:
            row = self.db.execute("SELECT data FROM jobs WHERE state='queued' ORDER BY created LIMIT 1").fetchone()
            if not row:
                return None
            job = json.loads(row[0])
            self.db.execute("UPDATE jobs SET state='running' WHERE id=?", (job["id"],))
            return job

    def job_cancelled(self, job):
        with self.lock:
            row = self.db.execute("SELECT state,data FROM jobs WHERE id=?", (job["id"],)).fetchone()
            if not row:
                return True
            return row[0] == "cancelled" or json.loads(row[1]).get("cancelRequested", False)

    def checkpoint(self, job, stage):
        job["stage"] = stage
        with self.lock, self.db:
            # Preserve cancellation requested concurrently while a model was running.
            self._save_job(job)
            entry = self._get(job["entryId"])
            if not job["cancelRequested"]:
                entry["status"] = stage if stage in ("transcribing", "diarizing", "cleaning") else "queued"
                self._save(entry)

    def _save_job(self, job):
        row = self.db.execute("SELECT data FROM jobs WHERE id=?", (job["id"],)).fetchone()
        if row and json.loads(row[0]).get("cancelRequested"):
            job["cancelRequested"] = True
        self.db.execute("UPDATE jobs SET data=? WHERE id=?", (json.dumps(job), job["id"]))

    def add_model_revision(self, job, kind, utterances, *, source_raw_id=None, speakers=None, expected_raw=None, provenance=None):
        with self.lock, self.db:
            entry = self._get(job["entryId"])
            pointer = "currentRawId" if kind == "raw" else "currentCleanedId"
            revision = {"id": str(uuid4()), "kind": kind, "createdAt": now(), "sourceRawId": source_raw_id,
                        "parentId": expected_raw if kind == "raw" else job["cleanedAtStart"],
                        "origin": "model", "utterances": copy.deepcopy(utterances)}
            if provenance:
                revision["provenance"] = provenance
            entry["revisions"].append(revision)
            if kind == "raw":
                if entry[pointer] == expected_raw:
                    entry[pointer] = revision["id"]
                if speakers is not None:
                    # Preserve any names already supplied by the user.
                    names = {s["id"]: s["name"] for s in entry["speakers"]}
                    merged = {s["id"]: s for s in entry["speakers"]}
                    merged.update({s["id"]: dict(s, name=names.get(s["id"], s["name"])) for s in speakers})
                    entry["speakers"] = list(merged.values())
            elif entry[pointer] == job["cleanedAtStart"] and entry["currentRawId"] == source_raw_id:
                entry[pointer] = revision["id"]
            self._needs_update(entry)
            self._save(entry)
            # The revision and its resume pointer are committed in one SQLite transaction.
            # A crash between separate writes must not create an unselected duplicate result.
            if kind == "raw":
                job["checkpoint"]["rawId"] = revision["id"]
                if speakers is not None:
                    job["checkpoint"]["diarized"] = True
            else:
                job["checkpoint"]["cleanedRevisionId"] = revision["id"]
            self._save_job(job)
            return revision

    def finish(self, job, state, error=None):
        with self.lock, self.db:
            self.db.execute("UPDATE jobs SET state=?,data=? WHERE id=?", (state, json.dumps(job), job["id"]))
            try:
                entry = self._get(job["entryId"])
            except HTTPException:
                return
            entry.update(status={"done": "ready", "failed": "failed", "cancelled": "cancelled"}[state], error=error)
            self._needs_update(entry)
            self._save(entry)

    def cancel(self, entry_id, request_id=None):
        with self.lock, self.db:
            entry = self._get(entry_id)
            command = {"operation": "cancel"}
            if self._command_seen(entry_id, request_id, command):
                return entry
            rows = self.db.execute("SELECT id,state,data FROM jobs WHERE entry_id=? AND state IN ('queued','running')", (entry_id,)).fetchall()
            for row in rows:
                job = json.loads(row["data"])
                job["cancelRequested"] = True
                self.db.execute("UPDATE jobs SET state=?,data=? WHERE id=?", ("cancelled" if row["state"] == "queued" else "running", json.dumps(job), row["id"]))
            if rows:
                entry.update(status="cancelled", error=None)
                self._save(entry)
            self._remember_command(entry_id, request_id, command)
            return entry

    def delete(self, entry_id):
        with self.lock, self.db:
            row = self.db.execute("SELECT deleted FROM entries WHERE id=?", (entry_id,)).fetchone()
            if row is None:
                # Remember even a delete-before-upload so a pending phone save cannot resurrect it.
                self.db.execute("INSERT INTO entries(id,data,deleted) VALUES(?,NULL,1)", (entry_id,))
            elif not row[0]:
                self.cancel(entry_id)
                self.db.execute("UPDATE entries SET deleted=1,data=NULL WHERE id=?", (entry_id,))
            self.db.execute("DELETE FROM requests WHERE entry_id=?", (entry_id,))
            # Checkpoints can contain raw IDs, paths, and completed cleaned text.
            # Missing active jobs are treated as cancelled by running workers.
            self.db.execute("DELETE FROM jobs WHERE entry_id=?", (entry_id,))
        with self.lock:
            self.db.execute("PRAGMA wal_checkpoint(TRUNCATE)")
            directory = self.entry_dir(entry_id)
            try:
                shutil.rmtree(directory)
            except FileNotFoundError:
                if directory.exists():
                    raise HTTPException(503, "Entry deleted, but source audio removal is incomplete. Retry Delete to finish removing stored audio.", headers={"Retry-After": "5"}) from None
            except OSError:
                # The committed tombstone prevents recreation and hides transcript
                # data immediately. Repeated DELETE still attempts disk cleanup.
                raise HTTPException(503, "Entry deleted, but source audio could not be removed from the Mac. Check disk permissions and retry Delete.", headers={"Retry-After": "5"}) from None
        return {"deleted": True, "id": entry_id}
