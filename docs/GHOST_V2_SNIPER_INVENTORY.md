# GHOST v2 • Sniper Montage technique inventory

**Phase 1 approval request · 14 December 2026**
Reviewed Android revision [2f4ee75](https://github.com/casper0410/VYOMYN-AI-Android/tree/2f4ee75a144abfa8f8060d8a155b10a00ae77a39). Analysis and proposed interfaces only. The application's UI and Normal Montage remain unchanged.

## Decision requested

Approve **S1–S6** as the first native slice. Reuse existing music cues and protected windows, then add a short camera impulse, a directional or radial blur envelope, a parameterized aperture, a restrained light response and a coherent color treatment. Let the director select **none**. No single effect or sequence is required.

The most useful reference is **C** for pacing. Long, readable passages make its very short changes feel decisive. **A** demonstrates strong alignment with low-frequency accents, though its white peaks hide detail. **B** demonstrates how to move the picture without moving every graphic on screen. Preserve that separation. Avoid importing the creator's branding, phrase order, overlays, interface art or exact animation.

**Reserve S7–S13 for a second decision.** S14 is a consumer of the separate Colab timing work. S15–S16 are optional editorial techniques with special risks. No new time remapper, AI inference, model downloads or effect renders were used for this inventory.

## Source key and inspection coverage

| ID | Supplied file | Stored picture | Frames at 30 fps | Video / audio duration, s |
|---|---|---|---:|---:|
| A | VID_20261214_092607_323.mp4 | HEVC 1280 × 722 | 751 | 25.033 / 25.134 |
| B | VID_20261214_092531_303.mp4 | HEVC 1280 × 720 | 602 | 20.067 / 20.209 |
| C | Video-24957.mp4 | H.264 720 × 1280, viewed 90° counterclockwise | 817 | 27.233 / 27.352 |

All **2,170 frames** were decoded in presentation order, checked against individual timestamps and measured. The separate private evidence bundle contains every frame as indexed thumbnails, frame metrics, mixed-audio measurements and 67 selected visual landmarks. I inspected overview strips and dense windows around the changes. Classification of visual intent is manual and selective. This is not an independent semantic annotation of every frame. The two modes are a product requirement, not a claim that Android already exposes them.

Times below are seconds from the first displayed frame. Frame numbers are zero-based. Each frame spans 33.333 ms. Absolute audio offsets finer than a frame describe numerical alignment, not sub-frame certainty. In-game graphics, player camera motion, capture artifacts and effects are already composited. Only the visible result is observable. The implementation, editable parameters and compute estimates below are engineering proposals.

## Technique inventory

**Cost key** at 1080p, estimated only. L means timing arithmetic, a matrix or a few operations in an existing shader. M means multiple samples per pixel, a small cached layer, or one extra pass. H means multiple passes, separate sources or new composition infrastructure. No iQOO Neo 10 latency, memory or thermal results are implied. “Partial” can mean a primitive exists elsewhere in the editor but is unavailable on a validated GHOST revision.

### First approval group

| ID and evidence | Visible or measured behavior | Proposed native execution and specific controls | Android reuse and cost |
|---|---|---|---|
| **S1 Musical accents and breathing room** · A 3.867, 7.833, 13.100 · B 2.867–4.667 · C 15.800–17.700 | A peaks close to bass maxima. B changes perspective twice at roughly 0.9 s intervals. C stays legible through a long passage with small changes. | Select an existing mapped cue or no cue. Use cue ID, accent type, preferred phase offset, allowed error and visual density. Rank safe opportunities by musical phrase, source movement and previous treatments. Leave unmatched actions alone. | Partial. BeatSync and Direction provide cue and join logic. Phrase-aware choice and post-warp binding need verification. L. |
| **S2 Short camera impulse and recovery** · B 12.900–13.133, 13.600–13.767 · C 24.800–25.067 | B briefly lurches with a soft diagonal image, then settles. C rapidly pulls out around a central feature. Translation, scaling and blur can look like shake. | Compose one pivoted matrix from normalized translation, zoom, roll, attack, return, optional overshoot and easing. Derive direction from the director or measured screen motion. Limit crop and return to identity. Avoid continuous jitter. | Partial. Generic shake and zoom pulse are clip-start oscillators. Reuse matrix math, add event-relative control. L. |
| **S3 Directional smear and radial pull** · A 5.100–5.267, 9.767–9.967 · B 10.167–10.300 and 10.667–10.767 · C 15.367–15.533 | Horizontal and diagonal softening alternate with rays converging on a point. B's cyan graphics stay relatively sharp through a vertical smear. | Directional or center-relative multi-tap resampling with angle, pivot, signed travel, radius as fraction of short edge, tap limit, envelope and clear-center radius. Blur only the permitted picture layer. Never sample across an unapproved cut. | Partial. GHOST has horizontal join blur and an edge plate. General editor has Gaussian blur. Arbitrary vector and radial paths needed. M. |
| **S4 Scope-shaped aperture and match cut** · B 0.733–2.067 · A 3.733–4.033 · C 18.467–18.667, 19.267–19.533 | B contracts into a floating circular picture on black and expands rapidly into a different view. A and C show centered silhouette changes. Some are native gameplay. | Animate an aspect-correct circle or rounded polygon with center, radius endpoints, feather, separate image scale, matte color, opening/closing duration and optional join ID. Match the visible center across a validated cut. If geometry is uncertain, omit the matte. Never redraw gameplay UI or manufacture a second viewpoint. | Partial. Existing ellipse masks and scale math, new animated aperture and center binding. M for a single picture. Defer live dual-source matching. |
| **S5 Exposure and focal light** · A 3.867–4.000, 7.833–8.000, 13.100–13.233 · B 5.533–5.767 · C 1.433–1.600 | A has near-white peaks and a brief streaking decay. B alternates dark and bright pictures. C shows a localized luminous burst that may belong to the source. | Prefer a local soft highlight, subtle shadow dip or no accent. Set center, radius, exposure delta, knee, tint, attack and release. Suppress if the input is already bright, contains a strong native effect, or would create repeated high-contrast flashes. Do not duplicate full-white strobing. | Partial. Color transforms and opacity exist. Local response and flash-risk guard needed. L for gain, M for localized glow. |
| **S6 Consistent color and selective contrast** · A 3.267–5.600 · B 7.967–11.000 · C 0.100–3.600 and 17.733–20.000 | A favors deep red shadows and bright neutrals. B uses a muted world with vivid cyan and pink. C preserves cool blues against warm accents across different environments. | Use a per-sequence color matrix or licensed/generated LUT with exposure, saturation, shadow tint, hue protection, highlight roll-off and blend. Ease adjustment around protected intervals and skip unsupported transfer functions. Treat visible game colors as source content. | Partial. Matrix, LUT and shader filters exist. Needs guarded, shot-consistent scheduling. L–M. |

### Optional and dependent techniques

| ID and evidence | Visible or measured behavior | Proposed native execution and specific controls | Android reuse and cost |
|---|---|---|---|
| **S7 Horizontal streak bridge** · A 5.733–5.933 · B 6.433–6.633 | Red luminous bands of different lengths bridge scene changes, thickest near the middle. | Animate procedural narrow bands over one approved join using direction, count, width, travel, opacity, palette and tail. Use a stable layout with variable density and keep the center clear. | Partial. Existing slash sprites, shutter and compositor. New band geometry. M. |
| **S8 Optical warp and color separation** · A 7.033–7.233 and 14.967–15.133 · B 11.067–11.333 | A bends straight edges around a changing center. B has offset colored contours and a visible ripple across the cut. | Brief bounded UV distortion, chroma offset and edge reflection. Parameters include pivot, curvature, wavelength, displacement, direction and channel separation. Retain clean center and identity at both ends. | Partial. Existing horizontal chromatic pass, no verified timed warp. M. |
| **S9 Luminous contour reveal** · B 7.133–8.200 | Bright scene reduces to red-white contours on near black, then image detail returns in another scene. | Downsample luminance, derive gradient magnitude, gate with soft threshold, tint and blend back with base detail. Optional glow at half resolution. Controls include threshold, softness, glow radius, edge color and base mix. No segmentation assumption. | New contour pass. H with bloom, M without. |
| **S10 Independent graphic layer** · B 8.033–11.100, especially 10.200 | Cyan peripheral graphics remain readable during vertical picture movement. Unknown whether they were recorded or added later. | Composite original abstract line art after image transforms. Controls include safe edge, anchor, scale, opacity, parallax and dwell. Skip if source HUD is busy. Avoid fake game telemetry. Baked graphics cannot be separated reliably. | Partial. Existing premultiplied art texture and side placement. M. |
| **S11 Perspective typography** · A 1.400–3.200, 6.633–7.100, 14.667–16.333 · B 2.067–4.600 | Staggered letters and changing emphasis, circular words in A, and a receding floor-like text plane in B. Foreground occlusion is plausible but unproven. | Cache original, licensed glyphs and animate along a path or perspective quad. Parameters include text asset ID, glyph delay, baseline curve, tilt, depth, scale, palette and exclusion zones. Omit when no safe region exists. No automatic transcription or subject cutout in scope. | Partial. Static side titles and Canvas art exist. Glyph timing and perspective are new. M, H for true occlusion. |
| **S12 Floating view and panel handoff** · A 0.000–1.800 and 11.833–13.100 | Multiple tilted views converge on one illuminated rectangle. A later vertical handoff moves between framed scenes. | One live video quad with optional cached edge stills, border feather, glow, tilt, perspective and travel. Use only at legible scale. Multiple moving views require independent decoding and are deferred. | Partial. Existing join plates and compositing. New quad treatment M, live multi-view H. |
| **S13 Particle field and reveal** · A 0.000–1.000, 13.200–14.033 | Sparse points provide depth. A dense warm cloud briefly hides the image before resolving. | Reuse a small original sprite atlas, analytically advance positions from time. Set origin, direction, spread, density, lifetime, speed, tint and exclusion region. No randomness in editorial selection. Avoid dense center occlusion. | Partial. Star and slash sprite support, no general particle system. M with a bounded instance count. |
| **S14 Speed contrast and apparent slow motion** · C 4.033–5.967, 6.133–6.467, 10.967–12.200, 15.800–18.133 · B 11.433–11.933, 12.567–13.067 | Long low-change passages precede much faster motion. The frame stream alone cannot distinguish source movement, retiming, optical interpolation or a digital zoom. | Consume only the approved Colab time-map contract when available. Reference a validated timing window or map ID, preferred phase, speed intent, asymmetry and return point. Do not implement a parallel curve solver. Keep source clocks and music mapping intact. | General editor has speed curves. Protected GHOST path unqualified. L for map access, decode cost unmeasured. Blocked on separate work. |
| **S15 Black punctuation and sound bridge** · C 12.233–12.533 · A 18.267–21.000 · B 15.667–16.500 | C cuts to black for nine frames while sound continues. A and B move through dark branded tails. | Only use an independently approved empty gap, end card or safe fade. Parameters include duration, fade shape, opacity floor and independent audio continuation. Never conceal protected source frames or insert arbitrary time. | Fade support exists. Empty-gap approval and explicit sound bridge need validation. L. |
| **S16 Pose hold versus freeze** · C 25.600–26.400 · A 18.667–19.967 · B 19.433–19.967 | C is nearly still but still changes. Exact repeated pictures are on black or end cards. No confirmed gameplay freeze in these exports. | Prefer holding the existing shot. For a future intentional still, require explicit source PTS, duration, safe region and audio policy on an approved timing map. Avoid inventing missing motion. | General TimelineEditorEngine supports a freeze image. No automatic freeze proposed. L–M plus cache. |

## Timing evidence and limits

### Motion and exposure

- **B aperture.** At frames 27, 35, 43, 51 and 57 (0.900, 1.167, 1.433, 1.700 and 1.900 s), the approximate visible horizontal span falls from 229 to 195, 169, 159 and 155 pixels on a 320-pixel analysis image. That is roughly 72%, 61%, 53%, 50% and 48% of the width. By frame 59 the span rises to about 247 px. This is evidence for a decelerating close followed by a much quicker release. The proxy counts non-dark pixels above 12 in the central four rows, excluding the rightmost 60 columns to reduce branding interference. It is not a fitted lens model. A falling-slope ease-out and separately timed expansion are reasonable hypotheses to test.
- **A light envelope.** At frames 116–120 mean display luma moves through approximately 247, 210, 161, 120 and 104 on an 8-bit scale. Around 92% of the first frame exceeds 235. Frame 393 reaches about 250 and 95% above 235. The shape is informative. Reproducing the intensity would be an avoidable visibility and photosensitivity risk.
- **B settle.** At frames 388–394, mean absolute luma change versus the previous frame falls through 62, 57, 38, 27, 23, 18 and 12. B 306–312 falls through 63, 22, 21, 13, 11, 11 and 8. Different attacks can share a quick return to readable footage. A damped translation or blur envelope is plausible. These are not measured camera velocities.
- **C pacing.** Median frame change is 3.55 in frames 121–179 versus 36.34 at 184–194. It is 2.64 at 329–366 and 3.14 at 474–531 versus 20.51 at 532–544, where a scene change contributes. Frames 766–792 have median change 1.95. Brightness, compression, motion and cuts all affect this metric. No original source PTS correspondence is available for a true playback multiplier, acceleration curve or interpolation method.
- **Exact holds.** Full-size decoded frame hashes show identical runs in A 560–599, 606–630 and 730–750, B 583–599, C 367–368, 372–375 and 807–810. These are tail or blackout pictures. A re-encoded freeze with noise or overlays could evade this test. No reliable claim of optical-flow slow motion, rotoscoping, post-added shake or specific plug-ins follows from these files.

### Sound and picture

The audio is a final mix, with no isolated music stems. I measured both low-frequency magnitude and broadband spectral attacks. The two measurements often disagree. Keep both kinds of cues separate. Onsets can include game audio, vocals and effects. Audio extends beyond video by about 101, 143 and 118 ms respectively. Both streams start at zero. I did not stretch them to fit or assume a constant correction.

| Reference | Visual time and event | Nearby measured audio event | Audio minus picture |
|---|---|---|---:|
| A | 3.867 white peak | 3.885 bass | +18 ms |
| A | 5.800 horizontal bridge | 5.845 bass | +45 ms |
| A | 7.833 white peak | 7.845 bass | +12 ms |
| A | 9.800 radial pull | 9.800 bass | 0 ms |
| A | 11.833 panel returns | 11.850 bass | +17 ms |
| A | 13.100 white peak | 13.110 bass | +10 ms |
| B | 0.733 change to aperture | 0.705 spectral attack | −28 ms |
| B | 2.867 / 3.767 / 4.667 perspective changes | 2.770 / 3.690 / 4.585 attacks | −97 / −77 / −82 ms |
| B | 9.200 background movement | 9.185 attack | −15 ms |
| B | 10.200 vertical smear | 10.200 attack | 0 ms |
| C | 12.233–12.533 blackout | RMS mean 0.208, normalized full scale | Sound continues |
| C | 15.400 bright smear | 15.465 attack | +65 ms |
| C | 19.600 exposure peak | 19.605 attack | +5 ms |
| C | 24.900 pullback | 25.055 attack | +155 ms |

**Rhythm.** A shows a strong bass recurrence around 1.33 s and a secondary one near 0.66 s (roughly 90–91 BPM if the shorter interval is a beat). B has a 0.23/0.46/0.915 s attack family (about 131 BPM at 0.458 s). C has a low-band recurrence near 0.85 and 1.695 s (about 71 BPM or double-time 141). These are pulse interpretations, not ground-truth tempos. B's three perspective changes lag nearby attacks by about 85 ms on average. An effect can begin near an attack and reach its largest displacement later.

**Selection bias.** Among 26, 22 and 19 hand-selected picture landmarks in A, B and C, respectively, 16, 6 and 2 fell within 50 ms of a qualifying bass maximum. Corresponding counts for spectral peaks were 10, 8 and 5. These are descriptive counts on selected frames. They do not measure sync accuracy or prescribe a phase offset. C's contrast and motion continuity matter even where a prominent bass maximum is distant. Do not quantize every event.

### Measurement method

FFmpeg decoded each full video and separate stereo AAC track. Video PTS matched frame index divided by 30 to within one microsecond. Frame metrics use area-scaled 320 × 180 RGB images, display luma 0.2126 R + 0.7152 G + 0.0722 B, neighboring pixel variation and frame-to-frame mean absolute difference. Statistics are display proxies, not calibrated brightness. The separate review bundle includes 90-frame pages and CSV tables.

For analysis only, mix down to mono at 24 kHz. Use centered 40 ms Hann windows with 5 ms hops and zero padding at the ends. Bass is the Euclidean norm of FFT magnitudes at 50–150 Hz. Spectral flux is the mean positive first difference of log(1 + 2 × magnitude). Bass peaks use 300 ms minimum spacing and 16% of track maximum prominence. Flux peaks use 90 ms minimum spacing and prominence equal to the track's 65th percentile of flux. Nearest peaks are reported even when far apart. Rhythm estimates use autocorrelation after subtracting a 201-hop moving mean over the active section (first 18.43 s A, 16 s B, full C). This analysis does not replace Android BeatSync.

## Native integration plan for approval

### Why a separate validated effects plan is necessary

The current protected montage path calls [EditNet.verifyTimeline](../app/src/main/java/com/vyomyn/ai/ghost/edit/EditNet.kt#L191). It requires exact reconstructed clip equality, matching revision and source, and empty text/image overlay lists. Adding Pro Studio keyframes or overlay objects directly to those clips would fail validation. Preserve that invariant.

1. **Bind, then propose.** Keep Normal Montage on its current path. A Sniper Montage request may supply a separate plan keyed to the immutable approved revision, source and evidence hashes, music arrangement, output clock and optional approved timing-map digest. Missing plan means existing behavior. A stale plan is rejected and cannot decorate a different timeline.
2. **Director inputs.** Supply available shot and join IDs, safe windows, protected events including unresolved brackets, BeatSync cue positions on the arranged soundtrack, composition evidence where known, previously selected effects, requested direction and optionally reference characteristics. Unknown scope geometry stays unknown. CounterNet is a counter detector. It does not locate a scope or determine the exact impact instant.
3. **Director output.** Gemma 4 E4B via LiteRT-LM will choose zero or more typed intentions. The native layer should not infer action type from a counter alone. No new model is required. This review does not assert that Android E4B inference has been integrated or qualified.
4. **Validate timing.** Use 6 MHz integer ticks and half-open intervals. One reference frame equals 200,000 ticks. At 60 fps one output frame is 100,000 ticks. Preserve durations in real time. Validate every touched source frame, transition handle and sampled neighbor against the pinned edit and source PTS. Do not import frame indices from these videos. Never cross a protected bracket, change candidate status, or create fake gameplay. Omit the effect when safe placement is impossible. If a proposed impact is itself guarded, clean gameplay wins.
5. **Composite once.** Use the same immutable compiled instructions for preview and export. Proposed order is existing approved time map → picture transform and image sampling → color and light → permitted mask or edge blend → independent graphics. Test for the safe region before sampling. On any protected interval bypass new effects, including grades and graphics. Preserve current audio, thermal, cancellation, bounded-buffer and storage protections. Avoid extra decoders, frame histories and full-resolution intermediates in the first slice.
6. **Reuse rather than stack.** On an existing join, retain the approved smoothing or replace its visual treatment in a separately validated plan. Never double-apply camera or exposure accents. The director receives an effect history and an option to leave the passage untouched. No mandatory motif, minimum effects count, fixed beat sequence or randomized selection.

### Draft contract for GHOST

| Field | Semantics |
|---|---|
| mode, version, binding | Explicit Sniper mode, versioned capability set and revision, source, evidence, music and optional timing-map identity. Reject mismatches. |
| intentId, techniqueId, purpose | Unique request, supported technique and concise editorial reason. Empty list is valid. |
| windowId, optional joinId, anchor | A permitted span or join plus optional mapped musical cue or source observation. No unbounded arbitrary frame positions. |
| preferredOffsetTicks, attackTicks, releaseTicks | Signed offset and nonnegative durations from the anchor. Durations are never end-frame indices. The native layer calculates start, peak and exclusive end. |
| strength, pivot, direction, easing | Strength in [0,1], normalized position in display orientation, optional normalized vector and a supported interpolation type. Native safety and crop limits take priority. |
| parameters | Typed controls from the inventory. Require finite values and matching technique. Reject unknown fields, unsafe intensity, invalid geometry and missing handles. No arbitrary code, shaders or model-generated URLs. |
| timingMapId | Optional read-only link to an approved retiming result. With no binding, preserve current timing. Never compile a competing speed ramp. |
| native result | Accepted, adjusted or omitted, reason, resolved tick range, source support IDs, cue offset, applied parameter bounds and plan digest. Keep decisions auditable. |

### Existing files to reuse

- [Direction.kt](../app/src/main/java/com/vyomyn/ai/ghost/creative/Direction.kt) maps protected intervals and schedules a small set of existing effects. Its current fixed opening, closing and shutter choices do not define the new director's creative vocabulary.
- [CreativeFrames.kt](../app/src/main/java/com/vyomyn/ai/ghost/creative/CreativeFrames.kt) and [GhostEffect.kt](../app/src/main/java/com/vyomyn/ai/media/effects/GhostEffect.kt) prepare edge plates, perform horizontal reflected sampling and blend Canvas graphics. Extend only the Sniper plan after approval.
- [VyomynMediaEffects.kt](../app/src/main/java/com/vyomyn/ai/media/effects/VyomynMediaEffects.kt) provides transforms, keyframes, shake, zoom pulse, fades and LUT utilities. [VyomynGlShaders.kt](../app/src/main/java/com/vyomyn/ai/media/effects/VyomynGlShaders.kt) provides Gaussian blur, vignette, chromatic offset and feathered masks. Extract or reuse their math without changing validated clips.
- [BeatSync.kt](../app/src/main/java/com/vyomyn/ai/ghost/beat/BeatSync.kt) supplies musical cues. [MontageAudio.kt](../app/src/main/java/com/vyomyn/ai/media/audio/MontageAudio.kt) links arrangement, existing visual preparation and audio mixing. Verify the final cue clock after music warping before scheduling graphics.
- [TimelineTimeMap.kt](../app/src/main/java/com/vyomyn/ai/domain/editing/TimelineTimeMap.kt) and [TimelineEditorEngine.kt](../app/src/main/java/com/vyomyn/ai/domain/editing/TimelineEditorEngine.kt) demonstrate existing manual time-map and freeze capabilities. No duplicate speed-ramp development is proposed.

### Verification after approval

First test empty plans and Normal Montage parity, stale bindings, unknown geometry, unresolved events, VFR timestamps, overlapping effects and cuts touching either limit of a protected interval. Check that no transform, blur tap, borrowed edge or graphic touches a protected picture. Exercise seek and replay determinism at 30/60 fps and verify shared preview/export plan identity.

Then compare short clean and treated excerpts in motion. Include a clean passage, a scoped silhouette, a dark interior, a bright native effect and a repeated action where the director should be able to abstain. Check center legibility, black borders, crop, abrupt exposure, sound alignment, cadence, memory and thermal behavior on iQOO Neo 10. Effects must justify their presence at playback speed. No isolated effect previews, Android regression claims or professional-quality approval are asserted in Phase 1.

**Approval boundary.** The suggested initial work is S1–S6 only. No application code, app design, inference, new effects or montage output is part of this document.
