# GHOST v2 Beat This! Small0 Android integration

**Default mode is BeatSync DSP.** The Android benchmark build uses the official Small0 checkpoint from CPJKU with ONNX Runtime CPU inference. Activate it at build time with `-PghostBeatThis=true`. The model is under evaluation. Colab qualification and iQOO Neo 10 measurements are pending.

## Integration

- **Clock.** Decode the already-imported music using the existing timestamped 48 kHz stereo PCM writer used by BeatSync and WSOLA. Downmix by arithmetic average for analysis. A centered rational 320:147 FIR maps to 22.05 kHz. The 441-sample log-mel hop is exactly 960 source samples, 20 ms or 120,000 ticks on the GHOST 6 MHz clock. Window padding and overlap affect context without changing frame positions. The Kotlin frontend uses the upstream periodic Hann, 1024-point normalized magnitude FFT, 128 Slaney-spaced bands, and log compression. Its resampler differs from upstream soxr.
- **Inference.** The bundled graph uses 768-frame windows with 64 frames of discarded context on each side. One session uses two intra-op threads, sequential execution and sleeping worker threads. Scratch arrays and the input buffer are reused across windows. BeatSync checks for cancellation at chunk boundaries. The experimental branch checks memory headroom and caps inference at 180 seconds of source music. Normal Montage can reuse the prior content-matched result in-process.
- **Musical evidence.** The model proposes beat and downbeat peaks with sigmoid scores. Scores indicate model confidence and have not been calibrated as probabilities. BeatSync uses its existing spectral novelty and bass envelopes to refine a proposed beat by at most 30 ms. When the local signal is weak, it keeps the predicted position. It derives offbeat accents from independent nearby spectral activity, and strong cues and bass drops from the bass/novelty evidence and model downbeats. No meter is inferred between known downbeats. All cues pass through the existing output-time warp with their score metadata preserved.
- **Fallback.** Missing or unreadable model, unsupported runtime, short or long music, inadequate memory and invalid or weak model grids bypass Small0. The existing DSP has the same default processing. Sniper Montage stores the model's original peaks with the generated revision. Preview and export read that same evidence and run the existing refinement. Archived Sniper Montages and previously pinned Normal Montage mixes retain their original DSP timing. The counter, protected EDL, shot-impact detector and UI do not participate in the new music analysis.

## Conversion and model validation

The official checkpoint SHA-256 is `6074be2c4d490c5f6101fcc374a1ec72ae93456e23bb6019783b849f5dc7d47b`. Export uses ONNX opset 17. Dynamic per-channel signed INT8 covers 62 constant-weight MatMul operations. The other operations retain floating-point kernels. The selected artifact SHA-256 is `740a05d5c4525514a299539fef6e76b3c3a62d152629f5daf5348e9d66035a62`.

Host validation used three deterministic synthetic tracks and the user-supplied phonk music, decoded locally to 48 kHz float stereo. The phonk track runs 123.043 seconds. Agreement is a one-to-one comparison within 70 ms of the reference. These are conversion and context comparisons and have no independent music annotations.

| Host measurement on phonk | Beat F1 agreement | Downbeat F1 agreement |
|---|---:|---:|
| 512-frame INT8 vs PyTorch, same windows | 0.984 | 0.965 |
| 512-frame INT8 vs official longer-window PyTorch | 0.891 | 0.795 |
| 768-frame INT8 vs PyTorch, same windows | 0.986 | 0.942 |
| 768-frame INT8 vs official longer-window PyTorch | 0.946 | 0.872 |
| Kotlin vs upstream frontend, same 768-frame INT8 graph | 0.977 | 0.942 |

FP32 ONNX was checked against the official weights with identical model windows and upstream log-mel features. Maximum absolute logit error stayed below 0.002 on each measured fixture. The Kotlin frontend produced all 6,153 expected frames for the phonk track. Its log-mel MAE was 0.0114 on that track, and the matched cues in the same-graph comparison differed by at most 40 ms for beats and 20 ms for downbeats. The fixtures expose larger downbeat differences for the shorter model context. Neither export should be described as an exact reproduction of official whole-file inference.

The 768-frame option improved agreement with official longer-window inference on the supplied track and uses an almost identically sized model asset. It was selected for the opt-in benchmark. The comparatively large native memory cost is a reason to keep the default off.

## Resource measurements and APK estimate

| Quantity | Measured or estimated |
|---|---:|
| Official Small0 checkpoint | 8.45 MB |
| 768-frame FP32 ONNX | 9.95 MB |
| 768-frame INT8 ONNX | 4.79 MB raw, 2.85 MB with DEFLATE |
| Reduction from FP32 graph size | 51.8% |
| ONNX Runtime Android AAR | 28.52 MB download |
| Arm64 ONNX Runtime JNI libraries | 18.31 MB raw, 6.59 MB compressed in the AAR |
| All four ABI JNI variants | 75.21 MB raw, 28.29 MB compressed in the AAR |

Expected added payload for the model plus core JNI on an arm64 build is about 23.1 MB stored or 9.4 MB deflated. An all-ABI package adds about 80.0 MB stored or 31.1 MB deflated for those entries. These are measurements of input artifacts, excluding final APK padding, DEX, notices and signing. Android packaging options determine whether native libraries remain uncompressed. No assembled APK delta was measured. Default Android builds do not package the model or the JNI libraries.

On the host, one-thread ORT model calls totaled 4.02 s for 768-frame INT8 and 4.44 s for its FP32 export across the phonk track. Those times exclude preprocessing and Android work. The host Kotlin probe took 1.71 s for the track's frontend, including dumping the log-mel result. Separate two-thread INT8 processes with seeded synthetic mel inputs reached 160.3 MiB peak RSS at 512 frames and 232.6 MiB at 768 frames, from roughly 32 MiB before creating ONNX Runtime sessions. These numbers are process-level RSS on Linux. Android codec, GC, device latency, NNAPI, battery, and thermal behavior remain unmeasured. Both arm64 JNI libraries advertised 16 KiB ELF load-segment alignment in the selected AAR. The final APK checks are recorded below.

## Android build verification

The Android SDK 36 and JDK 21 build assembled debug and unsigned release APKs with `./gradlew :app:assembleDebug :app:assembleRelease -PghostBeatThis=true`. Both APKs contained the original SHA-256-pinned Small0 graph, license assets, ONNX Runtime classes and both JNI libraries for all four ABIs. The packaged manifests omit `android.permission.INTERNET`. The debug APK passed APK Signature Scheme v2 verification.

Both Small0 APKs passed `zipalign -c -P 16 4`. All 64-bit ELF load segments passed 16 KiB alignment and the 32-bit libraries passed 4 KiB alignment. These checks cover the APK contents. Android JNI execution and playback on the target device still need verification.

The default build also assembled both APKs without the flag. Neither APK contained Small0 assets or ONNX Runtime code or libraries. Both passed the same ZIP and ELF checks, and their permissions matched the corresponding Small0 APKs. All 31 targeted Gradle JVM regressions passed in the default build.

Use Python 3.11+, GNU `readelf` and Android SDK Build Tools 35 or newer to repeat package verification.

```sh
python3 tools/beat_this/verify_apk.py app/build/outputs/apk/debug/app-debug.apk \
  --build-tools "$ANDROID_HOME/build-tools/36.0.0" --mode small0
```

Pass the unsigned release APK path to check release. After a default build, use `--mode dsp` to check that the model, notices and ONNX Runtime are absent.

## Licensing and dependencies

| Component | Status |
|---|---|
| CPJKU Beat This! code and Small0 weights | MIT. Upstream expressly covers both the code and published weights. It flags that some training recordings have other restrictions and leaves assessment of those implications to the user. No training recordings are distributed here. |
| ONNX Runtime Android 1.22.0 | MIT, with Microsoft third-party notices. The Android package metadata declares no additional Maven dependencies. Its manifest declares API 24 minimum and no permissions. |
| Host tooling | PyTorch and torchaudio use BSD terms, ONNX uses Apache 2.0, ONNX Runtime and the attention helpers use MIT, NumPy and SoundFile use BSD terms, and soxr uses LGPL-2.1-or-later. Colab tooling and media are outside the Android artifact. |

The opt-in asset directory includes the MIT licenses and pinned ONNX Runtime third-party notices.

## Test scope and next benchmark

All 31 targeted host tests passed with the default and opt-in sources. Tests include frontend impulse timing and numerical tone parity, peak and downbeat matching, cue refinement and warp, DSP fallback, and the existing EditNet, BeatSync, SniperSync and automatic shot-impact suites. The host Kotlin compiler checked the Android source against cached API stubs and the published ONNX Runtime Android Java classes. As in the S1 host tests, the compiler used a temporary copy with the existing resource manager's API 35 constant expressed as 35 because the host Android stub predates it. The repository's manager is unchanged. Android JNI inference and physical-device playback parity remain pending.

Reproduction instructions and machine-readable parity data are under `tools/beat_this/`. Keep the feature off by default while measuring annotated music, Colab parity and iQOO memory and timing.

- CPJKU source, pretrained weights and licensing. [Pinned upstream README](https://github.com/CPJKU/beat_this/blob/b95c8ab0c58c2d9fcfd40508ae8dffbc05ac4f5c/README.md#license) · [Official Small0 checkpoint](https://cloud.cp.jku.at/public.php/dav/files/7ik4RrBKTS273gp/small0.ckpt)
- Android runtime distribution and licensing. [Maven package](https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.22.0/) · [MIT license](https://github.com/microsoft/onnxruntime/blob/v1.22.0/LICENSE) · [Third-party notices](https://github.com/microsoft/onnxruntime/blob/v1.22.0/ThirdPartyNotices.txt)
