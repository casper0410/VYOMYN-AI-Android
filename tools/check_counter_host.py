"""Optional host-only bridge from Step56Test.crops output to LiteRT CPU (2.4.1)."""
import argparse
import hashlib
import json
from pathlib import Path

import numpy as np
from ai_edge_litert.interpreter import Interpreter, OpResolverType

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("normalized", type=Path)
args = parser.parse_args()
app = Path(__file__).resolve().parents[1] / "app/src"
model = app / "debug/assets/counternet_v03_fp32.tflite"
inputs = app / "androidTest/assets/step56"
if hashlib.sha256(model.read_bytes()).hexdigest() != "bb697ae7781c3109b995fbc0905da51e69d1bbb05b294bafc5673efb044cae5a":
    raise SystemExit("CounterNet SHA mismatch")
engine = Interpreter(model_path=str(model), num_threads=1,
                     experimental_op_resolver_type=OpResolverType.BUILTIN_WITHOUT_DEFAULT_DELEGATES)
engine.allocate_tensors()
run = engine.get_signature_runner("serving_default")
x = np.memmap(args.normalized, "<f4", "r").reshape(819, 43, 100, 3)
rows = (inputs / "fixture.jsonl").read_text().splitlines()
dev = 0.
heads = decoded = visible = 0
for i, line in enumerate(rows):
    row = json.loads(line)
    result = run(rgb=x[i:i+1])
    best = {}
    for name, logits in row["oracle_logits"].items():
        best[name] = int(np.argmax(result[name]))
        heads += int(best[name] == np.argmax(logits))
        error = np.abs(result[name][0] - logits).max()
        if not np.isfinite(error):
            raise SystemExit(f"Nonfinite logit on crop {i}, {name}")
        dev = max(dev, float(error))
    prediction = best["centre"] if not best["length"] else best["left"] * 10 + best["right"]
    match = prediction == row["oracle_decoded"]
    decoded += match
    visible += match and row["hud_present"]
print(dict(heads=heads, decoded=decoded, visible=visible, max_abs_error=dev))
if (heads, decoded, visible) != (3276, 819, 754) or dev >= .0001:
    raise SystemExit("Host parity failed")
