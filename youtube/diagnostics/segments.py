"""Verify that each SABR fragment can actually be decoded with its initialization data."""
import io
import sys

try:
    import av
except ImportError:
    sys.exit("PyAV required")


def verify(kind):
    init = b""
    chunks = 0
    frames = 0
    while header := sys.stdin.buffer.read(4):
        length = int.from_bytes(header, "big", signed=True)
        if len(header) != 4 or not 0 < abs(length) <= 32 * 1024 * 1024:
            raise ValueError()
        data = sys.stdin.buffer.read(abs(length))
        if len(data) != abs(length):
            raise EOFError()
        if length < 0:
            init = data
            continue
        with av.open(io.BytesIO(init + data), options={"protocol_whitelist": "pipe"}) as media:
            count = sum(1 for frame in media.decode() if isinstance(
                frame, av.VideoFrame if kind == "video" else av.AudioFrame))
            if not count:
                raise EOFError()
            frames += count
            chunks += 1
    if not chunks:
        raise EOFError()
    print(kind, "decoded", chunks, "segments,", frames, "frames", flush=True)


try:
    verify(sys.argv[1])
except Exception as failure:
    print(sys.argv[1], "decode error", type(failure).__name__, flush=True)
    sys.exit(1)
