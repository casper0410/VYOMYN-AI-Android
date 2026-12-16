# GHOST V1 Android pre-integration

This change prepares the existing VYOMYN Studio application on integration/ghost-v2. It does not constitute an approved GHOST V1 feature release. The base is 88bea94bba4f6c94da80ed51329b9bf99b079beb. The target for device qualification is iQOO Neo 10 running Android 16, with 120 fps replay input and 60 fps montage output.

## Reusable native components

| Component | Existing implementation | Reuse and compatibility |
|---|---|---|
| CounterNet V3 FP32 | Debug CounterNet, CounterPixels and the LiteRT runtime | Reuse the current CPU float32 inference and named signature. The adapter shares the current crop dimensions, normalization floor and output cardinalities. |
| HUDGuard | CounterPixels Sobel ratio and AdaptiveReplayCalibration | Keep the exact frozen score/threshold. A passing score is evidence about the chosen crop. The independent HUDGuard review found nearby-icon false accepts and layout-related misses. Require the final layout and gating contract before raising its authority. |
| POVGuard | ReplayDecoder ownership read and ReplayEvidence.ownedPovRanges | Reuse the selected-player and range infrastructure. Unknown, other-player and selected-player evidence stay distinct. Preserve the existing Hardpoint and SnD activation rules. |
| CounterTimeline | Baseline, adjacent correction, adaptive windows, reconciliation and review evidence | Carry raw and corrected observations, existing PTS, issues and half-open protection brackets. Range membership and evidence policy are independent of FPS. No counter or ownership decision is modified here. |
| EditNet and timeline storage | MontagePlan, EditNet.assemble, ProjectRepository, pinned project revisions, exact ClipRange bridge | Reuse project and plan boundaries. The existing EditNet validator allows only known policy versions. It needs a reviewed adapter for any newly supplied policy and independent protection invariants. |
| GPU and native media | MediaCodecList/ReplayDecoder, ExoPlayer, Media3CompositionCompiler, Media3ExportBackend, native matrices/LUTs and shaders | Reuse codec probing, surface processing, compilation and atomic publication. Existing shader implementations only qualify for their own effect contracts. |
| Audio and output | StreamingPcm, the paged mixer, AAC output inspection and OutputPacing | Reuse 48 kHz stereo rendering, bounded sample work and post-mux checks. AudioNet content and mix decisions are supplied separately. |
| Operations and storage | ExportCoordinator, ResourcePolicyManager, ProjectStorageManager, foreground service and SAF | Keep existing admission checks, leases, thermal/memory policies, native cancel path and temporary files. New stages can use the same resource policy. |

Relevant source and prior validation evidence are in [Step 57.1](STEP_57_1.md), [Step 57.2](STEP_57_2.md), [Step 57.3](STEP_57_3.md) and the [device benchmark notes](GHOST_DEVICE_BENCHMARKS.md).

## Stage and renderer contracts

The app's existing feature wiring remains active. GhostV1Contracts defines the new internal seams without registering unprovided capabilities.

| Port | Input | Output and admission |
|---|---|---|
| CounterNetV3Port | Borrowed upright 100 × 43 RGB crop | Value, named length decision and the existing used-head margin qualification. The current debug implementation supplies this port. |
| HudGuardPort | Same RGB crop | Raw Sobel ratio and current strict visibility decision. The current debug implementation supplies this port. |
| PovGuardPort | Borrowed display-relative native frame, PTS in microseconds | Selected player, other player or unknown. Adapter must bind to the existing calibration/ownership policy, with session lifetime separate from one frame. |
| CounterTimelinePort | Source identity, baseline, dense observations and ownership ranges | Source-bound ReplayEvidence. The current scanner remains the entry point pending the final adapter. |
| EditNetPort | Source asset, source/evidence SHA-256, review evidence and output revision | Existing MontagePlan envelope. Candidate inclusion and bracket protection remain independently validated. |
| RichColorsPort, EditingIntelligencePort, DirectionalMotionBlurPort and AudioNetPort | Source-bound montage plan and any explicitly selected audio or committed history | Module-owned, versioned data with pinned plan revision, evidence hash and timeline hash. Attach to a runtime only after the exact schema and adapter are approved. |

The frozen model still hashes to bb697ae7781c3109b995fbc0905da51e69d1bbb05b294bafc5673efb044cae5a. Its signature is serving_default with rgb float32 [1,43,100,3], per-channel input divided by 255 and population deviation floor 0.03. Heads are length, centre, left and right. Inference is CPU FP32. The scanner is debug-only under the existing configuration. No release model promotion or new dependency was added.

### Time, audio and encoder admission

- Use actual decoder presentation time as 64-bit integer microseconds. Multiply by six for the existing 6 MHz timeline. Android does not expose every source container's finer clock. Start and exclusive end come from native presentation boundaries or source end.
- V1FrameSchedule maps a contiguous output grid to real presentation times already inside the selected source clips. At 60 fps one slot is exactly 100,000 ticks. The frame selection holds the latest eligible source presentation for that slot and never interpolates or crosses the cut to a different source span. The last slot starts strictly before the logical end. An interval with no output slot is rejected.
- The same clock models 48 kHz PCM in integral 125-tick sample frames. At each video grid interval there are 800 audio sample frames. Each clock derives its positions from an index rather than adding rounded microseconds. Keep PCM trims and transitions on this shared output timeline and verify marker timing again after AAC encode.
- V1EncodedCadence and OutputPacing.auditGhostV1 are opt-in publication checks. They inspect ordered muxed video timestamps, allow one microsecond of demux rounding and require the exact grid frame count. Existing A/V endpoint/gap checks remain in place. The strict check does not qualify sample-level sync or encoded picture content.
- The existing Media3 FrameDropEffect limits cadence while preserving selected input timestamps. It is kept for existing workflows. To enable V1, the approved surface renderer must emit the scheduled frames on the exact output PTS, preserve the requested display ratio without crop or stretch, and satisfy independent encoded frame and audio checks. The pre-integration clock and gate are ready. A strict 60 fps native writer has not been connected.
- Probe the source decoder at **coded** width, height, MIME and 120 fps, and probe the encoder separately at intended output geometry, 60 fps and bitrate. Capability APIs report advertisement. Actual hardware decode, pixel output, encode fallback and sustained throughput must be measured. Preserve visible aspect when mapping coded rotation to the output canvas. If codec constraints require a different render format, report it for explicit selection.

### Ownership, cancellation and local history

The native scanner, existing preview and export remain the owners of their own lifecycles. V1MediaWorkspace is for new exclusive stages only. It uses the app's media mutex, honors export priority and coroutine cancellation, checks thermal/memory/storage pressure and leases one app-private work directory. Its progress uses real completed units and optional totals. Stage code closes its codecs and buffers before returning. It must promote persistent outputs out of the work directory before it exits. Do not nest existing scanning or exporting inside this lease.

Export now publishes cancellation and its first reason together. Callback registration races resolve once. Coroutine cancellation awaits Transformer teardown on its looper before the caller removes inputs or releases the media lease. Cancellation still stops at native call boundaries when a platform call is in progress.

CreativeHistoryStore is a versioned, atomic, no-backup local store for committed edits. It keeps the most recent 512 entries across policies and supports per-policy query and per-project removal. A stable operation ID makes a retry idempotent within the retained window. It stores project/revision, recipe, policy version, lane and recording time. It stores no source media or personal filenames. Use one store instance per app process. Log only successfully committed native edits. A future scheduler must perform idempotent post-commit logging and call history removal at project deletion if the data policy requires it. No 70:30 selection policy or application call site exists yet.

## Risks and mitigations

| Risk | Mitigation and remaining measure |
|---|---|
| High-rate Decoder/GPU/encoder contention | Run one heavy stage with hardware preferred. Keep borrowed frames scoped and avoid duplicate pixel decode if the approved contracts can explicitly share data. Measure native stage throughput, peak PSS and dropped frames. |
| Rotated or VFR sources and PTS precision | Retain the native clock and original display transform. Check every clip boundary against actual frames. Use rotated AVC/HEVC and discontinuous VFR fixtures. |
| High output resolution cannot encode at 60 fps | Use an exact geometry/rate/bitrate probe and refuse silent reductions. Measure output resolution, aspect, bitrate, timestamp cadence and decoder/encoder identity on the target. |
| Long audio buffers and storage pressure | Reuse the existing bounded PCM mixer and storage reserve. Break up large jobs at existing progress/cancellation checkpoints. Check native output and end-to-end A/V timing. |
| LUT, motion and temporal compatibility | Require the final exact transfer function, axis conventions, scene/temporal state, blend position, history and parity fixtures. Existing switches or presets carry their original semantics. |
| Interrupted jobs or reinstallation | Native job temporary files use leased storage and atomic output promotion. Check FGS timeout and cancellation paths on-device. Use the same APK signing key when installing over a data-bearing build. |

## Remaining inputs and exact integration sequence

1. Supply the consolidated release identifiers and asset digests plus independent reference vectors for input/output pixel and timing formats. Keep CounterNet V3 fixed. Confirm HUD and POV ownership semantics and CounterTimeline abstention/protection behavior before writing any new adapter.
2. Supply the approved EditNet and ELT operations, evidence precedence, protected intervals, decision schema and treatment of failed or uncertain observations. Bind these to the existing project revision and immutable plan envelope. Run the existing evidence, PTS and preservation tests before export wiring.
3. Supply ColorNet Rich Colors, directional blur and AudioNet contracts and test outputs. Specify RGB/transfer and LUT interpolation, blur direction and temporal sampling, PCM format, gain/trim and sample offset. Bind the modules without guessing unavailable operations.
4. Connect the native 60 fps surface writer to the prepared timeline and 48 kHz audio clock. Qualify the actual MP4 against the strict grid gate and decoded markers, including no false source shifts at adjacent clips.
5. Define the policy version, commit point, history scope and variation accounting before connecting the 70:30 scheduler. Keep history independent from aborted jobs.
6. Run the end-to-end native suite on the iQOO Neo 10 using short verified and unseen long recordings, both 60/120 fps, rotated/VFR AVC and HEVC. Check actual preview and numbered test frames against the render, validate AAC sync, and exercise resource interruption, cleanup and retry. Only enable qualified capabilities after this pass.

## Verification

Local JDK 21 and Android SDK 36 checks passed on the integration configuration with Small0 and device diagnostics enabled. The full JVM and Robolectric suite ran 149 tests with zero failures or skips, including 11 new tests. The existing Step 56 fixture suite passed. Debug and release Kotlin compiled. The static offline policy and the frozen model hash check passed. A workspace disk limit interrupted an earlier test attempt. The reported successful full suite used isolated RAM-backed temporary storage with the same tests and dependencies. iQOO Neo 10 runtime qualification is still pending.

## Reproducing verification

The existing CI workflow checks the frozen model at source and in the integration APK, runs the full JVM suite and lint, checks native packaging, and signs and publishes the same debug APK that it validates. Previously the workflow rebuilt a second debug APK solely for publication.

```sh
python3 .github/scripts/policy_check.py
./gradlew :app:testDebugUnitTest :app:compileReleaseKotlin -PghostBeatThis=true -PvyomynDiagnostics=true
./gradlew :app:lintDebug :app:lintRelease :app:assembleDebug -PghostBeatThis=true -PvyomynDiagnostics=true
```

Run the documented native qualification separately. JVM tests of cadence and sample counts validate deterministic math and bounds. They do not establish Android rendering parity.
