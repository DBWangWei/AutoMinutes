"""Derived, seekable playback audio. Originals remain immutable and downloadable."""
import fcntl
import hashlib
import os
import tempfile
from fractions import Fraction


def continuous_audio(directory, parts):
    import av
    # Versioned so a future encoding fix does not reuse an old derived artifact.
    target = directory / 'playback-v1.m4a'
    with (directory / '.playback.lock').open('a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        if target.is_file():
            return target
        fd, name = tempfile.mkstemp(dir=directory, suffix='.m4a')
        os.close(fd)
        try:
            with av.open(name, 'w', format='mp4', options={'movflags': '+faststart'}) as output:
                stream = output.add_stream('aac', rate=24000)
                stream.layout = 'mono'
                stream.bit_rate = 64000
                position = 0
                def write(frame):
                    nonlocal position
                    frame.pts = position
                    frame.time_base = Fraction(1, 24000)
                    position += frame.samples
                    for packet in stream.encode(frame):
                        output.mux(packet)
                for part in parts:
                    path = directory / f"part-{part['index']:04d}.{part.get('extension', 'm4a')}"
                    with path.open('rb') as source:
                        if hashlib.file_digest(source, 'sha256').hexdigest() != part['sha256']:
                            raise ValueError('Audio checksum mismatch')
                    resampler = av.AudioResampler(format='fltp', layout='mono', rate=24000)
                    with av.open(str(path)) as source:
                        for frame in source.decode(audio=0):
                            frame.pts = None
                            for converted in resampler.resample(frame):
                                write(converted)
                        for converted in resampler.resample(None):
                            write(converted)
                if not position:
                    raise ValueError('No playable audio')
                for packet in stream.encode(None):
                    output.mux(packet)
            os.replace(name, target)
            return target
        finally:
            if os.path.exists(name):
                os.unlink(name)
