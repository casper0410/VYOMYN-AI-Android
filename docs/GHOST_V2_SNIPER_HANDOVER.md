# GHOST v2 sniper replay handover

The implementation checkpoint is `13b64859efd57e202d92723728568acb0ec43069` on `integration/ghost-v2`, based on `ab41af496c33df3c450efed486f01baf122e247b`. Replay footage and derived pixel and audio files are private workspace inputs. Both complete MP4 downloads matched their Drive SHA-256 checksums. The uploaded ZIP supplied 32 short WAV excerpts and their timing diagnostics.

## Completed changes

- SnD calibration uses the chosen player-name field on every decoded display frame. The scanner records half-open ownership intervals. Counter continuity, highlight boundaries, timing slips, and transition wings all respect those intervals. Older locked evidence requires reanalysis to supply the ownership intervals. HP uses the existing path when the POV lock is unset.
- ShotImpactDetector evaluates a second acoustic attack threshold and searches the full centered red-marker offset grid. Weaker audio requires a strong marker and closer local firing evidence. Scene cuts, competing impulses, unresolved counters, and nonunique shot assignments still cause abstention.
- Auto Studio can use a corroborated shot to place a music beat through the existing soundtrack workflow. Beat planning traces source cues through the WSOLA offsets used to write PCM. Saved version 2 alignments are verified again during the mix. Counter-only observations carry no beat assignment. Gemma E4B remains available for creative choices, and the DSP and Beat This! paths share the same arrangement logic.

## Measured results

Host probes use original replay presentation timestamps, raw-resolution video for shot windows, and the existing CounterNet model. The window counts below measure detector coverage across the 20 supplied HP candidate windows.

| HP measurement | Base | Checkpoint |
| --- | ---: | ---: |
| Windows with an acoustic candidate | 9 | 12 |
| Windows with a red-marker onset | 16 | 18 |
| Windows with a uniquely corroborated impact | 0 | 1 |

For HP event 4, the acoustic attack was at 42.9545 s, local recoil at 43.015711 s, and the red marker at 43.037311 s. The last old counter frame was at 43.207133 s. The first of three consecutive frames reading the new count was at 43.214989 s. The acoustic attack preceded that counter frame by 260.5 ms. The visual marker preceded it by 177.7 ms. HP events 1 and 2 had marker-to-counter intervals of 69.5 ms and 66.9 ms and remained acoustically unresolved.

The DSP host probe used the measured HP impact and a synthetic 120 BPM pulse soundtrack. The accepted cue was 15.1 ms from the impact on the output clock. The independently measured onset in the arranged PCM was 4.9 ms from the impact. Source replay timing was preserved. This fixture measures host PCM timing for one impact.

### Full SnD replay

- The lock evaluated all **32,971 display frames** over **276.091 s**. The calibrated name matched **22,793 frames** across four runs covering **190.343 s**. Across 550 keyframe crops sampled independently, the guard accepted all 278 exact target-name OCR reads and rejected all 73 recognized foreign-name reads. The remaining 199 OCR samples lacked a recognized label. Transition frames were also inspected visually.
- CounterNet with the existing baseline and adaptive logic reviewed **eight windows and 930 dense observations**. EditNet retained **11 events** in **eight highlight spans**, totaling **56.109 s** and **6,747 source frames**. The frame sweep found **zero unowned frames** in those spans. The 171.160 s counter change occurred in another player's POV and was excluded. The highlight ending at 221.545 s was clipped at the POV boundary.
- In the 12 supplied SnD candidate windows, acoustic candidate coverage was **7 → 7** and red-marker onset coverage was **11 → 11**. The old detector accepted the 97.210 s effect as an impact even though the red marker was already visible by 97.035 s. The new detector abstained. No SnD window met the full shot-attribution checks.

## Android qualification

- With Beat This! Small0 enabled, CI recorded **101 passing JVM and Robolectric tests**, **four skipped Step 56 cases** that require private fixtures, and **zero failures**. Debug and release compilation and lint passed. The published Small0 debug APK passed checksum, signature, manifest, model and runtime packaging, ZIP alignment, and ELF alignment checks. Its manifest omits `android.permission.INTERNET`. [CI run and APK artifact](https://github.com/casper0410/VYOMYN-AI-Android/actions/runs/49406145487)
- The local SDK 36 and JDK 21 DSP run recorded the same regression totals across two passes. The initial run passed 66 tests. A workspace-local Robolectric resolver bypassed a read-only cache lock, and all 35 tests in the seven affected suites then passed. The DSP debug APK passed signature, manifest, asset, ZIP alignment, and ELF alignment checks. Release compiled and the instrumentation APK built. Release package inspection is still in progress.
- The CounterNet and Small0 assets matched their existing SHA-256 pins. The static policy guard and diff check passed.

## Remaining qualification

- Physical-device MediaCodec, playback, and encoded AAC timing remain outside the host measurements. Many visual hits have weak, missing, or competing gameplay audio, so the detector can retain a counter-only highlight without asserting shot-to-beat alignment.

## Resume from existing workspace evidence

The checkout is `/workspace/VYOMYN-AI-Android`. Completed HP measurements and native shot-window features are under `/workspace/work`, including `HP-metrics.txt`, `HP-native-vision.csv`, `HP-classified.csv`, and `beat-probe.log`. Completed SnD records are in `SnD-final-results.txt`, `SnD-metrics.txt`, `SnD-pov.csv`, and `SnD-ocr.csv`. The same directory holds the review sheets, replay probes, toolchain, and Android build and APK verification logs. Resume from the existing evidence and any active Android build.

## Resume checkpoint from ee02d78

- Preserved the existing SnD POV lock, protected events, shot-attribution rules and beat planner. The recorded SnD replay still has zero qualified shot anchors. The saved evidence shows why the late effect at approximately 97.210 s was rejected. No recording analysis was repeated.
- Fixed a bitmap bounds failure in creative title analysis, which could interrupt montage preparation when Android returned an aspect-ratio-preserving thumbnail smaller than the requested bounds. The scoring input is now normalized to 128 × 58 and temporary bitmaps are recycled. This change is unverified.
- Added a DSP release package inspection step to the existing integration PR workflow. It checks the packaged manifest, ZIP integrity, alignment and expected asset exclusions. The step has not run in this session, and release package inspection remains pending.
- The existing pulse fixture was processed on the host through the native soundtrack arranger to PCM. AAC encoding and timing comparison were not run. Android MediaCodec export timing and playback still require device validation. The recovered review ZIP contains derived evidence, but the original private replay files were unavailable in this session.
- The successfully built debug APK and regression results cited above apply to the earlier checkpoints. No new tests, builds or APK verification were performed for this checkpoint. Verification of automatic Sniper Montage visual effects remains pending where applicable.

## Auto Studio acceptance checkpoint from 2498789

The flow follows [Issue #11](https://github.com/casper0410/VYOMYN-AI-Android/issues/11). Import and full-screen calibration precede the Music and Output step, where Normal Montage and Sniper Montage are distinct choices. HP/Respawn versus SnD POV lock remains a calibration choice. A locked draft cannot silently resume with an unlocked calibration profile.

Scanner disagreements no longer block all assembly. Dense, brief counter reversals that return to their prior value are quarantined. The review screen can play source excerpts and let the user confirm an ambiguous forward event. Unconfirmed events stay out of the anchor list. Reversal and unsupported-only conflicts stay visible as diagnostic evidence. Manual confirmations retain their scanner flag and cannot become sniper shot anchors. The review selection is bound to the source evidence digest and reconstructed during preview, export and Pro handoff validation.

Sniper mode uses existing corroborated shot evidence and mapped musical cues. Where qualified context permits, the shared renderer applies a peripheral impact accent, post-event zoom, or scope-shaped treatment at a guarded cut. A duration-neutral recovery ramp combines selective slowing and acceleration outside protected windows. Video preview and export use the same rate schedule, and the stereo gameplay mix maps through the same schedule. Original shot timing and the music clock stay fixed. The renderer can omit each treatment when evidence or timing does not qualify.

Check both modes with supported highlights and a conflicting scan. Confirm that a questionable event can be watched and left out, then preview, scrub, export and open the saved timeline in Pro Studio. Use an HP replay with a previously qualified shot and a song with mapped cues for the positive Sniper path. Use a spectated SnD replay to confirm that playback and export remain inside the selected player's POV. Real-device GPU readability, AAC timing, and perceived pacing remain device acceptance items. CI deals with compilation, regression tests and the signed debug APK.
