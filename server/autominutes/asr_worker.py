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
                from .store import now
                value=json.loads(row[0])
                db.execute('INSERT INTO capture_events(space_id,capture_id,kind,part_index,created) VALUES(?,?,?,?,?)',(value['spaceId'],cid,'transcribed',None,now()))
        else:db.execute('DELETE FROM capture_transcripts WHERE capture_id=?',(cid,))
        db.commit()
    except BaseException:db.rollback();raise


def main():
    p=argparse.ArgumentParser();p.add_argument('--data-dir',type=Path,required=True);p.add_argument('--model',required=True)
    p.add_argument('--segmentation');p.add_argument('--embedding');p.add_argument('--device',default='cuda');args=p.parse_args()
    logging.basicConfig(level=logging.INFO)
    lock=(args.data_dir/'asr-worker.lock').open('w');fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
    db=sqlite3.connect(args.data_dir/'autominutes.sqlite3',timeout=30)
    db.execute('PRAGMA journal_mode=WAL');db.execute('PRAGMA secure_delete=ON');initialize(db)
    db.execute("DELETE FROM capture_transcripts WHERE status='running'");db.commit()
    from faster_whisper import WhisperModel
    from faster_whisper.audio import decode_audio
    import numpy as np
    model=WhisperModel(args.model,device=args.device,compute_type='float16' if args.device=='cuda' else 'int8',cpu_threads=4,num_workers=1)
    diarizer=None
    if args.segmentation and args.embedding:
        import sherpa_onnx as sherpa
        config=sherpa.OfflineSpeakerDiarizationConfig(
            segmentation=sherpa.OfflineSpeakerSegmentationModelConfig(
                pyannote=sherpa.OfflineSpeakerSegmentationPyannoteModelConfig(model=args.segmentation),num_threads=4),
            embedding=sherpa.SpeakerEmbeddingExtractorConfig(model=args.embedding,num_threads=4),
            clustering=sherpa.FastClusteringConfig(num_clusters=-1,threshold=0.5),min_duration_on=0.3,min_duration_off=0.5)
        if not config.validate():raise RuntimeError('Invalid speaker model configuration')
        diarizer=sherpa.OfflineSpeakerDiarization(config)
    log.info('ASR models ready')
    while True:
        row=db.execute("SELECT c.id,c.data FROM captures c LEFT JOIN capture_transcripts t ON t.capture_id=c.id WHERE json_extract(c.data,'$.status')='received' AND t.capture_id IS NULL ORDER BY c.rowid LIMIT 1").fetchone()
        if not row:time.sleep(3);continue
        cid,data=row[0],json.loads(row[1]);started=time.monotonic()
        with db:db.execute("INSERT OR IGNORE INTO capture_transcripts(capture_id,status,updated) VALUES(?,'running',?)",(cid,time.time()))
        try:
            chunks=[]
            for part in data['parts']:
                path=args.data_dir/'captures'/cid/f"part-{part['index']:04d}.{part.get('extension','m4a')}"
                if hashlib.sha256(path.read_bytes()).hexdigest()!=part['sha256']:raise ValueError('Audio checksum mismatch')
                chunks.append(decode_audio(str(path),sampling_rate=16000))
            samples=np.concatenate(chunks);del chunks
            utterances,info=model.transcribe(samples,beam_size=5,vad_filter=True,word_timestamps=True,condition_on_previous_text=False)
            # Word-level timing lets speaker changes split text without repeating the sentence.
            words=[]
            for s in utterances:
                if s.words:words.extend({'start':w.start,'end':w.end,'text':w.word} for w in s.words)
                else:words.append({'start':s.start,'end':s.end,'text':s.text})
            speaker_error=None;turns=[]
            if diarizer:
                try:turns=[{'start':r.start,'end':r.end,'speaker':r.speaker} for r in diarizer.process(samples).sort_by_start_time()]
                except Exception:
                    log.exception('Speaker separation failed for %s',cid);speaker_error='说话人区分失败，已保留转写文字。'
            assign_speakers(words,turns)
            segments=[]
            for w in words:
                if segments and segments[-1]['speaker']==w['speaker'] and w['start']-segments[-1]['end']<1.5 and w['end']-segments[-1]['start']<20:
                    segments[-1]['text']+=w['text'];segments[-1]['end']=w['end']
                else:segments.append(dict(w))
            result={'model':'faster-whisper/large-v3-turbo','language':info.language,'duration':len(samples)/16000,
                    'processingSeconds':round(time.monotonic()-started,2),'segments':segments,
                    'text':'\n'.join(s['text'].strip() for s in segments),'speakerCount':len({t['speaker'] for t in turns}),
                    'speakerStatus':'failed' if speaker_error else 'ready' if diarizer else 'disabled','speakerError':speaker_error,
                    'speakerModel':'sherpa-onnx/pyannote-segmentation-3.0 + 3D-Speaker ERes2Net' if diarizer else None}
            finish(db,cid,'ready',result);log.info('Transcribed %s: %.1fs audio in %.1fs',cid,result['duration'],result['processingSeconds'])
        except Exception:
            log.exception('Transcription failed for %s',cid)
            finish(db,cid,'failed',error='转写失败，请重试；原始音频已保留。')

if __name__=='__main__':main()
