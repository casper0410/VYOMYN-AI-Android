#!/usr/bin/env python3
"""1080p moving texture with known source motion. NOT a CODM accuracy fixture."""
import random
import subprocess
import sys
from pathlib import Path

out = Path(sys.argv[1])
out.mkdir(parents=True, exist_ok=True)
rng = random.Random(611)
w, h = 2304, 1080
pixels = bytearray([40]) * (w*h)
for _ in range(3500):
    x, y = rng.randrange(w-32), rng.randrange(h-32)
    rw, rh = rng.randrange(8, 30), rng.randrange(8, 30)
    value = rng.randrange(80, 240)
    for j in range(y, y+rh):
        pixels[j*w+x:j*w+x+rw] = bytes([value])*rw
pgm = out / "motion-texture.pgm"
pgm.write_bytes(f"P5\n{w} {h}\n255\n".encode() + pixels)
tmp = out / "motion-vui.mp4"
target = out / "motion-1080.mp4"
tags = ["-colorspace", "smpte170m", "-color_primaries", "smpte170m",
        "-color_trc", "smpte170m", "-color_range", "tv"]
try:
    subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-y", "-loop", "1", "-framerate", "60",
        "-i", str(pgm), "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=5",
        "-vf", "crop=1920:1080:x='16*(12-abs(mod(n,24)-12))':y=0,format=yuv420p",
        "-t", "5", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "17", "-bf", "0", "-g", "60",
        "-video_track_timescale", "120000", *tags, "-x264-params",
        "colorprim=smpte170m:transfer=smpte170m:colormatrix=smpte170m:range=tv",
        "-c:a", "aac", "-ar", "48000", "-ac", "2", "-movflags", "+write_colr", str(tmp)], check=True)
    subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-y", "-i", str(tmp), "-c", "copy",
                    *tags, "-movflags", "+write_colr", str(target)], check=True)
    assert bytes.fromhex("636f6c726e636c7800060006000600") in target.read_bytes()
finally:
    pgm.unlink(missing_ok=True)
    tmp.unlink(missing_ok=True)
