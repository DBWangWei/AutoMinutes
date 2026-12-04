"""Single GPU ASR worker. Independent of HTTP/audio uploads; restart-safe queue."""
import argparse
import fcntl
import hashlib
import json
import logging
import os
from pathlib import Path
import sqlite3
import time
from .capture_transcripts import initialize

log=logging.getLogger(__name__)


def assign_speakers(segments, turns):
    """Use maximum temporal overlap, leaving unassigned words explicitly unknown."""
    names={}
    for turn in turns:
        if turn['speaker'] not in names:names[turn['speaker']]=f"说话人 {len(names)+1}"
    for segment in segments:
        scores={}
        for turn in turns:
            overlap=max(0,min(segment['end'],turn['end'])-max(segment['start'],turn['start']))
            scores[turn['speaker']]=scores.get(turn['speaker'],0)+overlap
        best=max(scores,key=scores.get) if scores else None
        segment['speaker']=names[best] if best is not None and scores[best]>0 else None
    return segments


def finish(db,cid,status,result=None,error=None):
    # BEGIN IMMEDIATE serializes this check+write against withdrawal and group deletion.
    db.execute('BEGIN IMMEDIATE')
    try:
        row=db.execute('SELECT data FROM captures WHERE id=?',(cid,)).fetchone()
        if row and json.loads(row[0])['status']=='received':
            db.execute('UPDATE capture_transcripts SET status=?,result=?,error=?,updated=? WHERE capture_id=?',
                       (status,json.dumps(result,ensure_ascii=False) if result else None,error,time.time(),cid))
            if status=='ready':
                db.execute('DELETE FROM capture_live_transcripts WHERE capture_id=?',(cid,))
                db.execute('DELETE FROM capture_stream_state WHERE capture_id=?',(cid,))
                from .store import now
                value=json.loads(row[0])
                db.execute('INSERT INTO capture_events(space_id,capture_id,kind,part_index,created) VALUES(?,?,?,?,?)',(value['spaceId'],cid,'transcribed',None,now()))
        else:db.execute('DELETE FROM capture_transcripts WHERE capture_id=?',(cid,))
        db.commit()
    except BaseException:db.rollback();raise


def queued_live_part(db):
    return db.execute("""
        SELECT c.id,c.data,p.value
        FROM captures c, json_each(c.data,'$.receivedParts') p
        WHERE json_extract(c.data,'$.status')='uploading'
          AND json_extract(c.data,'$.liveTranscript')=1
          AND NOT EXISTS (SELECT 1 FROM capture_live_transcripts t
                          WHERE t.capture_id=c.id AND t.part_index=p.value)
        ORDER BY p.value,c.rowid LIMIT 1
    """).fetchone()


def save_live_part(db, data, index, segments):
    from .store import now
    cid = data['id']
    with db:
        db.execute('BEGIN IMMEDIATE')
        row = db.execute('SELECT data FROM captures WHERE id=?', (cid,)).fetchone()
        if not row:
            return
        current = json.loads(row[0])
        if current['status'] != 'uploading' or index not in current['receivedParts']:
            return
        db.execute('INSERT OR IGNORE INTO capture_live_transcripts VALUES(?,?,?,?)',
                   (cid, index, json.dumps(segments, ensure_ascii=False), time.time()))
        db.execute('INSERT INTO capture_events(space_id,capture_id,kind,part_index,created) VALUES(?,?,?,?,?)',
                   (data['spaceId'], cid, 'transcript_live', index, now()))


def transcribe_live_part(db, directory, model, decode_audio, row):
    cid, raw, index = row
    data = json.loads(raw)
    part = data['parts'][index]
    offset = sum(p['durationMs'] for p in data['parts'][:index]) / 1000
    segments = []
    try:
        path = directory / 'captures' / cid / f"part-{index:04d}.{part.get('extension','m4a')}"
        if hashlib.sha256(path.read_bytes()).hexdigest() != part['sha256']:
            raise ValueError('Audio checksum mismatch')
        samples = decode_audio(str(path), sampling_rate=16000)
        utterances, _ = model.transcribe(samples, beam_size=1, vad_filter=True, condition_on_previous_text=False)
        segments = [
            {'start': offset+s.start, 'end': offset+s.end, 'text': s.text.strip(), 'speaker': None}
            for s in utterances if s.text.strip()
        ]
    except Exception:
        # Leave the original slice available for the final full-recording pass.
        log.exception('Live transcription failed for %s part %s', cid, index)
    save_live_part(db, data, index, segments)


def main():
    p=argparse.ArgumentParser();p.add_argument('--data-dir',type=Path,required=True);p.add_argument('--model',required=True)
    p.add_argument('--disable-live',action='store_true',help='Delegate provisional captions to the independent streaming worker')
    p.add_argument('--speaker-threshold',type=float,default=0.7,help='Clustering distance threshold; higher merges more speaker clusters')
    p.add_argument('--speaker-window-shift',type=float,default=0.5,help='Segmentation stride as a fraction of its window (0 < value <= 1)')
    p.add_argument('--live-model',help='Optional smaller model used only for provisional live transcripts');p.add_argument('--segmentation');p.add_argument('--embedding');p.add_argument('--device',default='cuda');args=p.parse_args()
    if not 0 < args.speaker_window_shift <= 1:p.error('speaker-window-shift must be in (0,1]')
    if not 0 <= args.speaker_threshold <= 1:p.error('speaker-threshold must be in [0,1]')
    logging.basicConfig(level=logging.INFO)
    lock=(args.data_dir/'asr-worker.lock').open('w');fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
    db=sqlite3.connect(args.data_dir/'autominutes.sqlite3',timeout=30)
    db.execute('PRAGMA journal_mode=WAL');db.execute('PRAGMA secure_delete=ON');initialize(db)
    db.execute("DELETE FROM capture_transcripts WHERE status='running'");db.commit()
    from faster_whisper import WhisperModel
    from faster_whisper.audio import decode_audio
    import numpy as np
    model=WhisperModel(args.model,device=args.device,compute_type='float16' if args.device=='cuda' else 'int8',cpu_threads=4,num_workers=1)
    live_model=WhisperModel(args.live_model,device=args.device,compute_type='float16' if args.device=='cuda' else 'int8',cpu_threads=4,num_workers=1) if args.live_model else model
    diarizer=None
    if args.segmentation and args.embedding:
        import sherpa_onnx as sherpa
        config=sherpa.OfflineSpeakerDiarizationConfig(
            segmentation=sherpa.OfflineSpeakerSegmentationModelConfig(
                pyannote=sherpa.OfflineSpeakerSegmentationPyannoteModelConfig(model=args.segmentation,window_shift_ratio=args.speaker_window_shift),num_threads=4),
            embedding=sherpa.SpeakerEmbeddingExtractorConfig(model=args.embedding,num_threads=4),
            clustering=sherpa.FastClusteringConfig(num_clusters=-1,threshold=args.speaker_threshold),min_duration_on=0.3,min_duration_off=0.5)
        if not config.validate():raise RuntimeError('Invalid speaker model configuration')
        diarizer=sherpa.OfflineSpeakerDiarization(config)
    log.info('ASR models ready')
    live_streak = 0
    while True:
        row=db.execute("SELECT c.id,c.data FROM captures c LEFT JOIN capture_transcripts t ON t.capture_id=c.id WHERE json_extract(c.data,'$.status')='received' AND t.capture_id IS NULL ORDER BY c.rowid LIMIT 1").fetchone()
        live = queued_live_part(db) if not args.disable_live and (live_streak < 8 or not row) else None
        if live:
            transcribe_live_part(db, args.data_dir, live_model, decode_audio, live)
            live_streak += 1
            continue
        if not row:
            time.sleep(0.5)
            continue
        live_streak = 0
        cid,data=row[0],json.loads(row[1]);started=time.monotonic()
        with db:db.execute("INSERT OR IGNORE INTO capture_transcripts(capture_id,status,updated) VALUES(?,'running',?)",(cid,time.time()))
        try:
            stages={};phase=time.monotonic()
            chunks=[]
            for part in data['parts']:
                path=args.data_dir/'captures'/cid/f"part-{part['index']:04d}.{part.get('extension','m4a')}"
                if hashlib.sha256(path.read_bytes()).hexdigest()!=part['sha256']:raise ValueError('Audio checksum mismatch')
                chunks.append(decode_audio(str(path),sampling_rate=16000))
            samples=np.concatenate(chunks);del chunks
            stages['decode']=round(time.monotonic()-phase,3);phase=time.monotonic()
            log.info('Transcribing %s: %.1fs audio; decode %.2fs',cid,len(samples)/16000,stages['decode'])
            utterances,info=model.transcribe(samples,beam_size=5,vad_filter=True,word_timestamps=True,condition_on_previous_text=False)
            # Word-level timing lets speaker changes split text without repeating the sentence.
            words=[]
            for s in utterances:
                if s.words:words.extend({'start':w.start,'end':w.end,'text':w.word} for w in s.words)
                else:words.append({'start':s.start,'end':s.end,'text':s.text})
            stages['asr']=round(time.monotonic()-phase,3);phase=time.monotonic()
            log.info('Recognized %s in %.2fs; starting speaker analysis',cid,stages['asr'])
            speaker_error=None;turns=[]
            if diarizer:
                try:turns=[{'start':r.start,'end':r.end,'speaker':r.speaker} for r in diarizer.process(samples).sort_by_start_time()]
                except Exception:
                    log.exception('Speaker separation failed for %s',cid);speaker_error='说话人区分失败，已保留转写文字。'
            stages['speakers']=round(time.monotonic()-phase,3)
            assign_speakers(words,turns)
            segments=[]
            for w in words:
                if segments and segments[-1]['speaker']==w['speaker'] and w['start']-segments[-1]['end']<1.5 and w['end']-segments[-1]['start']<20:
                    segments[-1]['text']+=w['text'];segments[-1]['end']=w['end']
                else:segments.append(dict(w))
            result={'model':'faster-whisper/large-v3-turbo','language':info.language,'duration':len(samples)/16000,
                    'processingSeconds':round(time.monotonic()-started,2),'segments':segments,
                    'text':'\n'.join(s['text'].strip() for s in segments),'speakerCount':len({s['speaker'] for s in segments if s.get('speaker')}),
                    'processingStages':stages,'speakerClusteringThreshold':args.speaker_threshold if diarizer else None,
                    'speakerWindowShift':args.speaker_window_shift if diarizer else None,
                    'speakerStatus':'failed' if speaker_error else 'ready' if diarizer else 'disabled','speakerError':speaker_error,
                    'speakerModel':'sherpa-onnx/pyannote-segmentation-3.0 + 3D-Speaker ERes2Net' if diarizer else None}
            finish(db,cid,'ready',result);log.info('Transcribed %s: %.1fs audio in %.1fs; stages=%s',cid,result['duration'],result['processingSeconds'],stages)
        except Exception:
            log.exception('Transcription failed for %s',cid)
            finish(db,cid,'failed',error='转写失败，请重试；原始音频已保留。')

if __name__=='__main__':main()
