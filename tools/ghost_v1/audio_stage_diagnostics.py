#!/usr/bin/env python3
"""Measure the same synthetic tone independently across the actual native media stages."""
from array import array
import argparse
import json
from pathlib import Path
import subprocess
import sys

RATE = 48000
THRESHOLD = 1300 / 32768

def measure(path):
    raw = path.suffix == ".f32"
    pcm = array("f")
    pcm.frombytes(path.read_bytes() if raw else subprocess.check_output([
        "ffmpeg", "-v", "error", "-i", str(path), "-vn",
        "-ar", str(RATE), "-ac", "2", "-f", "f32le", "pipe:1"
    ]))
    if sys.byteorder != "little":
        pcm.byteswap()
    if not pcm or len(pcm) % 2:
        raise ValueError(f"Invalid PCM in {path.name}")
    first = next((i//2 for i in range(0, len(pcm), 2)
                  if max(abs(pcm[i]), abs(pcm[i+1])) >= THRESHOLD), None)
    row = {"file": path.name, "decoded_frames": len(pcm)//2,
           "onset_sample": first, "onset_ms": first*1000/RATE if first is not None else None}
    if not raw:
        probe = json.loads(subprocess.check_output([
            "ffprobe", "-v", "error", "-select_streams", "a:0",
            "-show_streams", "-show_packets", "-of", "json", str(path)
        ]))
        stream = probe["streams"][0]
        packets = probe["packets"]
        row.update(stream_start=stream.get("start_time"), stream_duration=stream.get("duration"),
                   packets=len(packets), first_packets=packets[:3], last_packets=packets[-2:])
    return row

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("directory", type=Path)
    folder = p.parse_args().directory
    rows = [measure(folder/name) for name in
            ("source.mp4","game.f32","mixed.f32","audio.m4a","result.mp4")]
    previous = None
    for row in rows:
        onset = row["onset_ms"]
        row["delta_from_previous_ms"] = onset-previous if onset is not None and previous is not None else None
        print(row["file"], "onset_ms=", onset, "delta_ms=", row["delta_from_previous_ms"],
              "decoded_frames=", row["decoded_frames"])
        previous = onset
    (folder/"audio-stages.json").write_text(json.dumps(rows, indent=2)+"\n")

if __name__ == "__main__":
    main()
