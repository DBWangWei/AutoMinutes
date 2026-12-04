"""FunASR streaming adapter. One cache per recording; never reset at upload boundaries.

The adapter accepts decoded 16 kHz mono PCM, not filenames (FunASR treats a
filename as a complete utterance). Its approximate intervals are caption delivery
intervals, not word alignment. The final diarized transcript remains authoritative.
"""
from dataclasses import dataclass, field


@dataclass
class StreamingSession:
    model: object
    chunk_frames: int = 10
    cache: dict = field(default_factory=dict)
    segments: list = field(default_factory=list)
    samples_seen: int = 0
    closed: bool = False
    last_text_end: float = 0.0

    def feed(self, samples, *, final=False):
        if self.closed:
            raise ValueError('Streaming session already finished')
        if getattr(samples, 'ndim', 1) != 1:
            raise ValueError('Expected mono PCM at 16 kHz')
        # Feed even silence: skipping it corrupts the acoustic timeline/cache.
        end = (self.samples_seen + len(samples)) / 16000
        result = self.model.generate(
            input=samples, cache=self.cache, is_final=final,
            chunk_size=[0, self.chunk_frames, 5],
            encoder_chunk_look_back=4, decoder_chunk_look_back=1,
            disable_pbar=True,
        )
        self.samples_seen += len(samples)
        added = []
        for item in result or []:
            text = item.get('text', '').strip()
            if text:
                segment = dict(start=self.last_text_end, end=end, text=text, speaker=None)
                self.segments.append(segment)
                added.append(segment)
                self.last_text_end = end
        self.closed = final
        return added


def load_model(path, device='cuda:0', ncpu=4):
    from funasr import AutoModel
    return AutoModel(model=str(path), device=device, disable_update=True,
                     disable_pbar=True, ncpu=ncpu)


class SenseVoiceSession:
    """Revise a short active utterance; freeze at a VAD endpoint or a 20s cap.

    SenseVoice is NOT a native streaming model. This bounded rolling adapter is
    designed for the existing multi-second upload packets. It keeps partial text
    in `segments` for old clients, replacing rather than appending revisions.
    """
    def __init__(self, model, vad=None, clean=None):
        import numpy as np
        if vad is None:
            from faster_whisper.vad import get_speech_timestamps, VadOptions
            options = VadOptions(threshold=.35, min_speech_duration_ms=200,
                                 min_silence_duration_ms=600, speech_pad_ms=200)
            vad = lambda audio: get_speech_timestamps(audio, options)
        if clean is None:
            from funasr.utils.postprocess_utils import rich_transcription_postprocess
            clean = rich_transcription_postprocess
        self.model, self.vad, self.clean = model, vad, clean
        self.buffer = np.empty(0, dtype=np.float32)
        self.offset = 0
        self.committed = []
        self.segments = []
        self.closed = False
        self.language = 'auto'

    def feed(self, samples, *, final=False):
        import numpy as np
        if self.closed:
            raise ValueError('Streaming session already finished')
        samples = np.asarray(samples, dtype=np.float32)
        if samples.ndim != 1:
            raise ValueError('Expected mono PCM at 16 kHz')
        self.buffer = np.concatenate((self.buffer, samples))
        before = self.segments
        pending = []
        # Bound repeated inference/memory, including a large imported packet.
        while len(self.buffer):
            size = min(len(self.buffer), 20 * 16000)
            window = self.buffer[:size]
            capped = size == 20 * 16000
            flush = capped or final
            spans = self.vad(window)
            consumed = 0
            pending = []
            for span in spans:
                start, end = span['start'], span['end']
                stable = flush or end < size - 400 * 16
                result = self.model.generate(input=window[start:end], cache={},
                                             language=self.language, use_itn=True, disable_pbar=True)
                raw = result[0].get('text', '') if result else ''
                text = self.clean(raw).strip()
                if self.language == 'auto' and end-start >= 40000 and sum(c.isalnum() for c in text) >= 12:
                    import re
                    tag = re.search(r'<\|(zh|en|yue|ja|ko)\|>', raw)
                    if tag:
                        self.language = tag[1]
                # A punctuation-only response is not a caption.
                if any(c.isalnum() for c in text):
                    segment = dict(start=(self.offset+start)/16000,
                                   end=(self.offset+end)/16000, text=text, speaker=None)
                    if stable:
                        self.committed.append(segment)
                    else:
                        pending.append(segment)
                if stable:
                    consumed = end
            if flush:
                consumed = size
            elif not spans:
                # Keep a short pre-roll to avoid clipping the next speech onset.
                consumed = max(0, size-16000)
            if consumed:
                self.buffer = self.buffer[consumed:]
                self.offset += consumed
            if not capped:
                break
        self.segments = self.committed + pending
        self.closed = final
        return self.segments if self.segments != before else []
