# GHOST v2 multimodal creative comparison

This work builds on `88e32cba71d1cfd998f59366556df1a15f4ef0bc`. The later reference measurements on `integration/ghost-v2` are retained. PR #8 remains the integration PR.

## Android experiment

Use **Device benchmarks → Run targeted Sniper check** in the diagnostics build. Import the original Hardpoint reference, the same local soundtrack for all variants, and the pinned E4B model. Run once. The runner shares one calibrated scan and writes separate files for three configurations.

| Variant | Inputs | Editing authority |
| --- | --- | --- |
| A native | Native detector, source presentation times, measured scene and soundtrack evidence | Existing native decisions |
| B text Gemma | Existing guarded option descriptions and mapped music metadata | Existing effect selection |
| C multimodal Gemma | Timestamped JPEGs, verified visual and acoustic anchors, counter evidence, scene statistics, motion and mapped beat strengths | Bounded cut deltas, requested beat, compensated ramp parameters, transition style and strength, and scene-grade amount |

The run selects a short source-identical protected subset using the existing HP diagnostic. Use the original HP fixture because its independent shot timestamp is already established. The production routes, saved projects and approved UI remain in place while this experiment is qualified.

Each storyboard uses at most nine aspect-preserving thumbnails, with the long edge capped at 384 pixels. Frames come from display-order MediaCodec samples aligned to the scanner's exact microsecond index. The storyboard labels the native anchors and the purpose of each sampling point. Scope-in and scope-out remain observations for the model to describe. The prompt never receives player-identifying labels, fabricated counter or shot timestamps, raw paths, or the full recording. Music placement uses native audio analysis. Raw audio has its own modality probe because soundtrack timing must come from the native clock.

## Decision validation

- Each clip edit is bound to the media digest, evidence digest, model hash and editorial revision. Responses may abstain. Malformed or out-of-range parameters are rejected.
- Native cut requests use source-frame snapping, retain existing grouped events and respect protected counter and shot brackets, source order, scene boundaries and POV ownership. Requested cuts are limited to 180 ms per edge.
- Beat requests reference a measured native cue. Native SniperSync may decline it and checks the final cue against the same WSOLA scheduling used to render audio. A request cannot make a counter proxy into a shot.
- Ramps use duration-neutral compensation, leave verified shot and counter windows at unit speed, and share a source-time map for audio and video. Unsafe proposals retain existing native behavior.
- Joins require the existing source and protection guards. Scope transitions require qualified native context. Grade strength can vary from neutral to the measured native correction, preserving its tonal limits.
- C runs GPU inference with the GPU vision encoder first. Recoverable failures may retry on CPU with the same images. A missing model, low-memory gate, decode failure, invalid plan or abstention is reported. The comparison never labels a text-only fallback as C.

Only the benchmark route enables C. Valid JSON and a packaged runtime are prerequisites. Creative quality needs playback evidence.

## Qualification procedure

Run the explicit instrumentation methods in `GemmaRuntimeProbeTest` after locally importing the pinned model. Use the default CPU backend and then rerun with `-e gemmaBackend gpu`. Image-order tests are controlled input swaps. The audio experiment uses generated beeps with no speech. A GPU exception is a measured backend failure for that configuration. The general APK CI is separate from these device tests.

Save the device report with videos. The stage report includes planning and export time, capped frame counts, accepted and applied decisions, and sampled process PSS and Java heap. PSS excludes a dedicated GPU memory measurement. Compare the decoded MP4s with variant labels hidden and the same output settings. Specifically inspect whether the shot aligns with the actual encoded music beat, the ramp preserves timing and looks smooth, cuts preserve the engagement, transitions suit the visual context, and grading keeps targets and the HUD legible. A repeated or visually equivalent result is a valid outcome. Keep the native default unless actual playback establishes an improvement.
