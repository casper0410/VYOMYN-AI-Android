"""Compare the Kotlin frontend dump with upstream LogMelSpect and same-graph cue output."""
import argparse
import json
from pathlib import Path

import numpy as np
import onnxruntime as ort
import soxr
import torch
from beat_this.preprocessing import LogMelSpect

import export


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pcm_f32", type=Path, help="Mono 48 kHz little-endian float32 PCM")
    parser.add_argument("android_mel", type=Path, help="Float32 log-mel dump from FrontendProbe.kt")
    parser.add_argument("onnx", type=Path)
    parser.add_argument("--frames", type=int, default=768)
    parser.add_argument("--border", type=int, default=64)
    args = parser.parse_args()
    export.FRAMES, export.BORDER = args.frames, args.border
    torch.set_num_threads(1)
    signal = np.fromfile(args.pcm_f32, dtype="<f4")
    reference = LogMelSpect()(torch.from_numpy(soxr.resample(signal, 48000, 22050))).numpy()
    measured = np.fromfile(args.android_mel, dtype="<f4").reshape(-1, 128)
    if reference.shape != measured.shape:
        parser.error(f"log-mel frame or bin count differs: {reference.shape} vs {measured.shape}")

    options = ort.SessionOptions()
    options.intra_op_num_threads = 1
    options.inter_op_num_threads = 1
    session = ort.InferenceSession(str(args.onnx), sess_options=options, providers=["CPUExecutionProvider"])

    def logits(mel):
        return np.concatenate([session.run(["logits"], {"logmel": x})[0][0, args.border:args.border + n]
                               for x, n in export.windows(mel)])

    a, b = logits(reference), logits(measured)
    print(json.dumps({"frames": len(reference), "logmel": export.scorediff(reference, measured),
                      "logits": export.scorediff(a, b),
                      "same_int8_frontend_event_agreement": export.agreement(export.events(a), export.events(b))},
                     indent=2))


if __name__ == "__main__":
    main()
