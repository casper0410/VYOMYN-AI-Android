# Beat This! Small0 benchmark and Android qualification

## Android opt-in

The default build includes neither the Small0 asset nor ONNX Runtime. For a local benchmark build, use the existing Android SDK and run:

```sh
./gradlew :app:assembleDebug -PghostBeatThis=true
```

Try a new Normal Montage or an explicit native Sniper Montage request with music. The existing Sniper project stores the network peaks used during planning so reopening, preview and export use the same music evidence. Existing pinned Normal mixes stay on DSP. The Android manifest and the ONNX Runtime AAR manifest request no internet permission.

## Convert and benchmark in Colab or a host Python environment

Check out upstream CPJKU/beat_this at `b95c8ab0c58c2d9fcfd40508ae8dffbc05ac4f5c`. Use Python 3.12 with CPU PyTorch and torchaudio 2.7.1, ONNX 1.17.0, ONNX Runtime 1.22.0, NumPy 2.3.5, einops 0.8.2, rotary-embedding-torch 0.9.2, soxr 1.2.0 and soundfile 0.14.0. These Python tools are for conversion and validation.

Download the weights from the official checkpoint URL. The converter rejects a different checkpoint digest. Decode non-WAV formats to 48 kHz PCM WAV with FFmpeg before passing them to the script.

```sh
curl -fL https://cloud.cp.jku.at/public.php/dav/files/7ik4RrBKTS273gp/small0.ckpt -o small0.ckpt
PYTHONPATH=/absolute/path/to/beat_this python tools/beat_this/export.py small0.ckpt output-768 --audio track1.wav track2.wav
PYTHONPATH=/absolute/path/to/beat_this python tools/beat_this/export.py small0.ckpt output-512 --frames 512 --audio track1.wav track2.wav
```

Both commands exercise three synthetic tracks and any extra files. `parity.json` compares the official 1500-frame, six-border inference with each bounded context. It also isolates the change from INT8 by comparing models on identical windows. The event tolerance is 70 ms and matching is one-to-one within each event type. Agreement is not musical ground-truth accuracy. Tests that run on the same input twice do not establish dataset generalization.

For the native frontend comparison, compile `FrontendProbe.kt` with the two main beat sources it uses (Small0Frontend.kt and BeatSync.kt), with the Kotlin serialization annotation dependency. Run the probe with mono 48 kHz little-endian float32 PCM. Use an arithmetic stereo average to match the app. Then run:

```sh
PYTHONPATH=/absolute/path/to/beat_this python tools/beat_this/frontend_parity.py mono.f32 android-mel.f32 output-768/small0-768-int8.onnx
```

## Before changing the default

Run Colab parity on a broader held-out music set and on short and long files. Include weak percussion, tempo changes, silence, odd meters and varied genres. Score beats and downbeats against independently labeled references, and measure positive and negative onset-refinement shifts. Bench the opt-in APK on the target iQOO with repeat runs under load. Measure time, peak native memory, incremental APK size, temperature, and cancellation between native chunks. Exercise unsupported or missing models and verify preview/export audio on the same project revision. Keep the feature opt-in until those checks support activation.

See [the implementation report](../../docs/GHOST_V2_BEAT_THIS_SMALL0.md) and [recorded measurements](validation/).
