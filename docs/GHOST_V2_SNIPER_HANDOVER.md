# GHOST v2 sniper replay handover

This checkpoint continues `integration/ghost-v2` from `ab41af496c33df3c450efed486f01baf122e247b`. Replay footage and derived pixel and audio files are private workspace inputs. Both complete MP4 downloads matched their Drive SHA-256 checksums. The uploaded ZIP supplied 32 short WAV excerpts and their timing diagnostics.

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

For HP event 4, the acoustic attack was at 42.9545 s, local recoil at 43.015711 s, and the red marker at 43.037311 s. The last old counter frame was at 43.207133 s. The first of three consecutive frames reading the new count was at 43.214989 s. The acoustic attack preceded that counter frame by 260.5 ms. The visual marker preceded it by 177.7 ms.

The DSP host probe used the measured HP impact and a synthetic 120 BPM pulse soundtrack. The accepted cue was 15.1 ms from the impact on the output clock. The independently measured onset in the arranged PCM was 4.9 ms from the impact. Source replay timing was preserved. This fixture measures host PCM timing for one impact.

## Qualification still in progress at this checkpoint

- The full SnD pass is checking all 32,971 presentation frames across 276.091 s. CounterNet replay, the independent HUD label cross-check, the retained-frame audit, and the SnD detector counts are pending.
- The Android SDK 36 and JDK 21 build is in progress. Final JVM regression totals, DSP and Small0 debug and release builds, and packaged permission inspection are pending. The static policy guard and diff check passed during development.
- Physical-device MediaCodec, playback, and encoded AAC timing remain outside the host measurements. Many visual hits have weak, missing, or competing gameplay audio, so the detector can retain a counter-only highlight without asserting shot-to-beat alignment.

## Resume from existing workspace evidence

The checkout is `/workspace/VYOMYN-AI-Android`. Completed HP measurements and native shot-window features are under `/workspace/work`, including `HP-metrics.txt`, `HP-native-vision.csv`, `HP-classified.csv`, and `beat-probe.log`. The same directory holds the current SnD ownership CSV and HUD review sheets, the replay probes, the toolchain, and `android-dsp.log`. Resume from the existing files and active jobs before starting another decode or dependency download. The expected sequence is to finish SnD retention verification, inspect the built APKs, and record the qualified branch head in this handover.
