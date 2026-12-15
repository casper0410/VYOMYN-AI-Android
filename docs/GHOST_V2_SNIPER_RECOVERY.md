# GHOST v2 sniper montage recovery

The recovery adds five capabilities to the existing offline Sniper path. It starts from diagnostics checkpoint `b5ab94aa3bdf23e5d9fc04bf2e404eaa2110ea37` and ships through [Integration PR #8](https://github.com/casper0410/VYOMYN-AI-Android/pull/8). [Consolidated APK PR #10](https://github.com/casper0410/VYOMYN-AI-Android/pull/10) remains on its existing branch. CounterNet, HUDGuard, Adaptive Calibration, SnD ownership checks, Beat This! Small0, DSP fallback, and the Studio screens remain in place. New troubleshooting controls live in the existing diagnostics screen.

## Hardpoint Event 4

The supplied iQOO Neo 10 benchmark used `sniper_hp_1.mp4` with source SHA-256 `0c848a62a7b311d973641da53061129200ca72711fa59019c21b5a937c5bf60f`. Android decoded 25,062 frames, reported 19 automatic anchors and two reviewable events, and produced zero verified sniper impacts. Event 4 was a supported counter increment from 3 to 4. The original montage output files and raw Gemma responses were outside the supplied ZIP.

| Observation | Source time | Evidence and outcome |
| --- | ---: | --- |
| Counter read before increment | 43.207133 s | CounterNet registry. The increment had a valid protection bracket. |
| PCM AAC packet at the expected seek boundary | 42.196833 s | 48 kHz mono. The host replay fed actual decoded samples to the Kotlin detector in 1,024-sample buffers with original presentation timestamps. |
| Earlier acoustic activity | 42.922583 s | On the expected seek phase it qualified first at strength 6.37. Previously it masked the true attack during a 45 ms holdoff. It remains too early to corroborate the hitmarker. |
| Kill-causing attack | 42.956479 s | Rise 39.93 times background, attack 47.65 times background, strength capped at 20. The detector now recognizes the quiet gap and renewed attack. A sample-level clock stabilized the timestamp. |
| Weapon motion | 43.015711 s | Local recoil, 59.23 ms after the attack. The existing strong-red-marker gate permits up to 65 ms. |
| Red hitmarker onset | 43.037311 s | Chroma score 41.4, prior score 0, no scene cut. The visual sampling uncertainty was 13.355 ms. |
| Counter increment | 43.214988 s | 258.51 ms after the attack. The linked evidence scored 90 against the existing acceptance threshold of 80. |

The Kotlin detector verified Event 4 in **10/10 host runs** across five AAC packet starts in both 16-bit and float PCM. The visual pass used 122 decoded frames with the original presentation timestamps and normalized chroma. This reproduces the Event 4 evidence without a production event ID, timestamp exception, or threshold reduction. Missing modalities, competing acoustic impulses, multiple markers for one impulse, nearby unresolved counters and spectator exclusion still use their respective rejection rules. The corrected detector still needs full-replay qualification on the physical phone.

## Feature acceptance matrix

**PARTIAL** indicates positive independent evidence with a remaining product-level check. **NOT VERIFIED** indicates insufficient evidence for the requirement. Execution, a valid JSON response, and a successful mux do not constitute editing acceptance.

| Requirement | Previous implementation and failure | Correction | Independent test and expected behavior | Observed result | Status and remaining limitation |
| --- | --- | --- | --- | --- | --- |
| Identify the kill-causing sniper shot and align it with a suitable beat | The fixed acoustic holdoff suppressed the main attack. Alignment used the later visual hitmarker as its timestamp. The previous device report showed zero verified shots. | Preserve the PCM sample clock, rearm on a separated attack and retain visual and ambiguity checks. Use the verified acoustic tick for arranging music while preserving the counter and marker clocks. Refine strong music onsets against the waveform and verify the cues through the actual WSOLA schedule. | Decode original HP source. Run actual DSP, arrangement, WSOLA and mixer with the verified shot and a controlled 120 BPM soundtrack. Encode and decode AAC, then correlate the shot and locate the identifiable beat. | Host verified Event 4 in 10/10 PCM configurations. On decoded AAC, the controlled beat trailed the shot by **11.8 ms**, down from **31.9 ms** with the earlier cue placement. | **PARTIAL.** The physical decoder, encoder and intended soundtrack still need testing together. Beat matching can abstain when it cannot preserve a supported cue. |
| Selective slow motion | Slow motion required a verified shot, so the benchmark had none. Playback changes used 48 ms steps. | Select a quiet protected-clock gap during buildup first, with a guarded recovery option. Retain unit rate through the attack, hitmarker and counter. | Exercise a verified shot with and without sufficient headroom. Decode a host reference video using the actual Kotlin frame mapping. Expect perceptible retiming and the original clock at the shot. | A 576 ms ramp started at 302 ms in the controlled clip. **23 of 206** decoded video frames mapped to a different source frame during the ramp. | **PARTIAL.** Device review is needed for perceived smoothness and shot visibility. |
| Smooth acceleration and deceleration | The existing compensated ramp was coarse and rarely activated without attribution. | Sample a smooth duration-neutral curve every 24 ms. Share its schedule with Media3 and the gameplay-audio source map. Keep source timing unchanged beyond the ramp and maintain room around cuts. | Verify the rate curve, duration neutrality, distinct slow and fast segments, and decoded output. Expect the protected shot and music to keep the same alignment. | The Kotlin rate test checks a low rate below 0.80× and a high rate above 1.25×. In the decoded host video, distance to the retimed reference was much smaller than to the unretimed reference. | **PARTIAL.** Media3 composition cadence, Android AAC pitch and post-ramp sync still need a phone export. |
| Contextual cuts and appropriate transitions | 17 of 18 clips were approximately 3.27 s. Fixed windows ignored buildup. The successful empty model response disabled all 17 eligible transitions. | Use display-frame motion, scene boundaries, compound action and the verified shot clock for source boundaries. Preserve confirmation brackets and POV guards. Prefer clean cuts outside motivated native pan candidates. | Independently vary motion, camera cuts and counter protection with verified inputs. A full ablation uses the same pin for native and Gemma exports. | Context fixtures change clip boundaries while preserving the protected hull. A controlled native test offered joins at 2.000 s and 5.000 s, chose the first, applied its scope transition, preserved it on abstention, and rejected it with insufficient owned POV footage. | **PARTIAL.** The reference host video isolates frame timing. Transition quality and preview-to-export equivalence need the paired Android files. |
| Scene-aware automatic colour grading | The pinned timeline recreated neutral clips, so the prior 18 clips all remained neutral. | Sample luminance range, saturation and near-neutral cast from actual frame pixels. Blend a small footage-level reference into each clip's correction, protect shadows and highlights, and bind the exact grades into the pinned timeline used by preview and export. | Test warm dark and cool bright footage independently, then inspect decoded host footage with the derived settings. Expect different bounded corrections that preserve shadow and highlight detail. | The controlled tests produce different color matrices and compensate the black-level intercept. The source-driven host video has nonneutral grades. | **PARTIAL.** Decode a device export and compare the same HUD, targets and tonal range with the source and preview. |

The video checks used an H.264/AAC host reference made from original footage, actual Kotlin frame timings, and a CPU application of the renderer's colour equations. Mean decoded pixel error in the ramp was 3.89/255 against the retimed frames and 26.30/255 against the unretimed frames. The black-intercept correction reduced the near-black pixel share from 1.10% to 0.71%, with 0.56% in the corresponding source frames. Near-white shares were 0.19% in the export and 0.14% in the source. I inspected four decoded frames for contrast and HUD visibility. The host test used a generated soundtrack and the production DSP/mix code. I also applied the same Kotlin ramp to gameplay-audio sample placement before encoding the paired AAC. The decoded shot had zero measured sample lag against the source event, with 0.9955 normalized correlation, and the beat offset remained 11.8 ms. Android hardware composition and the phone's display output are separate checks.

## Gemma E4B

The previous physical benchmark initialized E4B on GPU. Both recorded selections explicitly contained empty join and accent lists despite 17 eligible joins. The app accepted the empty JSON. The previous report therefore establishes successful inference and genuine abstention on that input. It provides no evidence that Gemma improved the edit. The earlier prompt identified clip durations and kill counts, and listed eligible effect timestamps. It omitted the purpose of each specific join, neighboring action context and distance from musical beats.

The current input is still text-only. It describes verified and proxy events distinctly, gives timeline locations and near-beat context, and lists guarded transition options. For the Sniper experimental path, Gemma can accept native transitions. The other four capabilities are native and are outside Gemma's writable contract. A valid empty response deliberately preserves the native choices. Parser rejection, runtime failure and genuine abstention are recorded separately.

The consolidated APK includes three controlled E4B cases: a quiet protected action where a cut fits, a rapid sequence followed by a timely scope transition, and two comparable joins with different musical timing. Reports capture the exact prompt, raw response, wall and generation times, prefilter and eligible candidates, accepted decisions and rejection reasons. The native and hybrid exports use the same verified footage, timing, ramps, music and grade. Review their decoded frames at the listed join timestamps to determine whether the model materially improves the cuts. An empty or equivalent model selection can legitimately yield no creative difference.

### Isolated inference results

I ran the checksum-verified Android model artifact with LiteRT-LM 0.20.1 on the Linux CPU backend, with two threads and a 1,024-token context. Each scenario used a fresh conversation. Setup took 12.678 s on the initial run and 21.142 s on the revised run. These times measure host inference and do not predict iQOO performance.

All six responses contained JSON inside a single code fence. The previous strict parser rejected all six. The corrected production parser unwraps a single standalone fence and still rejects prose, additional fences, duplicate IDs, out-of-range IDs and unsupported fields. The three revised responses passed that parser.

| Scenario | Initial decision and generation | Revised decision and generation | Editing assessment |
| --- | --- | --- | --- |
| Quiet HUD hold | Pan, 6.859 s | Abstain, 7.813 s | The revised answer leaves the quiet, unscored join clean. |
| Rapid verified kills | Scope transition, 5.969 s | Scope transition, 6.532 s | Both model decisions protect the kill sequence and mark the change of angle near the downbeat. |
| Beat hierarchy | Both pans, 6.030 s | Strong-downbeat pan only, 11.928 s | The revised answer leaves out the extra off-beat pan. The preferred candidate moved from ID 0 to ID 1. |

The revised cases changed prompt wording and candidate descriptions or ordering. The results establish that E4B can use supplied action and musical timing evidence in these controlled decisions. They do not isolate the effect of one wording change. In the initial cases it made one of three intended choices. In the revised cases it made three of three. The controlled native transition test also produced a protected deterministic edit. The exported Android A/C quality comparison remains open.

**Verdict:** E4B is capable of selecting context-appropriate transitions from supplied metadata. The previous integration underused that capability through sparse context and a parser that rejected the observed response format. The model still sees no visual frames and has no decision rights over shot attribution, beat placement, speed, clip bounds or grading in the experimental Sniper path. No improvement to actual rendered montages has been established. The default Sniper pipeline therefore uses native editing decisions. The existing Normal path and the Sniper comparison retain optional Gemma.

## One physical-device pass

With the consolidated APK on the iQOO Neo 10, select the original Hardpoint replay and a local soundtrack in **Device benchmarks**. The optional E4B import accepts the [pinned model revision](https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/blob/f254b5ba6e36f7d89cc7892e268e9877bc20f0a0/gemma-4-E4B-it.litertlm). **Run targeted Sniper check** scans the source once and renders a short montage centered on Event 4 with a second qualified clip when available. Export the report with videos to inspect the decoded footage and AAC. Assess the temporal relationship between the shot and beat, smoothness and frame cadence, whether the transition improves the cut, HUD and target visibility, and whether preview matches export. The audio path accepts up to 12 minutes. Soundtracks over Small0's three-minute input limit use DSP. A 12-minute replay and the under-five-minute objective still need measurement on the phone. The full SnD ownership audit is outside this reduced acceptance pass.

## Exact isolated Gemma evidence

The model messages below are the complete visible outputs. The IDs refer only to the immediately preceding candidate list.

<details>
<summary>Initial · quiet-hud · 6.859 s</summary>

**Exact prompt**

````text
        Edit a Call of Duty Mobile montage. You receive structured timeline evidence and native effect options.
        Preserve the sight picture, hitmarker, kill counter, and lead-in to each important shot.
        A clean cut is the default. Use motion to connect different actions and place noticeable accents on strong musical cues.
        Leave fast multi-kill sequences readable. Use scope effects sparingly at scope changes. Skip decoration without a clear purpose.
        Effects and their timing are fixed. Return only a JSON object with unique numeric candidate IDs, such as {"ids":[0]}, or {"ids":[]} to abstain.
        Timeline: Normal. 7200 ms. No detected beats. Both events verified.
        Clips:
        Clip 1 from 0–3900 ms: quiet hold, verified kill at 2300 ms.
Clip 2 from 3900–7200 ms: quiet reposition, verified kill at 5900 ms.
        Renderable candidate list:
        0. horizontal pan at 3900 ms. Low motion on both sides. No music cue.
````

**Exact response**

````text
```json
{
  "ids": [
    0
  ]
}
```
````

</details>

<details>
<summary>Initial · rapid-kills · 5.969 s</summary>

**Exact prompt**

````text
        Edit a Call of Duty Mobile montage. You receive structured timeline evidence and native effect options.
        Preserve the sight picture, hitmarker, kill counter, and lead-in to each important shot.
        A clean cut is the default. Use motion to connect different actions and place noticeable accents on strong musical cues.
        Leave fast multi-kill sequences readable. Use scope effects sparingly at scope changes. Skip decoration without a clear purpose.
        Effects and their timing are fixed. Return only a JSON object with unique numeric candidate IDs, such as {"ids":[0]}, or {"ids":[]} to abstain.
        Timeline: Sniper. 5700 ms. Verified shot times and a downbeat at 3310 ms.
        Clips:
        Clip 1 from 0–3300 ms: two verified shots at 1700 and 1960 ms, then scope release.
Clip 2 from 3300–5700 ms: new angle and isolated verified shot at 4750 ms.
        Renderable candidate list:
        0. scope aperture and pan at 3300 ms. Leaves a finished rapid pair, enters a different angle. Downbeat 10 ms later.
1. closing title at 5460 ms. Quiet remainder. No matching beat.
````

**Exact response**

````text
```json
{
  "ids": [
    0
  ]
}
```
````

</details>

<details>
<summary>Initial · beat-hierarchy · 6.030 s</summary>

**Exact prompt**

````text
        Edit a Call of Duty Mobile montage. You receive structured timeline evidence and native effect options.
        Preserve the sight picture, hitmarker, kill counter, and lead-in to each important shot.
        A clean cut is the default. Use motion to connect different actions and place noticeable accents on strong musical cues.
        Leave fast multi-kill sequences readable. Use scope effects sparingly at scope changes. Skip decoration without a clear purpose.
        Effects and their timing are fixed. Return only a JSON object with unique numeric candidate IDs, such as {"ids":[0]}, or {"ids":[]} to abstain.
        Timeline: Normal. 9600 ms. Distinct beat strengths and comparable scene movement.
        Clips:
        Clip 1 from 0–3000 ms: running, verified kill at 1750 ms.
Clip 2 from 3000–6100 ms: active reposition, verified kill at 4800 ms.
Clip 3 from 6100–9600 ms: similar reposition, verified kill at 8150 ms.
        Renderable candidate list:
        0. horizontal pan at 3000 ms. Strong downbeat 9 ms away; safe movement on both sides.
1. horizontal pan at 6100 ms. Nearest ordinary beat is 195 ms away; similar movement.
2. drop shutter at 6100 ms. Verified drop absent. Adds extra visual emphasis atop the same join.
````

**Exact response**

````text
```json
{
  "ids": [
    0,
    1
  ]
}
```
````

</details>

<details>
<summary>Revised · quiet-hud · 7.813 s</summary>

**Exact prompt**

````text
        Edit a Call of Duty Mobile montage. You receive structured timeline evidence and native effect options.
        Preserve the sight picture, hitmarker, kill counter, and lead-in to each important shot.
        A clean cut is the default. Select a transition only when movement bridges the cut or a gameplay change is supported by a nearby strong musical cue.
        If neither is indicated, leave the join clean. An ordinary beat far from the cut does not motivate a transition.
        Leave fast multi-kill sequences readable. Use scope effects sparingly at scope changes. Skip decoration without a clear purpose.
        Effects and their timing are fixed. Return one JSON object with an ids array of unique numeric candidate IDs. Use {"ids":[]} to abstain.
        Timeline: Normal. 7200 ms. No detected beats. Both events verified.
        Clips:
        Clip 1 from 0–3900 ms: quiet hold, verified kill at 2300 ms.
Clip 2 from 3900–7200 ms: quiet reposition, verified kill at 5900 ms.
        Renderable candidate list:
        0. horizontal pan at 3900 ms. Low motion on both sides. No music cue.
````

**Exact response**

````text
```json
{
  "ids": []
}
```
````

</details>

<details>
<summary>Revised · rapid-kills · 6.532 s</summary>

**Exact prompt**

````text
        Edit a Call of Duty Mobile montage. You receive structured timeline evidence and native effect options.
        Preserve the sight picture, hitmarker, kill counter, and lead-in to each important shot.
        A clean cut is the default. Select a transition only when movement bridges the cut or a gameplay change is supported by a nearby strong musical cue.
        If neither is indicated, leave the join clean. An ordinary beat far from the cut does not motivate a transition.
        Leave fast multi-kill sequences readable. Use scope effects sparingly at scope changes. Skip decoration without a clear purpose.
        Effects and their timing are fixed. Return one JSON object with an ids array of unique numeric candidate IDs. Use {"ids":[]} to abstain.
        Timeline: Sniper. 6200 ms. Verified shot times and a downbeat at 3310 ms.
        Clips:
        Clip 1 from 0–3300 ms: two verified shots at 1700 and 1960 ms, then scope release.
Clip 2 from 3300–5460 ms: new angle and isolated verified shot at 4750 ms.
Clip 3 from 5460–6200 ms: quiet continuation of the same hold.
        Renderable candidate list:
        0. scope aperture and pan at 3300 ms. Leaves a finished rapid pair, enters a different angle. Downbeat 10 ms later.
1. horizontal pan at 5460 ms. Quiet follow-through into a similar view. No matching beat.
````

**Exact response**

````text
```json
{
  "ids": [
    0
  ]
}
```
````

</details>

<details>
<summary>Revised · beat-hierarchy · 11.928 s</summary>

**Exact prompt**

````text
        Edit a Call of Duty Mobile montage. You receive structured timeline evidence and native effect options.
        Preserve the sight picture, hitmarker, kill counter, and lead-in to each important shot.
        A clean cut is the default. Select a transition only when movement bridges the cut or a gameplay change is supported by a nearby strong musical cue.
        If neither is indicated, leave the join clean. An ordinary beat far from the cut does not motivate a transition.
        Leave fast multi-kill sequences readable. Use scope effects sparingly at scope changes. Skip decoration without a clear purpose.
        Effects and their timing are fixed. Return one JSON object with an ids array of unique numeric candidate IDs. Use {"ids":[]} to abstain.
        Timeline: Normal. 9600 ms. Distinct beat strengths and comparable scene movement.
        Clips:
        Clip 1 from 0–3000 ms: running, verified kill at 1750 ms.
Clip 2 from 3000–6100 ms: active reposition, verified kill at 4800 ms.
Clip 3 from 6100–9600 ms: similar reposition, verified kill at 8150 ms.
        Renderable candidate list:
        0. horizontal pan at 6100 ms. Nearest ordinary beat is 195 ms away. Similar movement on both sides.
1. horizontal pan at 3000 ms. Strong downbeat 9 ms away. Safe movement across a change of action.
````

**Exact response**

````text
```json
{
  "ids": [
    1
  ]
}
```
````

</details>
