import pytest

from autominutes.funasr_stream import StreamingSession


class FakeModel:
    def generate(self, **kw):
        cache = kw['cache']
        cache['calls'] = cache.get('calls', 0) + 1
        return [{'text': f"{cache['calls']}:{'tail' if kw['is_final'] else 'partial'}"}]


def test_cache_survives_upload_boundaries_and_is_isolated_per_recording():
    model = FakeModel()
    a, b = StreamingSession(model), StreamingSession(model)
    assert a.feed([0] * 9600)[0]['text'] == '1:partial'
    assert b.feed([0] * 9600)[0]['text'] == '1:partial'
    assert a.feed([0] * 4800, final=True)[0]['text'] == '2:tail'
    assert a.segments[-1]['end'] == .9
    assert b.samples_seen == 9600
    with pytest.raises(ValueError, match='finished'):
        a.feed([])


def test_silent_updates_keep_time_without_made_up_text():
    class QuietModel:
        def generate(self, **kw):
            return [{'text': ''}]
    session = StreamingSession(QuietModel())
    assert session.feed([0] * 16000, final=True) == []
    assert session.samples_seen == 16000
    assert session.segments == []


def test_snapshot_is_compatible_private_and_cannot_resurrect_final_or_deleted():
    import json
    import sqlite3
    from autominutes.capture_transcripts import initialize, for_capture
    from autominutes.funasr_worker import save_snapshot
    from autominutes.asr_worker import finish
    db = sqlite3.connect(':memory:')
    db.executescript('''CREATE TABLE captures(id TEXT PRIMARY KEY,data TEXT);
        CREATE TABLE capture_events(space_id TEXT,capture_id TEXT,kind TEXT,part_index INTEGER,created TEXT);''')
    initialize(db)
    data = dict(id='one', spaceId='group', status='uploading', liveTranscript=True)
    db.execute('INSERT INTO captures VALUES(?,?)', ('one', json.dumps(data)))
    db.commit()
    session = StreamingSession(FakeModel())
    session.feed([0] * 9600)
    assert save_snapshot(db, 'one', session, 1)
    live = for_capture(db, data)
    assert live['status'] == 'live'
    assert live['segments'][0]['text'] == '1:partial'
    assert for_capture(db, data, live['updatedAt'])['unchanged']
    assert not save_snapshot(db, 'one', session, 0)  # restart cannot regress checkpoint
    data['status'] = 'received'
    db.execute('UPDATE captures SET data=?', (json.dumps(data),))
    db.execute("INSERT INTO capture_transcripts(capture_id,status) VALUES('one','running')")
    db.commit()
    finish(db, 'one', 'ready', {'segments': [], 'text': 'final'})
    assert not save_snapshot(db, 'one', session, 2)
    assert db.execute('SELECT count(*) FROM capture_stream_state').fetchone()[0] == 0
    assert for_capture(db, data)['text'] == 'final'
    data['status'] = 'deleted'
    db.execute('UPDATE captures SET data=?', (json.dumps(data),))
    db.commit()
    assert not save_snapshot(db, 'one', session, 2)


def test_sensevoice_replaces_partial_and_flushes_tail_without_duplicates():
    import numpy as np
    from autominutes.funasr_stream import SenseVoiceSession
    class Model:
        def generate(self, **kw):
            return [{'text': 'hello world' if len(kw['input']) > 16000 else 'hello'}]
    session = SenseVoiceSession(Model(), vad=lambda x: [{'start': 0, 'end': len(x)}], clean=str)
    session.feed(np.zeros(16000, dtype=np.float32))
    assert [s['text'] for s in session.segments] == ['hello']
    session.feed(np.zeros(16000, dtype=np.float32))
    assert [s['text'] for s in session.segments] == ['hello world']
    assert session.committed == []
    session.feed(np.empty(0, dtype=np.float32), final=True)
    assert [s['text'] for s in session.committed] == ['hello world']
    assert session.segments[-1]['end'] == 2
    with pytest.raises(ValueError):
        session.feed([])


def test_sensevoice_keeps_sessions_separate_and_bounds_silence_buffer():
    import numpy as np
    from autominutes.funasr_stream import SenseVoiceSession
    class Model:
        def generate(self, **kw):
            raise AssertionError('Silence should not reach ASR')
    a = SenseVoiceSession(Model(), vad=lambda _: [], clean=str)
    b = SenseVoiceSession(Model(), vad=lambda _: [], clean=str)
    a.feed(np.zeros(16000 * 65, dtype=np.float32))
    assert len(a.buffer) == 16000
    assert a.offset == 16000 * 64
    assert len(b.buffer) == 0
    assert a.segments == []
