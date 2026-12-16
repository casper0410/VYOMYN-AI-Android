#!/usr/bin/env python3
"""Generate and read a synthetic native 120 fps/VFR A/V qualification fixture."""
import argparse
from array import array
from fractions import Fraction
import hashlib
import json
from pathlib import Path
import subprocess
import sys

MARKER = Fraction(47, 20)  # Protected kill anchor.
MARKERS = (Fraction(1, 20), MARKER, Fraction(69, 20))


def probe(path, selector, section, fields):
    output = subprocess.check_output([
        "ffprobe", "-v", "error", "-select_streams", selector,
        f"-show_{section}", "-show_entries", fields, "-of", "json", str(path)
    ])
    return json.loads(output)[section]


def ticks(seconds):
    return round(Fraction(str(seconds)) * 1_000_000) * 6


def generate(directory):
    directory.mkdir(parents=True, exist_ok=True)
    source = directory / "ghost-v1-120fps-vfr.mp4"
    evidence = directory / "ghost-v1-qualification.json"
    if source.exists() or evidence.exists():
        raise SystemExit("Use a new fixture directory.")
    subprocess.run([
        "ffmpeg", "-nostdin", "-v", "error", "-n",
        "-f", "lavfi", "-i", "color=black:s=320x180:r=120:d=5",
        "-f", "lavfi", "-i",
        "aevalsrc=0.55*sin(2*PI*1000*t)*(between(t\\,0.05\\,0.1)+between(t\\,2.35\\,2.441666667)+between(t\\,3.45\\,3.541666667)):s=48000:d=5",
        "-vf", "drawbox=x=10:y=15:w=65:h=18:c=blue:t=fill,"
               "drawbox=c=white:t=fill:enable='between(t,0.05,0.1)+between(t,2.35,2.441666667)+between(t,3.45,3.541666667)',select='not(eq(mod(n,19),5))'",
        "-c:v", "libx264", "-pix_fmt", "yuv420p", "-bf", "0", "-fps_mode", "vfr",
        "-video_track_timescale", "120000", "-c:a", "aac", "-ar", "48000", "-ac", "2", str(source)
    ], check=True)
    frames = probe(source, "v:0", "frames", "frame=best_effort_timestamp_time")
    times = [ticks(frame["best_effort_timestamp_time"]) for frame in frames]
    if len(set(b - a for a, b in zip(times, times[1:]))) < 2:
        raise RuntimeError("Source is not VFR")
    marker = times.index(ticks(MARKER))
    with source.open("rb") as stream:
        sha = hashlib.file_digest(stream, "sha256").hexdigest()
    evidence.write_text(json.dumps({
        "schema": "ghost.v1.qualification/1",
        "sourceSha256": sha,
        "mode": "SND",
        "owned": [{"startTick": times[0], "endExclusiveTick": times[-1]}],
        "kills": [{"id": "synthetic-flash-and-tone", "tick": times[marker],
                   "protectStart": times[marker-1], "protectEndExclusive": times[marker+11]}],
    }, indent=2) + "\n")
    print(f"{source}\n{evidence}")
    print(f"{len(frames)} source frames, actual VFR PTS, flash/tone at {float(MARKER):.3f} s")


def check(path):
    video, = probe(path, "v:0", "streams", "stream=width,height")
    audio, = probe(path, "a:0", "streams", "stream=sample_rate,channels")
    frames = probe(path, "v:0", "frames", "frame=best_effort_timestamp_time")
    times = [Fraction(frame["best_effort_timestamp_time"]) for frame in frames]
    if (video["width"], video["height"]) != (320, 180):
        raise ValueError(f"Unexpected display raster: {video}")
    if (audio["sample_rate"], audio["channels"]) != ("48000", 2):
        raise ValueError(f"Expected 48 kHz stereo: {audio}")
    if not times or any(abs(pts - Fraction(i, 60)) > Fraction(2, 1_000_000) for i, pts in enumerate(times)):
        raise ValueError("Output video presentations differ from the 60 Hz grid")
    if not 213 <= len(frames) <= 214:
        raise ValueError(f"Unexpected frame count for the protected 3.55 s fixture: {len(frames)}")
    gray = subprocess.check_output([
        "ffmpeg", "-v", "error", "-i", str(path), "-an", "-vf", "scale=8:8,format=gray",
        "-fps_mode", "passthrough", "-f", "rawvideo", "pipe:1"
    ])
    flashes = [i for i in range(len(frames)) if sum(gray[i * 64:(i + 1) * 64]) > 64 * 210]
    if not flashes:
        raise ValueError("Decoded montage lost the protected visual flash")
    pcm = array("h")
    pcm.frombytes(subprocess.check_output([
        "ffmpeg", "-v", "error", "-i", str(path), "-vn", "-ac", "2", "-ar", "48000", "-f", "s16le", "pipe:1"
    ]))
    if sys.byteorder != "little":
        pcm.byteswap()
    audible = [i // 2 for i in range(0, len(pcm), 2) if max(abs(pcm[i]), abs(pcm[i + 1])) >= 1300]
    if not audible:
        raise ValueError("Decoded montage lost the stereo tones")
    def groups(indices, gap):
        starts, ends = [indices[0]], []
        for a, b in zip(indices, indices[1:]):
            if b - a > gap:
                ends.append(a)
                starts.append(b)
        return list(zip(starts, ends + [indices[-1]]))
    visual = groups(flashes, 2)
    sonic = groups(audible, 960)
    if len(visual) != len(MARKERS) or len(sonic) != len(MARKERS):
        raise ValueError(f"Expected three independent marker groups: video={visual}, audio={sonic}")
    logical_samples = len(frames) * 800
    decoded_samples = len(pcm) // 2
    if not logical_samples <= decoded_samples < logical_samples + 1024:
        raise ValueError(f"Unexpected decoded length: {decoded_samples}/{logical_samples}")
    # ffprobe prints timestamps to six decimal places. The 60 Hz cadence has
    # already been independently verified above, so use the exact frame grid
    # for marker boundary comparisons, without expanding the one-frame limit.
    for index, ((v0, v1), (a0, a1), expected) in enumerate(zip(visual, sonic, MARKERS)):
        flash, pulse = Fraction(v0, 60), Fraction(a0, 48000)
        if abs(pulse - flash) > Fraction(1, 60) or abs(flash - expected) > Fraction(1, 60):
            raise ValueError(f"Marker {index+1} mismatch: flash={float(flash):.6f}s tone={float(pulse):.6f}s")
        if abs(Fraction(a1, 48000) - Fraction(v1, 60)) > Fraction(1, 30):
            raise ValueError(f"Marker {index+1} tail mismatch")
        print(f"marker={index+1} flash={float(flash):.6f}s tone={float(pulse):.6f}s delta={float(pulse-flash)*1000:+.2f}ms")
    print(f"{len(frames)} video frames, {decoded_samples}/{logical_samples} decoded/logical stereo frames")



if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_subparsers(dest="mode", required=True)
    modes.add_parser("make").add_argument("path", type=Path)
    modes.add_parser("check").add_argument("path", type=Path)
    args = parser.parse_args()
    (generate if args.mode == "make" else check)(args.path)
