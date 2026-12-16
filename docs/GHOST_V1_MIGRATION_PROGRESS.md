# GHOST V1 native migration checkpoint

Baseline: 613874d485cb3d413420aa02203b8b1a3c2b5764 (unchanged).
Branch: integration/ghost-v1-native.

## B — T13 ending fade (host and native synthetic passed; reference parity pending)
- Candidate 18-frame inverse smoothstep, full gain on first frame, black final frame.
- Requires known kill positions and explicit output-frame protection ranges; rejects late kills or any protected tail.
- Opt-in native OES renderer probe compares RGB8 pixels with the unfaded presentation, checks endpoints, and preserves PTS.
- Host tests check every coefficient using an independent polynomial and safety boundaries.
- Existing clean writer remains default. No shipping path or creative lane is enabled.
- Original executable Python T13 source not recovered here; formula is based on the approved migration contract. Reference parity and real-footage qualification remain pending. The synthetic probe is not a substitute.
- Commit 72e586e: host run 49901998476 and native runtime run 49901998495 both passed. No user-installable APK or merge.

## C1 — actual-render variation evidence and history guard (implementation checkpoint)
- Compare every output frame in schedule order using the same source presentation and fixed RGB8 sample grid. Fail closed on missing/mismatched presentations or any changed pixels outside declared safe effects.
- Count actual differences (channel delta >3 for this diagnostic), not selected effects. Require at least 18 changed frames and either two changed blur groups or independently observed ending difference.
- Native T13 probe now compares the clean and fade outputs from the same OES texture over the complete synthetic timeline and must reject fade-only variation (at most 17 changed frames).
- Existing atomic history store gains a measured-variation append guard, tied to stable operation ID, only to be called after committed edit. Tests cover incomplete, unsafe, unchanged, insufficient, and duplicate/reopened history.
- Pending: actual paired blur/ending renders, full-resolution/reference pixel parity, real LK evidence, shipping commit integration, persistent 70:30 qualification with actual rendered outcomes. The >3 RGB8 diagnostic threshold is not a new creative algorithm. No production activation.
- Commit 3094e30: host run 49904578765 and native runtime run 49904578803 both passed.

## C2 — native paired directional blur (implementation checkpoint)
- Opt-in full-raster OES-to-RGBA8 FBO and directional GPU convolution, then actual candidate draw to encoder surface. Compare every paired source frame and independently verify GPU pixels with CPU convolution.
- Uses existing V1Motion kernel, two RGB8 rounding stages and strength blend; clamp border/strength-blend assumptions are explicitly diagnostic until recovered original Python parity. Diagnostic readback is bounded to small synthetic fixture sizes; not a gameplay resolution restriction.
- Native two-group synthetic plan drives established/candidate lanes using the existing selector. Requires 24 actual changed safe frames, two groups, zero protected differences, and persistent stable-ID measured proof after a synthetic committed operation. Output cadence checked independently.
- Does not count 100 repeated synthetic decisions as actual renders. Persistent 70:30 across real render outcomes, real LK, reference blur/border/blend parity, paired fade+blur and shipping integration remain pending. No production activation or APK.
- Commit 3a8be6d: host run 49907176727 and runtime run 49907176722 passed.

## C3 — measured creative scheduling (implementation checkpoint)
- Single-owner scheduler reads persisted actual lanes, renders selected blur recipe against established on matching PTS, binds proof to operation/source/recipe, publishes through a commit callback, then records actual lane. Insufficient variation falls back to a newly rendered established recipe. A failed publication does not enter history. Already recorded operations do not render or publish again.
- Native instrumentation runs ten distinct synthetic codec/GPU operations with history reopened each time, checks seven established and three measured variations (operations 4,7,10), and retries all stable operation IDs without rerender. All ten encoded videos and CSV are transferred for host cadence/ratio verification. Same synthetic fixture repeated; not ten independent gameplay recordings.
- Host-only test covers fallback and publication failure using controlled sample pixels, not native render evidence.
- Commit 26eed0d: host run 49911310579 and native runtime run 49911310586 passed (ten distinct synthetic renders).
- Combined fade/blur, actual gameplay/reference parity, native LK hookup, and shipping project commit/crash recovery remain unqualified. No APK or merge.

## D1 — native dual-HUD scan and calibration foundations (checkpoint)
- Debug-only native YUV crop adapter shares strict BT.601 limited SDR policy, native PTS and unchanged frozen CPU FP32 model. Explicit normalized P1/P2 counter fields map to 500x43 strips. 1080p+ landscape; reuse only same exact upright aspect ratio. Calibrate each placement from corroborated native reads; atomic app-private layout bank, no stored player identity.
- Source-bound player-name selection is independent of counter evidence, checked on every presentation. Unowned/unknown, both HUDs valid, absent HUD and insufficient model margin remain non-kills. Coarse 500ms grid follows supplied observations; dense original presentations inside recovered windows. Coarse disagreements without unique dense support reported unresolved.
- Coverage does not bridge unknown or missing presentations, and transitions require continuous selected-player coverage. Source is hashed before and after. No automatic kill authority. New path not yet wired to Studio UI or resource lease, held-out HP/SnD/Control, native positive/negative fixture execution, color/layout compatibility and throughput remain unqualified. Coarse-only detection of very rapid changes is a known recall risk; do not claim 100%.
- Initial host run 49915277255 failed compilation: Image import and PovRange property names. Corrected to android.media.Image and the existing start/endExclusive tick fields; rerun pending. Host geometry/coverage tests and CI pending. No production activation or APK.

## D2 — guided diagnostics and independent accuracy (implementation checkpoint)
- Existing zoom/pan region preview reused in a debug-only four-step flow: P1 counter, P2 counter, P1 selected-player name, P2 selected-player name. Both counter banks saved only after validation; compatible layout reuses saved banks, per-source player-name selections never persist. Media workspace lease/cancellation, source identity and strict 1080p+ admission preserved. No automatic Studio activation.
- Adaptive windows inspect coarse counter jumps rather than invent missing counts. Independent source-bound scan-truth JSON declares mode, toleranceUs (0–100000), labelled owned intervals and protected kills; one-to-one matching reports misses, duplicates, foreign coverage, missing kill protection and unresolved labelled kills. A positive labelled fixture must pass all; HP/SnD/Control independently still required.
- Android test exercises tagged 1080p native YUV decoding, blank rejection, actual frozen TFLite model load/inference and invalid-calibration rejection. This is a synthetic negative test only. Host tests exercise matcher and rapid-jump window. No real positive gameplay accuracy, full POV, throughput or physical-device claims.
- Host run 49918052671 passed. Runtime run 49918052574 failed in the CI shell harness due to duplicated script content and shell expansion; restored the exact previously passing media parity script and appended one scanner invocation. Corrective host run 49920677084 passed; media instrumentation passed in runtime 49920677254, but scanner admission rejected missing BT.601 metadata. Local FFmpeg reproduction showed only matrix set and no colr atom. Corrected fixture with explicit x264 VUI plus remuxed nclx 6/6/6 limited-range, checked exact container bytes; decoder diagnostic now reports actual color fields without relaxing admission. Corrective host 49924316708 and Android runtime 49924316779 passed (synthetic negative scanner and existing media regressions). Original labelled recordings and calibrated positive strips still needed. No APK release or merge.

## A — offline candidate music frontend (implementation checkpoint)
- Frozen existing phrase planner and exact stereo 48k fitting/mix/AAC remain unchanged. Candidate native Kotlin frontend uses file-backed 48k→22.05k mono polyphase FIR, centered Hann 2048 FFT/512 hop, Slaney 128 mel bands, 80 dB floor, 12 C-based chroma bins, 12 DCT-II MFCCs, RMS and positive mel onset flux. No Python runtime or cloud calls.
- Pinned independent synthetic spectral comparison generated locally using installed Librosa 0.11.0; six frames with 26 values each. Regenerator committed. Tests have explicit numerical tolerances. This validates only same-mono spectral convention, not V5 source decoding/resampling/tempo/beat/normalization parity. Candidate autocorrelation/phase tracker and song-level MFCC z-score are explicitly provisional; old V5 executable and No Lie reference remain missing. V4 found in library is not V5.
- Diagnostics opt-in only for short selected songs; low periodicity returns null and uses original natural-ending fallback. Native instrumentation generates repeated 120 BPM music, exercises actual PCM feature extraction, existing phrase planner, exact sample fit, intro, fade and encoded true peak. Synthetic periodicity and silence host tests added. No production feature activation. Host 49928214471 and Android runtime 49928214451 passed; beat/phrase parity against original V5, real track extension listening, audiovisual beat placement and throughput remain unqualified.

## E1 — combined native synthetic qualification (checkpoint)
- New fail-closed scanner handoff requires independent accuracy gate, retains detected source PTS (never substitutes truth timestamps), includes evidence protection and checks owned coverage. Not a production authority.
- Combined probe uses existing EditNet plan and exact CFR pins, actual Rich Colors grade, common eligible T13 fade (same in both lanes, no variation credit), paired actual blur, offline AudioNet PCM fit/mix/AAC, final mux and true-peak gate before local publication/history. Protect all scheduled bracket frames plus kill guard; existing clean diagnostic path unchanged. Combined probe uses small synthetic raster due to exhaustive readback, not a shipping resolution restriction.
- Emulator synthetic two-group fixture tests common fade, paired measured variation, selected synthetic song trimmed, final mux and persisted history. Host independently inspects the final MP4 PTS and audio sample clock. Existing separate regressions retained. Host 49931407605 and Android runtime 49931407540 passed on 586375e. Motion evidence and anchor fixtures supplied; this is not a calibrated positive scanner-to-render result. No actual music beat alignment to kills, original-reference verification, full-resolution LK/paired fade variation, production transaction recovery, real HP/SnD/Control, or physical-device performance claim. No user APK or merge.

## E2 — actual gameplay candidate path (consolidated checkpoint)
- All five planned synthetic stages passed. Corrected requirements: kill-to-beat synchronization is removed, not deferred; no mandatory five-minute deadline. No new standalone parity package.
- Debug calibration panel now connects actual scanner, independent accuracy handoff, real native LK, full-resolution common Rich Colors/paired blur/T13, native audio fit and final mux through a single media lease. Optional local music; no cloud calls. Output and actual lane history in app-private storage; save via document picker. Scanner remains review-only and independent positive truth is required. The candidate is not yet the production Studio path.
- Full-raster GPU path uses same kernel and weights uploaded as uniforms, bounded programs by tap count; sample both recipes at 96x54 from full-resolution texture and render selected recipe at native resolution. Existing small-fixture exhaustive CPU comparison unchanged. Sampled differences are conservative and not exhaustive full-resolution reference parity.
- Native LK uses actual consecutive retained decoded presentations, fixed prior synthetic settings, no cross-cut or duplicate-source tracks, no injected gameplay motion. No mandatory 720p admission. Native scanner strict color policy remains unchanged. Remaining: independent positive HP/SnD/Control fixtures, full-resolution emulator evidence, real track and reference parity, selective music-based editing (not kill-to-beat), production integration and durable recovery. No APK release or merge.

## Remaining
A native audio frontend; C real rendered variation/history; D calibrated scanner and POV (1080p+, no 720p); E combined pipeline; real HP/SnD/Control and physical device qualification. Preserve all mandatory gates. No model replacement.
