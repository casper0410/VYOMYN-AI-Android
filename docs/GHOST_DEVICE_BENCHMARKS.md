# Physical-device benchmark runner — initial implementation

This diagnostic build is isolated from the normal VYOMYN Studio app with a separate Android application ID suffix. It uses the same production scanner, montage planner, preview controller and export backend. Do not treat it as a replacement for the normal app or as complete device qualification.

Access GHOST Engine → Device benchmarks. Select the two existing original reference recordings and music, and optionally the approved E4B model and independent labels. The SnD reference name box and reference time are the ones already used by ReplayDeviceTest. This is not a universal calibration preset.

The initial runner collects actual scan counts, source hash, model hash, native decoder/inference timing, automatic highlight coverage, both montage modes, saved project and encoding revision checks, stereo preview preparation, first rendered preview frame and seeking, validated MP4 exports, landscape/vertical/square output, sampled PSS/heap/thermal/battery and error causes. A JSON report and optional output videos can be saved to a ZIP. Temporary test projects are isolated and cleaned. Keep the diagnostics screen visible while it exercises playback.

Independent truth JSON format (no fabricated labels):
```json
{"fixtures":[{"sourceSha256":"<exact source file SHA-256>","toleranceUs":150000,"events":[{"after":1,"ptsUs":1234567}]}]}
```
Example timestamp is illustrative only. The labels must be independently established before accuracy can be scored. A successful scan, render or model package check does not establish accuracy.

Runtime trace hooks record Small0 fresh/cached inference, fallbacks, Gemma initialization and accepted decisions, DSP rhythm processing, nonzero GHOST shader frame counts and non-unit sniper speed-provider calls. These are execution witnesses, not decoded quality evidence.

Outstanding: decoded effect-level and encoded AAC timing oracles, independent SnD ownership ground truth, real UI instrumentation including all existing Pro Studio tools, visual grading acceptance, reliable durable recovery across process death, and persistent diagnostics APK signing. No claims of full device qualification. Do not merge this branch into integration or main without review. See Issue #11.
