"""Paced playback probe for GrayPipe. Do not print input, URLs or exception messages."""
import io
import json
import re
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from threading import Event
from urllib.error import HTTPError
from urllib.parse import urljoin, urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

config = json.load(sys.stdin)
try:
    import av
except ImportError:
    print("Install PyAV in the active Python environment", flush=True)
    sys.exit(2)

limit = config["seconds"]
stop = Event()


def validate(url):
    parts = urlsplit(url)
    if (parts.scheme != "https" or not (parts.hostname or "").endswith(".googlevideo.com")
            or parts.port not in (443, None) or parts.username is not None):
        raise ValueError()


class Redirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        validate(newurl)
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def fetch(url, maximum=8_000_000, start=None):
    validate(url)
    if stop.is_set():
        raise InterruptedError()
    headers = {"User-Agent": config["agent"], "Accept-Encoding": "identity"}
    if start is not None:
        headers["Range"] = f"bytes={start}-{start + maximum - 1}"
    with build_opener(Redirect()).open(Request(url, headers=headers), timeout=15) as response:
        data = response.read(maximum + 1)
        if not data or len(data) > maximum:
            raise ValueError()
        if start is None:
            return data
        match = re.fullmatch(r"bytes (\d+)-(\d+)/(\d+)", response.headers.get("Content-Range", ""))
        if response.status != 206 or not match:
            raise ValueError()
        first, last, total = map(int, match.groups())
        if first != start or last != first + len(data) - 1 or last != min(total, first + maximum) - 1:
            raise ValueError()
        return data, total


class Remote(io.RawIOBase):
    """Read the same maximum range size as Android, retaining only one block."""
    block = 1024 * 1024

    def __init__(self, url):
        self.url = url
        self.pos = self.start = 0
        self.data, self.length = fetch(url, self.block, 0)

    def seekable(self):
        return True

    def readable(self):
        return True

    def tell(self):
        return self.pos

    def seek(self, offset, whence=0):
        self.pos = (0, self.pos, self.length)[whence] + offset
        if self.pos < 0:
            raise ValueError()
        return self.pos

    def read(self, size=-1):
        if self.pos >= self.length:
            return b""
        if not self.start <= self.pos < self.start + len(self.data):
            self.start = self.pos // self.block * self.block
            self.data, total = fetch(self.url, self.block, self.start)
            if total != self.length:
                raise ValueError()
        offset = self.pos - self.start
        data = self.data[offset:offset + size] if size >= 0 else self.data[offset:]
        self.pos += len(data)
        return data


def pace(start, pts):
    if stop.wait(max(0, start + pts - time.monotonic())):
        raise InterruptedError()


def direct(kind, url):
    with av.open(Remote(url), options={"protocol_whitelist": "pipe"}) as media:
        streams = [s for s in media.streams if kind in (s.type, "combined")]
        duration = media.duration / av.time_base
        target = min(limit, duration - 0.5)
        clock = time.monotonic()
        progress = {}
        for frame in media.decode(*streams):
            if frame.time is None:
                continue
            key = "audio" if isinstance(frame, av.AudioFrame) else "video"
            progress[key] = frame.time
            pace(clock, min(frame.time, limit))
            if len(progress) == len(streams) and min(progress.values()) >= target:
                break
        else:
            raise EOFError()
        print(kind, "decoded", round(min(progress.values()), 2), "seconds", flush=True)
        for point in (duration / 2, max(0, duration - 12), min(15, duration / 4)):
            media.seek(int(point * av.time_base), backward=True)
            found = set()
            for frame in media.decode(*streams):
                if frame.time is not None and point <= frame.time < point + 2:
                    found.add("audio" if isinstance(frame, av.AudioFrame) else "video")
                if found == set(progress):
                    break
            else:
                raise EOFError()
        print(kind, "seeks OK", flush=True)
        return set(progress)


def playlist(url):
    lines = fetch(url, 4_000_000).decode().splitlines()
    if not lines or lines[0] != "#EXTM3U":
        raise ValueError()
    return lines


def attributes(line):
    return {k: v.strip('"') for k, v in re.findall(r'([A-Z0-9-]+)=("[^"]*"|[^,]*)', line)}


def variants(url):
    lines = playlist(url)
    options, audio = [], []
    for i, line in enumerate(lines):
        if line.startswith("#EXT-X-MEDIA:") and attributes(line).get("TYPE") == "AUDIO":
            audio.append(attributes(line))
        if line.startswith("#EXT-X-STREAM-INF:"):
            attrs = attributes(line)
            if "RESOLUTION" in attrs:
                height = int(attrs["RESOLUTION"].split("x")[1])
                if height <= 1080:
                    options.append((height, attrs, lines[i + 1]))
    height, attrs, video = max(options, key=lambda v: v[0])
    print("HLS", height, "p", flush=True)
    tracks = [("video", urljoin(url, video))]
    group = [a for a in audio if a.get("GROUP-ID") == attrs.get("AUDIO") and "URI" in a]
    if group:
        selected = max(group, key=lambda a: a.get("DEFAULT") == "YES")
        tracks.append(("audio", urljoin(url, selected["URI"])))
    return tracks


def segments(url):
    lines = playlist(url)
    seq = 0
    init = None
    chunks = []
    for i, line in enumerate(lines):
        if line.startswith("#EXT-X-MEDIA-SEQUENCE:"):
            seq = int(line.split(":")[1])
        if line.startswith("#EXT-X-MAP:"):
            init = urljoin(url, attributes(line)["URI"])
        if line.startswith("#EXTINF:"):
            chunks.append((seq, float(line[8:].split(",")[0]), urljoin(url, lines[i + 1]), init))
            seq += 1
    return chunks, "#EXT-X-ENDLIST" not in lines


def hls(kind, url):
    chunks, live = segments(url)
    if not chunks or (config["live"] and not live):
        raise ValueError()
    init_url, init = None, b""

    def decode(chunk):
        nonlocal init_url, init
        _, _, uri, mapping = chunk
        if mapping != init_url:
            init_url, init = mapping, fetch(mapping) if mapping else b""
        with av.open(io.BytesIO(init + fetch(uri)), options={"protocol_whitelist": "pipe"}) as media:
            seen = {"audio" if isinstance(f, av.AudioFrame) else "video" for f in media.decode()}
        if kind not in seen:
            raise EOFError()
        return seen

    pending = chunks[-3:] if live else chunks
    elapsed, start = 0, time.monotonic()
    seen = set()
    while elapsed < limit:
        for chunk in pending:
            pace(start, elapsed)
            seen.update(decode(chunk))
            elapsed += chunk[1]
            if elapsed >= limit:
                break
        if not live or elapsed >= limit:
            break
        last = pending[-1][0]
        pace(start, elapsed)
        pending = [c for c in segments(url)[0] if c[0] > last]
        if not pending or pending[0][0] != last + 1:
            raise EOFError()
    pace(start, min(limit, elapsed))
    print(kind, "decoded HLS", round(elapsed, 2), "seconds", flush=True)
    if not live:
        for chunk in (chunks[len(chunks) // 2], chunks[-1], chunks[0]):
            decode(chunk)
        print(kind, "seek segments OK", flush=True)
    return seen


def run(track):
    try:
        return (hls if "manifest" in config else direct)(*track)
    except Exception as error:
        stop.set()
        print(track[0], "failed", type(error).__name__, getattr(error, "code", ""), flush=True)
        raise


try:
    tracks = variants(config["manifest"]) if "manifest" in config else [
        (key, config[key]) for key in ("video", "audio", "combined") if key in config]
    with ThreadPoolExecutor(2) as pool:
        jobs = [pool.submit(run, track) for track in tracks]
    for job in jobs:
        if isinstance(job.exception(), HTTPError) and job.exception().code == 429:
            sys.exit(29)
    if set().union(*(job.result() for job in jobs)) != {"video", "audio"}:
        raise EOFError()
    print("PASS", flush=True)
except Exception as error:
    print("FAIL", type(error).__name__, getattr(error, "code", ""), flush=True)
    sys.exit(29 if getattr(error, "code", None) == 429 else 1)
