"""Offline Small0 conversion and parity. Set PYTHONPATH to the pinned upstream clone."""
import argparse
import hashlib
import json
from pathlib import Path
import time

import numpy as np
import onnx
import onnxruntime as ort
from onnxruntime.quantization import QuantType, quantize_dynamic
import soundfile
import torch
from beat_this.inference import Audio2Frames, load_model, split_predict_aggregate
from beat_this.model.postprocessor import Postprocessor
from beat_this.preprocessing import LogMelSpect

CHECKPOINT_SHA256 = "6074be2c4d490c5f6101fcc374a1ec72ae93456e23bb6019783b849f5dc7d47b"
FRAMES = 768
BORDER = 64

def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

class ExportModel(torch.nn.Module):
    def __init__(self, model):
        super().__init__()
        self.model = model

    def forward(self, logmel):
        result = self.model(logmel)
        return torch.stack((result["beat"], result["downbeat"]), dim=-1)

def fixtures():
    """Deterministic click/music-like inputs; additional WAV/FLAC files may be supplied."""
    rate = 48000
    rng = np.random.default_rng(194)
    for name, bpm, duration in (("steady", 116, 17), ("subdivision", 142, 16), ("slow", 76, 13)):
        t = np.arange(rate * duration) / rate
        phase = t * bpm / 60
        swing = np.mod(phase, 1) * 60 / bpm
        low = np.sin(2*np.pi*(57*swing+4*np.log1p(80*swing))) * np.exp(-swing*19)
        hat = rng.normal(size=t.size) * np.exp(-37*np.mod(swing + .5*60/bpm, .5*60/bpm))
        pad = sum(np.sin(2*np.pi*f*t) for f in (130.81, 164.81, 196)) * .018
        accent = np.where(np.floor(phase).astype(int)%4==0, 1.18, .8)
        yield name, (pad + .30*low*accent + .025*hat).astype(np.float32), rate

def encode(model, out):
    fp32 = out / f"small0-{FRAMES}-fp32.onnx"
    int8 = out / f"small0-{FRAMES}-int8.onnx"
    sample = torch.zeros(1, FRAMES, 128)
    with torch.no_grad():
        torch.onnx.export(model, (sample,), fp32, opset_version=17, dynamo=False,
                          input_names=["logmel"], output_names=["logits"])
    # Dynamic signed INT8 weight quantization of constant matrices only.
    # Attention score products and convolutions keep their floating-point kernels.
    quantize_dynamic(fp32, int8, weight_type=QuantType.QInt8, per_channel=True,
                     op_types_to_quantize=["MatMul"], extra_options={"MatMulConstBOnly": True})
    for p in (fp32, int8):
        onnx.checker.check_model(str(p), full_check=True)
    return fp32, int8

def windows(mel):
    for start in range(0, len(mel), FRAMES-2*BORDER):
        stop = min(len(mel), start + FRAMES-2*BORDER)
        first, last = max(0, start-BORDER), min(len(mel), start+FRAMES-BORDER)
        lo = first-start+BORDER
        x = np.zeros((1, FRAMES, 128), np.float32)
        x[0, lo:lo+last-first, :] = mel[first:last]
        yield x, stop-start

def scorediff(ref, actual):
    diff = np.abs(ref-actual)
    return dict(mae=float(diff.mean()), p95=float(np.percentile(diff,95)), max_abs=float(diff.max()))

def events(x):
    x = torch.from_numpy(x)
    return Postprocessor()(x[:,0], x[:,1])

def agreement(a, b):
    def match(ref, est):
        i=j=n=0
        distances=[]
        while i<len(ref) and j<len(est):
            delta=est[j]-ref[i]
            if abs(delta)<=.0700001:
                n+=1
                distances.append(abs(float(delta)))
                i+=1
                j+=1
            elif delta<0:
                j+=1
            else:
                i+=1
        return dict(reference=len(ref), estimated=len(est), matched=n,
                    f1=(2*n/(len(ref)+len(est))) if len(ref)+len(est) else None,
                    max_error_ms=1000*max(distances) if distances else None)
    return {k: match(x,y) for k,x,y in zip(("beat","downbeat"), a,b)}

def main():
    global FRAMES, BORDER
    p=argparse.ArgumentParser()
    p.add_argument("checkpoint", type=Path)
    p.add_argument("output", type=Path)
    p.add_argument("--audio", type=Path, nargs="*", default=[])
    p.add_argument("--reuse-graphs", action="store_true")
    p.add_argument("--frames", type=int, default=FRAMES)
    p.add_argument("--border", type=int, default=BORDER)
    args=p.parse_args()
    FRAMES, BORDER = args.frames, args.border
    if not 0 < 2 * BORDER < FRAMES <= 1500:
        p.error("expected 0 < 2*border < frames <= 1500")
    if sha(args.checkpoint) != CHECKPOINT_SHA256:
        p.error("checkpoint SHA-256 does not match official Small0")
    args.output.mkdir(parents=True, exist_ok=True)
    torch.set_num_threads(1)
    net=load_model(str(args.checkpoint))
    wrapper=ExportModel(net).eval()
    files=(args.output/f"small0-{FRAMES}-fp32.onnx", args.output/f"small0-{FRAMES}-int8.onnx")         if args.reuse_graphs else encode(wrapper,args.output)
    opt=ort.SessionOptions()
    opt.intra_op_num_threads=1
    opt.inter_op_num_threads=1
    sessions=[ort.InferenceSession(str(x), sess_options=opt, providers=["CPUExecutionProvider"]) for x in files]
    data=list(fixtures())
    for path in args.audio:
        a,sr=soundfile.read(path, dtype="float32")
        data.append((path.name,a,sr))
    frontend=object.__new__(Audio2Frames)
    frontend.device=torch.device("cpu")
    frontend.spect=LogMelSpect()
    report={"checkpoint": CHECKPOINT_SHA256, "frames": FRAMES, "context_frames": BORDER,
            "precision":"INT8 constant MatMul / FP32 other operators", "artifacts": {}, "fixtures":[]}
    for path in files:
        graph=onnx.load(path)
        report["artifacts"][path.name]=dict(bytes=path.stat().st_size,sha256=sha(path),
                                            int8_multiplications=sum(n.op_type=="MatMulInteger" for n in graph.graph.node))
    for name,a,sr in data:
        with torch.inference_mode():
            mel=frontend.signal2spect(a,sr).numpy()
            official=split_predict_aggregate(torch.from_numpy(mel),1500,6,"keep_first",net)
        official=np.stack((official["beat"].numpy(),official["downbeat"].numpy()),axis=-1)
        logits=[[],[],[]]
        times=[0.,0.,0.]
        for x,size in windows(mel):
            with torch.inference_mode():
                t=time.perf_counter()
                y=wrapper(torch.from_numpy(x)).numpy()
                times[0]+=time.perf_counter()-t
            logits[0].append(y[0,BORDER:BORDER+size])
            for i,s in enumerate(sessions,1):
                t=time.perf_counter()
                y=s.run(["logits"], {"logmel":x})[0]
                times[i]+=time.perf_counter()-t
                logits[i].append(y[0,BORDER:BORDER+size])
        ref,float32,int8=map(np.concatenate,logits)
        assert np.max(np.abs(float32-ref))<.002, f"FP32 parity failed on {name}"
        report["fixtures"].append(dict(name=name, duration_sec=len(a)/sr, model_seconds=times,
            fp32=scorediff(ref,float32), int8=scorediff(ref,int8),
            int8_same_windows=agreement(events(ref),events(int8)),
            mobile_context_vs_official=agreement(events(official),events(ref)),
            mobile_int8_vs_official=agreement(events(official),events(int8))))
    (args.output/"parity.json").write_text(json.dumps(report,indent=2)+"\n")

if __name__=="__main__":
    main()
