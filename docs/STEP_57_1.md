# VYOMYN Studio · Step 57.1

**GHOST Engine v1 is available for local replay qualification in debug builds.** Production intelligence and automatic editing stay unavailable. Step 57.2 is outside this change. The scanner creates review evidence. It cannot prove kill ownership, infer individual timestamps inside a jump or certify a montage.

## Audit and implementation boundary

The starting default branch was `main` at `850acfd3497db5542044acbf93f0a966add50603`. The existing GHOST gateway inspected app-private storage and rejected unavailable operations. Auto Studio already imported SAF or managed media, saved drafts through Room and project snapshots, and supported manual Pro Studio handoff and ordered Media3 export. Playback and export do not provide the source-bound decoded pixel stream needed for CounterNet.

| Location | Responsibility |
| --- | --- |
| `app/src/main/.../ghost/api/ReplayAnalysis.kt`, `GhostBoundary.kt`, `LocalGhostEngineGateway.kt`, `AppContainer.kt` | Optional evidence API, active job ownership, cancellation and dependency injection |
| `AutoStudioViewModel.kt`, `AutoStudioScreens.kt` | Single imported source, explicit scope confirmation, progress, cancellation and review totals in the existing review step |
| `app/src/debug/.../ghost/CounterNet.kt`, `CounterPixels.kt`, debug model asset | Pinned offline signature, CPU float32, reusable buffers, HUD gate |
| `ReplayDecoder.kt`, `CounterTimeline.kt`, debug and release `ReplayFactory.kt` | Display PTS, crop, sampling, temporal logic, project lease and private JSON. Release factory returns null |
| `AdvisoryGuards.kt` | Disconnected LifeGuard trees, run confirmation and sparse DamageGuard feature decisions |
| `app/build.gradle.kts`, `.github/scripts/policy_check.py` | Pin only the debug LiteRT 2.4.1 runtime and allow that exact declaration. Keep the cloud and INTERNET checks |
| `tools/`, `app/src/testDebug/`, `app/src/androidTest/`, `.gitignore` | Fixture staging, host numerical check, JVM and device regression suites. Private pixels stay out of Git |

Application ID `com.aistudio.vyomynai.vymnkr`, signing, database schema, existing saves, source files and rendering are unchanged. The reference is [Step 56 recovery](https://drive.google.com/file/d/1uTaALEMXZl9xRNfWObALxy4OJtvhsMc7/view), SHA-256 `5509917235576da847c5e6dc9343762f6fab444d0fab0e1a1275853262aca895`. CounterNet v0.3 must hash to `bb697ae7781c3109b995fbc0905da51e69d1bbb05b294bafc5673efb044cae5a` before the interpreter opens. Its input is `serving_default` → `rgb`, float32 [1,43,100,3]. Each channel uses RGB/255, spatial mean and population standard deviation floored at 0.03. Named length index 0 selects centre. Index 1 selects 10 × left + right. No positional outputs, retraining, OCR, quantization or alternate inference delegates.

## Scanner and evidence contract

* Accept a continuous single-player immersive replay with displayed dimensions 2400 × 1080, one AVC or HEVC track, tagged limited-range BT.601 SDR and accessible YUV 4:2:0. Reject incompatible geometry, colors and invalid clocks. The operator must confirm the HUD layout and absence of player changes or replay seeks. The model supports 0–99 only.
* Prefer hardware MediaCodec with flexible image output. Disable automatic rotation and map the ties-to-even display crop [2270,2370) × [985,1028) back into strided storage planes. The reference FFmpeg path truncates signed Q13 luma and chroma terms separately. Generic rounded YUV conversion caused a counter disagreement during host testing. The HUD gate uses uint8 gray, reflected Sobel, centre/side means and strict ratio > 5.323213815689087. Hidden HUD means unknown.
* Index every decoded display timestamp against queued extractor PTS. Android exposes these APIs in microseconds. A tick is 1/6,000,000 s and `tick = ptsUs × 6` exactly on that grid. Original finer container timing cannot be recovered from this API. Keep the original native index separately if available. Brackets run from the previous read through the changed or last supporting frame. Protect from the previous read minus six ticks (clamped at zero) through the next frame boundary plus six ticks, exclusive. Consumers must intersect padded spans with source bounds. Never estimate timestamps from FPS.
* Sample the first displayed frame at or beyond each 0.5 s deadline and deduplicate exact crops. Correct only raw A, A+1, A with adjacent gaps ≤ 0.75 s. Preserve raw and corrected reads. Jumps, reversals and long gaps require review. Experimental dense review merges padded HUD changes, jumps, reversals and gaps, then seeks to previous sync and decodes forward. Every frame in each window must match the first-pass PTS index. Incomplete coverage fails the scan. A new adjacent +1 requires two stable runs of at least three frames with gaps ≤ 0.1 s and remains unresolved. Repeated counter pairs are deduplicated during recovery under the single-player assumption. No contextual veto.
* `ghost.replay/1` stores source and model hashes, clock, rotation, duration, frame PTS, baseline, optional dense samples, windows with reasons, candidates, issues and diagnostics. IDs are source digest plus chronological ordinal within a scan. Keep mode and evidence version with IDs since different modes may change ordinals. A status of `kill_candidate` is provisional. Preserve every candidate and its full bracket, including `adaptive_recovery_review`. Historical registry IDs are external validation obligations. No automatic registry replacement or evidence-to-EDL conversion.
* One active analysis, one interpreter worker, no retained full frames. Metadata grows with frame count and triggered duration. Source hashing before and after reads the full file twice, sequentially. This protects source binding at an I/O cost. The dense strategy avoids a second full decode on short localized windows. It may repeat GOP work. Elapsed time includes both source reads and excludes final JSON persistence. Inference time is nested within the scan stages. Thermal policy slows the baseline under severe heat and interrupts critical work. Cancellation is cooperative around decoder polling and reads. Backgrounding cancels this foreground-only diagnostic. Project leases, stream closure, codec cleanup and atomic publication protect previously committed evidence. A cancelled job is restarted from the beginning.
* LifeGuard and DamageGuard are limited to recovered feature rules and temporal vectors. Their pixel extractors are unqualified and disconnected. No life or damage conclusions are emitted. Silent, absent or contradictory evidence cannot erase observations.

## Reproduce locally

Use JDK 21, Android SDK 36 and the repository wrapper. Run from the checkout root. The staging tool only reads the checksum-pinned local archive. It copies the qualification inputs into ignored instrumentation assets. CI without the private package skips the three external JVM checks. The device suite requires those assets.

```sh
python3 tools/stage_ghost_fixtures.py /path/to/GHOST_Engine_v1_Step56_Recovery.zip
python3 .github/scripts/policy_check.py
GHOST_NORMALIZED="$PWD/app/build/normalized.f32" ./gradlew :app:testDebugUnitTest --rerun-tasks
# Optional desktop Python environment with numpy and ai-edge-litert 2.4.1
python3 tools/check_counter_host.py app/build/normalized.f32
./gradlew :app:compileReleaseKotlin :app:lintDebug :app:lintRelease :app:assembleDebug :app:assembleDebugAndroidTest
```

## Physical qualification on iQOO Neo 10

Use matching debug and test APKs built together with staged fixtures. Avoid uninstalling over existing project data if signatures differ. Use a separate test profile when necessary. Keep all files local. The regular CI debug APK is sufficient for the interactive scan only.

```sh
./gradlew :app:installDebug :app:installDebugAndroidTest
pkg=com.aistudio.vyomynai.vymnkr
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
suite=com.vyomyn.ai.ghost.ReplayDeviceTest
adb shell am instrument -w -e class "$suite#nativeFixtureParity" "$runner"
adb shell mkdir -p "/sdcard/Android/data/$pkg/files"
adb push /path/to/original-recording-8.mp4 "/sdcard/Android/data/$pkg/files/recording8.mp4"
adb shell am instrument -w -e class "$suite#recording8" "$runner"
adb logcat -d -s GhostParity
```

1. Require exact 819 HUD and decoded decisions, 3,276 named argmaxes, 754 visible predictions, and each logit error < 0.0001. Investigate the first divergent crop and head before trying any delegate.
2. Use the original MP4 with SHA-256 `3481ebe582311406615f63f40444b4ced3dbbacefdbe09e69f9a1fd2d597dd59`. The device test cancels with the decoder open, verifies cleanup, restarts, checks the saved JSON, compares every display PTS within one microsecond, and checks counts, values, layouts and protected brackets. Require 813 baseline reads, 798 visible, 186 dense, 39 baseline candidates and one unresolved adaptive candidate. R8-C40 must remain review-only. Allow up to 3,006 ticks only for the legacy millisecond-rounded registry join. A mismatch blocks qualification.
3. In debug Auto Studio import one local replay, proceed to Process/Review, choose **Analyze single-player replay**, confirm the layout and select **Experimental adaptive review** for the full check. Compare with a baseline-only run. Cancel during scanning, retry, background the app, test a wrong resolution and verify a previous successful sidecar survives. Inspect the private output with `adb shell run-as com.aistudio.vyomynai.vymnkr ls -R files/projects_docs`. Files are named `ghost-<mode>-<source SHA>.json` within each draft.
4. Record selected decoder, hardware flag, elapsed and stage times, thermal state and peak memory on the target phone. Compare cold and warm runs and test independently labelled unseen material. Do not qualify mobile performance, unseen accuracy, contextual pixel extraction or automatic editing from fixture results.
