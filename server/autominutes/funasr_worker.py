"""Independent streaming worker compatible with existing Android transcript reads.

Restart recovery replays retained audio to rebuild model caches, suppressing old
snapshots until the previous checkpoint is reached. No model tensors are pickled.
Use a separate environment/GPU and disable legacy live ASR before enabling this.
"""
import argparse
import fcntl
import hashlib
import json
import logging
from pathlib import Path
import sqlite3
import time

from .capture_transcripts import initialize
from .funasr_stream import StreamingSession, SenseVoiceSession, load_model

log = logging.getLogger(__name__)
MODEL = 'funasr/paraformer-zh-streaming'


def save_snapshot(db, cid, session, next_part, model_name=MODEL):
    """Do not resurrect deleted audio or overwrite a completed final transcript."""
    with db:
        db.execute('BEGIN IMMEDIATE')
        row = db.execute('SELECT data FROM captures WHERE id=?', (cid,)).fetchone()
        if not row:
            return False
        data = json.loads(row[0])
        if data['status'] not in ('uploading', 'received') or not data.get('liveTranscript'):
            return False
        final = db.execute('SELECT status FROM capture_transcripts WHERE capture_id=?', (cid,)).fetchone()
        if final and final[0] == 'ready':
            return False
        old = db.execute('SELECT next_part,finalized,segments,updated FROM capture_stream_state WHERE capture_id=?', (cid,)).fetchone()
        if old and (next_part < old[0] or old[1] and not session.closed):
            return False
        encoded = json.dumps(session.segments, ensure_ascii=False)
        stamp = max(time.time(), old[3] + .000001 if old else 0)
        db.execute('INSERT OR REPLACE INTO capture_stream_state VALUES(?,?,?,?,?,?)',
                   (cid, next_part, int(session.closed), encoded, model_name, stamp))
        if (old and old[2] != encoded) or (not old and session.segments):
            from .store import now
            db.execute('INSERT INTO capture_events(space_id,capture_id,kind,part_index,created) VALUES(?,?,?,?,?)',
                       (data['spaceId'], cid, 'transcript_live', None, now()))
        return True


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--data-dir', type=Path, required=True)
    p.add_argument('--model', type=Path, required=True)
    p.add_argument('--device', default='cuda:0')
    p.add_argument('--engine', choices=['paraformer', 'sensevoice'], default='paraformer')
    p.add_argument('--cpu-threads', type=int, default=4)
    p.add_argument('--max-sessions', type=int, default=20)
    args = p.parse_args()
    if args.max_sessions < 1:
        p.error('max-sessions must be positive')
    logging.basicConfig(level=logging.INFO)
    lock = (args.data_dir / 'funasr-worker.lock').open('w')
    fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    db = sqlite3.connect(args.data_dir / 'autominutes.sqlite3', timeout=30)
    db.execute('PRAGMA journal_mode=WAL')
    db.execute('PRAGMA secure_delete=ON')
    initialize(db)
    db.commit()
    from faster_whisper.audio import decode_audio
    import numpy as np
    model = load_model(args.model, args.device, args.cpu_threads)
    factory = SenseVoiceSession if args.engine == 'sensevoice' else StreamingSession
    model_name = 'funasr/SenseVoiceSmall-rolling' if args.engine == 'sensevoice' else MODEL
    sessions, retry_after = {}, {}
    log.info('FunASR streaming model ready; max sessions=%s', args.max_sessions)
    while True:
        rows = db.execute('''SELECT c.id,c.data,s.next_part,s.finalized FROM captures c
            LEFT JOIN capture_stream_state s ON s.capture_id=c.id
            LEFT JOIN capture_transcripts t ON t.capture_id=c.id
            WHERE json_extract(c.data,'$.liveTranscript')=1
              AND json_extract(c.data,'$.status') IN ('uploading','received')
              AND (t.status IS NULL OR t.status!='ready') AND COALESCE(s.finalized,0)=0
            ORDER BY c.rowid''').fetchall()
        active = {row[0] for row in rows}
        for cid in list(sessions):
            if cid not in active or time.monotonic()-sessions[cid]['touched'] > 120:
                del sessions[cid]
        retry_after = {cid: value for cid, value in retry_after.items() if cid in active}
        progressed = False
        for cid, raw, saved_part, _ in rows:
            if time.monotonic() < retry_after.get(cid, 0):
                continue
            data = json.loads(raw)
            if not data['receivedParts']:
                continue
            if cid not in sessions:
                if data['status'] == 'uploading' and (saved_part or 0) >= len(data['receivedParts']):
                    continue
                if len(sessions) >= args.max_sessions:
                    continue
                sessions[cid] = dict(session=factory(model), next_part=0,
                                     touched=time.monotonic(), checkpoint=saved_part or 0)
            state = sessions[cid]
            index = state['next_part']
            final = data['status'] == 'received'
            if index not in data['receivedParts'] and not (final and index == len(data['parts'])):
                continue  # Out-of-order uploads must not skip missing audio.
            try:
                samples = np.empty(0, dtype=np.float32)
                if index < len(data['parts']):
                    part = data['parts'][index]
                    path = args.data_dir / 'captures' / cid / f'part-{index:04d}.{part.get("extension", "m4a")}'
                    if hashlib.sha256(path.read_bytes()).hexdigest() != part['sha256']:
                        raise ValueError('Audio checksum mismatch')
                    samples = decode_audio(str(path), sampling_rate=16000)
                    state['next_part'] += 1
                state['session'].feed(samples, final=final and state['next_part'] == len(data['parts']))
                state['touched'] = time.monotonic()
                if state['next_part'] >= state['checkpoint']:
                    save_snapshot(db, cid, state['session'], state['next_part'], model_name)
                if state['session'].closed:
                    del sessions[cid]
                progressed = True
            except Exception:
                log.exception('Streaming ASR failed for %s part %s; retrying from durable audio', cid, index)
                sessions.pop(cid, None)
                retry_after[cid] = time.monotonic() + 15
        if not progressed:
            time.sleep(.25)


if __name__ == '__main__':
    main()
