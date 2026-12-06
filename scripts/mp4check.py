#!/usr/bin/env python3
"""Checks that a file is a finished, playable MP4 with H.264 video.

    python3 mp4check.py FILE      prints "ok <seconds> <width>x<height>" or "bad <why>", exits 1 if bad

Reads the boxes itself (standard library only): a file cut off mid-recording has no moov box and fails.
"""
import struct, sys

def boxes(data, start, end):
    i = start
    while i + 8 <= end:
        size, kind = struct.unpack(">I4s", data[i:i + 8])
        head = 8
        if size == 1:
            size = struct.unpack(">Q", data[i + 8:i + 16])[0]; head = 16
        elif size == 0:
            size = end - i
        if size < head or i + size > end:
            return
        yield kind.decode("latin1"), i + head, i + size
        i += size

def find(data, start, end, path):
    for kind, s, e in boxes(data, start, end):
        if kind == path[0]:
            if len(path) == 1:
                return s, e
            r = find(data, s, e, path[1:])
            if r:
                return r
    return None

def main(path):
    data = open(path, "rb").read()
    top = {k: (s, e) for k, s, e in boxes(data, 0, len(data))}
    for need in ("ftyp", "moov", "mdat"):
        if need not in top:
            return "bad no %s box" % need
    ms, me = top["moov"]
    mvhd = find(data, ms, me, ["mvhd"])
    if not mvhd:
        return "bad no mvhd"
    s = mvhd[0]
    if data[s] == 1:
        scale, dur = struct.unpack(">IQ", data[s + 20:s + 32])
    else:
        scale, dur = struct.unpack(">II", data[s + 12:s + 20])
    secs = dur / scale if scale else 0
    if b"avc1" not in data[ms:me]:
        return "bad not H.264"
    tkhd = find(data, ms, me, ["trak", "tkhd"])
    w = h = 0
    if tkhd:
        s, e = tkhd
        w, h = struct.unpack(">II", data[e - 8:e])
        w >>= 16; h >>= 16
    if top["mdat"][1] - top["mdat"][0] < 1000:
        return "bad mdat nearly empty"
    return "ok %.1f %dx%d" % (secs, w, h)

if __name__ == "__main__":
    r = main(sys.argv[1])
    print(r)
    sys.exit(0 if r.startswith("ok") else 1)
