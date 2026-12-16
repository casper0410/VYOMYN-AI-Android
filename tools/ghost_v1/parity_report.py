#!/usr/bin/env python3
"""Report GHOST V1 qualification from fresh Gradle JUnit XML, not test counts.

Run from the repository root after a clean testDebugUnitTest run.
This is an evidence gate, not a replacement for the numerical assertions.
No private fixtures, media or models are copied by this program.
"""
import argparse
import json
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

H = "com.vyomyn.ai.ghost.v1.V1HandoverTest"
P = "com.vyomyn.ai.ghost.v1.GhostV1PreparationTest"
D = "com.vyomyn.ai.ghost.V1DualHudProbeTest"

# A PASS applies only to the narrow scope named in a row.
CHECKS = [
    ("counter_recorded_transitions", "15 pinned SnD events: timestamps, values, HUD placement and switches", "golden", H, "suppliedDenseCandidatesMatchEveryPinnedSnDTransition"),
    ("editnet_reference", "SnD/HP complete reference timeline: ticks, groups, frames, samples, kill pins", "golden", H, "suppliedTimelinesMatchSourceTicksFramesAndSampleCounts"),
    ("color_cpu_synthetic", "24x18 RGB8 CPU fixture: absolute channel error <= 1", "golden", H, "richColorsMatchesRecoveredPythonOnSyntheticRgb"),
    ("hud_private_strips", "12 held-out strip pairs, blank and ambiguous cases", "golden", D, "suppliedStripPairsClassifyWithHeldOutContext"),
    ("counter_rejection", "Synthetic discontinuity and rejected-POV barriers", "contract", H, "nativeScanRulesRefuseToTurnDiscontinuitiesIntoKills"),
    ("native_ownership", "Synthetic irregular PTS and ownership boundaries", "contract", H, "irregularNativeFramesPreserveBracketWithoutLeakingUnownedFrames"),
    ("native_pins", "Synthetic protected 120 Hz presentation pins", "contract", H, "downsamplingPinsProtectedPresentationAndRejectsIncompatiblePins"),
    ("clock_120_to_60", "Synthetic 120-to-60 clock and 48 kHz sample count", "contract", P, "exact120To60UsesPresentationTimeAndRetainsFinalAudioClock"),
    ("clock_off_grid", "Synthetic irregular PTS, off-grid cut", "contract", P, "irregularPtsAndOffGridCutShareOneOutputClockWithoutReadingOutsideTheClip"),
    ("clock_long", "720-second arithmetic, not measured runtime", "contract", P, "longClockNeverAccumulatesRoundingDrift"),
    ("audio_signed_pts", "Signed PTS is not extractor EOS", "contract", "com.vyomyn.ai.media.audio.AudioInputEndReasonTest", "signedPresentationIsNotEndOfStream"),
    ("audio_eos_sentinel", "Extractor exhaustion independent of timestamp", "contract", "com.vyomyn.ai.media.audio.AudioInputEndReasonTest", "extractorExhaustionIsIndependentOfPresentation"),
    ("audio_clip_end", "Exclusive clip boundary and decodable preroll", "contract", "com.vyomyn.ai.media.audio.AudioInputEndReasonTest", "clipEndIsExclusiveAndPrerollRemainsDecodable"),
    ("audio_fallback", "Synthetic natural ending, fade, exact sample count and duck bound", "contract", H, "shortMusicPreservesIntroFadesItsOwnEndingAndPadsToExactLength"),
    ("audio_peak", "Synthetic intersample overshoot detection", "contract", H, "truePeakDetectsSignalOverLimitBetweenSamples"),
    ("creative_actual_selection", "100 eligible decisions: 70 established/30 variation; unavailable effects earn no credit; selector only", "contract", H, "eligibleCreativeDecisionsMeetSeventyThirtyAndUnavailableVariationIsNotCounted"),
    ("creative_safety_boundaries", "Exact inclusive kill/cut exclusion margins and safe ending selection; selector only", "contract", H, "creativeSelectionProtectsExactKillAndCutMarginsAndSafeEnding"),
    ("motion_kernel", "Synthetic motion coherence and kernel energy", "contract", H, "directionalMotionRequiresCoherentTracksAndConservesKernelWeight"),
    ("creative_requests", "70:30 requests and unavailable-variation fallback", "contract", H, "creativeSchedulingDoesNotClaimUnavailableVariation"),
    ("creative_history", "Retry idempotency and persistence", "contract", P, "historySurvivesReopenAndRetriesDoNotDoubleCount"),
]
BLOCKERS = [
    ("counter_native", "Latest end-to-end dual-HUD native normalization, CounterNet inference and ownership parity; original footage and exact scanner unavailable"),
    ("pov_held_out", "Independent foreign POV/negative footage validation"),
    ("control_reference", "Independent Control reference timeline"),
    ("color_gpu_real", "Actual Android decoder/GPU color output versus real Python reference"),
    ("motion_gpu", "Exact native LK extraction, GPU blur and protected frames on footage"),
    ("elt_visible", "Actual visible technique/variation and successful render history integration"),
    ("audio_frontend", "Native Librosa feature parity and No Lie V5 musical extension"),
    ("aac_runtime", "Actual Android negative-PTS AAC decode, encode, and final mux marker alignment"),
    ("native_video_runtime", "Actual Android MediaCodec/EGL VFR, rotation and CFR output"),
    ("hardware_acceptance", "iQOO Neo 10 thermal, memory, latency and real replay acceptance"),
    ("combined_reference", "Validated combined Colab render unavailable"),
]

def collect(folder):
    tests = {}
    for path in sorted(folder.rglob("TEST-*.xml")):
        for case in ET.parse(path).getroot().iter("testcase"):
            key = (case.get("classname"), case.get("name"))
            status = "FAIL" if case.find("failure") is not None or case.find("error") is not None else (
                "BLOCKED" if case.find("skipped") is not None else "PASS")
            tests.setdefault(key, []).append(status)
    return tests

def report(tests, commit):
    rows = []
    for key, scope, kind, cls, method in CHECKS:
        observed = tests.get((cls, method), [])
        # Duplicate reports are ambiguous rather than silently selecting a pass.
        status = "FAIL" if "FAIL" in observed else observed[0] if len(observed) == 1 else "BLOCKED"
        rows.append(dict(id=key, scope=scope, evidence_type=kind, status=status,
                         test=cls+"."+method, observations=observed,
                         reference="Pinned fixture/assertion in named test",
                         android_result="JUnit assertion outcome; numeric deviations not exported"))
    for key, scope in BLOCKERS:
        rows.append(dict(id=key, scope=scope, evidence_type="missing_qualification", status="BLOCKED",
                         reference="Not qualified", android_result="No accepted evidence"))
    counts = {s: sum(r["status"] == s for r in rows) for s in ("PASS","FAIL","BLOCKED")}
    return dict(schema="ghost.parity.evidence/1", commit=commit, counts=counts,
                full_release="PASS" if all(r["status"] == "PASS" for r in rows) else "BLOCKED",
                checks=rows)

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--junit", type=Path, required=True)
    p.add_argument("--commit", required=True)
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--require-host", action="store_true", help="Fail on missing/skipped non-private host checks or any observed failed test")
    p.add_argument("--require-release", action="store_true", help="Fail unless every mandatory gate is qualified")
    args = p.parse_args()
    result = report(collect(args.junit), args.commit)
    args.out.mkdir(parents=True, exist_ok=True)
    (args.out/"parity.json").write_text(json.dumps(result, indent=2)+"\n")
    lines = ["# GHOST V1 parity evidence", "", "Commit: "+args.commit, "",
             "Full release: **"+result["full_release"]+"**", "",
             "PASS only means the specific named assertion passed, not complete module parity.", "",
             "| Status | Evidence type | Scope |", "|---|---|---|"]
    lines += ["| "+r["status"]+" | "+r["evidence_type"]+" | "+r["scope"]+" |" for r in result["checks"]]
    (args.out/"parity.md").write_text("\n".join(lines)+"\n")
    print("\n".join(lines))
    host_bad = any(r["status"] != "PASS" for r in result["checks"]
                   if r["evidence_type"] in ("golden","contract") and r["id"] != "hud_private_strips")
    if args.require_release and result["full_release"] != "PASS":
        return 1
    if args.require_host and (host_bad or result["counts"]["FAIL"]):
        return 1
    return 0

if __name__ == "__main__":
    sys.exit(main())
