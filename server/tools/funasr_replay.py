"""Read-only, paced streaming benchmark; never writes production transcript data.

Run from server/: python tools/funasr_replay.py --help
The completion latency includes queueing after each packet became available, but
excludes phone capture, upload and UI polling. Reference text must be human-checked
to report accuracy; a final ASR transcript is only an agreement reference.
"""
import argparse
import hashlib
import heapq
import json
from pathlib import Path
import sqlite3
import sys
import time
import unicodedata

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from autominutes.funasr_stream import StreamingSession, SenseVoiceSession, load_model


def normalize(text):
    return ''.join(c for c in unicodedata.normalize('NFKC', text).lower()
                   if unicodedata.category(c)[0] in ('L', 'N'))


def error_rate(reference, hypothesis):
    from rapidfuzz.distance import Levenshtein
    reference, hypothesis = normalize(reference), normalize(hypothesis)
    return Levenshtein.distance(reference, hypothesis) / len(reference) if reference else None


def decode(path):
    import av
    import numpy as np
    resampler = av.AudioResampler(format='s16', layout='mono', rate=16000)
    chunks = []
    with av.open(str(path)) as audio:
        for frame in audio.decode(audio=0):
            for converted in resampler.resample(frame):
                chunks.append(converted.to_ndarray().flatten())
        for converted in resampler.resample(None):
            chunks.append(converted.to_ndarray().flatten())
    if not chunks:
        raise ValueError(f'No decoded audio: {path}')
    return np.concatenate(chunks).astype(np.float32) / 32768


def audio_inputs(args):
    import numpy as np
    reference = None
    if args.capture_id:
        from uuid import UUID
        cid = str(UUID(args.capture_id))
        with sqlite3.connect(f'file:{args.data_dir / "autominutes.sqlite3"}?mode=ro', uri=True) as db:
            row = db.execute('SELECT data FROM captures WHERE id=?', (cid,)).fetchone()
            if not row:
                raise ValueError('Capture not found')
            data = json.loads(row[0])
            if data['status'] == 'deleted':
                raise ValueError('Capture was deleted')
            result = db.execute("SELECT result FROM capture_transcripts WHERE capture_id=? AND status='ready'", (cid,)).fetchone()
            if result:
                reference = json.loads(result[0]).get('text')
        parts = []
        for i in sorted(data['receivedParts']):
            p = data['parts'][i]
            path = args.data_dir / 'captures' / cid / f'part-{i:04d}.{p.get("extension", "m4a")}'
            if hashlib.sha256(path.read_bytes()).hexdigest() != p['sha256']:
                raise ValueError('Audio checksum mismatch')
            parts.append(decode(path))
    elif args.silence:
        parts = [np.zeros(16000 * args.silence, dtype=np.float32)]
    elif args.noise:
        parts = [np.random.default_rng(42).normal(0, .005, 16000 * args.noise).astype(np.float32)]
    else:
        parts = [decode(path) for path in args.audio]
    if args.packet_ms:
        audio = np.concatenate(parts)
        stride = args.packet_ms * 16
        parts = [audio[i:i+stride] for i in range(0, len(audio), stride)]
    if not parts:
        raise ValueError('No audio')
    if args.reference:
        reference = args.reference.read_text()
    return parts, reference


def main():
    import numpy as np
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--model', type=Path, required=True)
    p.add_argument('--device', default='cuda:0')
    p.add_argument('--engine', choices=['paraformer', 'sensevoice'], default='paraformer')
    p.add_argument('--cpu-threads', type=int, default=4)
    p.add_argument('--data-dir', type=Path)
    source = p.add_mutually_exclusive_group(required=True)
    source.add_argument('--capture-id')
    source.add_argument('--audio', type=Path, nargs='+')
    source.add_argument('--silence', type=int)
    source.add_argument('--noise', type=int)
    p.add_argument('--packet-ms', type=int, help='Omit to retain original upload boundaries')
    p.add_argument('--concurrency', type=int, default=1)
    p.add_argument('--accelerated', action='store_true', help='No pacing; not an end-to-end latency test')
    p.add_argument('--reference', type=Path, help='Human checked UTF-8 reference')
    p.add_argument('--output', type=Path, required=True)
    args = p.parse_args()
    if not 1 <= args.concurrency <= 20:
        p.error('concurrency must be 1..20')
    if args.capture_id and not args.data_dir:
        p.error('--capture-id requires --data-dir')
    if args.packet_ms is not None and args.packet_ms <= 0:
        p.error('--packet-ms must be positive')
    parts, reference = audio_inputs(args)
    model = load_model(args.model, args.device, args.cpu_threads)
    factory = SenseVoiceSession if args.engine == 'sensevoice' else StreamingSession
    warm = factory(model)
    warm.feed(np.zeros(16000, dtype=np.float32), final=True)
    sessions = [factory(model) for _ in range(args.concurrency)]
    schedule = []
    endpoint = 0
    for index, samples in enumerate(parts):
        endpoint += len(samples) / 16000
        for client in range(args.concurrency):
            heapq.heappush(schedule, (endpoint, client, index))
    updates = []
    first_text = {}
    start = time.monotonic()
    while schedule:
        available, client, index = heapq.heappop(schedule)
        if not args.accelerated:
            time.sleep(max(0, start + available - time.monotonic()))
        began = time.monotonic()
        added = sessions[client].feed(parts[index], final=index == len(parts)-1)
        done = time.monotonic()
        if added:
            first_text.setdefault(client, done - start)
        updates.append(dict(client=client, part=index, audioEnd=available,
                            processingSeconds=done-began,
                            queueSeconds=None if args.accelerated else max(0, began-start-available),
                            completionSeconds=None if args.accelerated else done-start-available,
                            text=' '.join(s['text'] for s in added)))
    def percentiles(field):
        values = [u[field] for u in updates if u[field] is not None]
        return {f'p{n}': float(np.percentile(values, n)) for n in (50, 95, 99)} if values else None
    text = ' '.join(s['text'] for s in sessions[0].segments)
    report = dict(model=str(args.model), engine=args.engine,
                  cpuThreads=args.cpu_threads, concurrency=args.concurrency,
                  paced=not args.accelerated, durationSeconds=endpoint,
                  elapsedSeconds=time.monotonic()-start, firstTextSeconds=first_text,
                  processing=percentiles('processingSeconds'), queue=percentiles('queueSeconds'),
                  completion=percentiles('completionSeconds'), text=text,
                  referenceKind='human' if args.reference else 'final-asr-agreement' if reference else None,
                  characterErrorRate=error_rate(reference, text) if reference is not None else None,
                  reference=reference, segments=sessions[0].segments, updates=updates,
                  streamTexts=[' '.join(s['text'] for s in session.segments) for session in sessions])
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2))
    print(json.dumps({k:v for k,v in report.items() if k not in ('updates','segments','streamTexts','reference')}, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
