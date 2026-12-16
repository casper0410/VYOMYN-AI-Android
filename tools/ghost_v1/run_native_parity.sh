#!/usr/bin/env bash
# Keep both APKs installed until the exported file is copied and verified.
set -euo pipefail
pkg=com.aistudio.vyomynai.vymnkr.diagnostics
out=build/ghost-runtime
remote=cache/ghost-parity-native/result.mp4
mkdir -p "$out"
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --stacktrace
adb install -t -r app/build/outputs/apk/debug/app-debug.apk
adb install -t -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm list instrumentation | tr -d '\r' | tee "$out/instrumentation-list.txt"
runner=$(awk -v target="(target=$pkg)" '$2 == target {sub(/^instrumentation:/,"",$1); print $1}' "$out/instrumentation-list.txt")
test -n "$runner"
test "$(printf '%s\n' "$runner" | wc -l)" -eq 1
adb shell am instrument -w -e class com.vyomyn.ai.ghost.v1.V1NativeMediaParityTest "$runner" | tr -d '\r' | tee "$out/instrumentation.txt"
grep -Eq '^OK \(1 test\)[[:space:]]*
# Preserve all synthetic stages and verify every transfer before host analysis.
for name in source.mp4 game.f32 mixed.f32 audio.m4a video.mp4 result.mp4 graded.mp4 faded.mp4 paired-blur.mp4 ratio.csv ratio-{1..10}.mp4; do
  remote="cache/ghost-parity-native/$name"
  adb shell run-as "$pkg" ls -l "$remote" | tee -a "$out/device-file.txt"
  adb shell run-as "$pkg" sha256sum "$remote" | tr -d '\r' | tee "$out/$name.device-sha256.txt"
  expected=$(awk 'NR==1{print $1}' "$out/$name.device-sha256.txt")
  [[ "$expected" =~ ^[a-f0-9]{64}$ ]]
  adb exec-out run-as "$pkg" cat "$remote" > "$out/$name"
  test -s "$out/$name"
  printf '%s  %s\n' "$expected" "$out/$name" | sha256sum --check | tee -a "$out/transfer-check.txt"
done
python3 tools/ghost_v1/audio_stage_diagnostics.py "$out" | tee "$out/audio-stages.txt"
python3 tools/ghost_v1/device_fixture.py check "$out/result.mp4" | tee "$out/sync.txt"

# Compare the demuxed video presentations, not rounded nominal durations.
for name in video faded; do
  ffprobe -v error -select_streams v:0 -show_entries packet=pts -of csv=p=0 "$out/$name.mp4" > "$out/$name.pts.txt"
done
cmp "$out/video.pts.txt" "$out/faded.pts.txt"
# Collect native readback evidence; the instrumentation assertion also gates success.
adb logcat -d -s GhostT13:I '*:S' > "$out/t13-gpu.txt"

adb logcat -d -s GhostPairedBlur:I GhostVariation:I '*:S' > "$out/paired-blur-gpu.txt"
ffprobe -v error -select_streams v:0 -show_entries packet=pts_time -of csv=p=0 "$out/paired-blur.mp4" > "$out/paired-blur.pts.txt"
python3 - "$out/paired-blur.pts.txt" <<'PY'
from fractions import Fraction
import sys
pts=[Fraction(x.strip()) for x in open(sys.argv[1]) if x.strip()]
assert pts and all(abs(t-Fraction(i,60))<=Fraction(2,1000000) for i,t in enumerate(pts))
print("Paired blur encoded cadence:",len(pts),"frames")
PY

# Independently validate the recorded native operations and all ten transferred video cadences.
python3 - "$out" <<'PY'
import csv, subprocess, sys
from fractions import Fraction
from pathlib import Path
root=Path(sys.argv[1])
rows=list(csv.DictReader((root/"ratio.csv").open()))
assert len(rows)==10
for i,row in enumerate(rows,1):
    assert int(row["operation"])==i
    expected="VARIATION" if i in (4,7,10) else "ESTABLISHED"
    assert row["requested"]==row["actual"]==expected
    assert int(row["changed"])==(24 if expected=="VARIATION" else 0)
    pts=subprocess.check_output(["ffprobe","-v","error","-select_streams","v:0","-show_entries","packet=pts_time","-of","csv=p=0",str(root/f"ratio-{i}.mp4")],text=True)
    frames=[Fraction(t) for t in pts.splitlines() if t.strip()]
    assert len(frames)==int(row["frames"])
    assert all(abs(t-Fraction(j,60))<=Fraction(2,1000000) for j,t in enumerate(frames))
print("Ten native synthetic exports independently checked: 7 established / 3 variation")
PY
 "$out/instrumentation.txt"
adb shell am instrument -w -e class com.vyomyn.ai.ghost.v1.V1NativeScannerTest "$runner" | tr -d '\r' | tee "$out/scanner-instrumentation.txt"
grep -Eq '^OK \(1 test\)[[:space:]]*
# Preserve all synthetic stages and verify every transfer before host analysis.
for name in source.mp4 game.f32 mixed.f32 audio.m4a video.mp4 result.mp4 graded.mp4 faded.mp4 paired-blur.mp4 ratio.csv ratio-{1..10}.mp4; do
  remote="cache/ghost-parity-native/$name"
  adb shell run-as "$pkg" ls -l "$remote" | tee -a "$out/device-file.txt"
  adb shell run-as "$pkg" sha256sum "$remote" | tr -d '\r' | tee "$out/$name.device-sha256.txt"
  expected=$(awk 'NR==1{print $1}' "$out/$name.device-sha256.txt")
  [[ "$expected" =~ ^[a-f0-9]{64}$ ]]
  adb exec-out run-as "$pkg" cat "$remote" > "$out/$name"
  test -s "$out/$name"
  printf '%s  %s\n' "$expected" "$out/$name" | sha256sum --check | tee -a "$out/transfer-check.txt"
done
python3 tools/ghost_v1/audio_stage_diagnostics.py "$out" | tee "$out/audio-stages.txt"
python3 tools/ghost_v1/device_fixture.py check "$out/result.mp4" | tee "$out/sync.txt"

# Compare the demuxed video presentations, not rounded nominal durations.
for name in video faded; do
  ffprobe -v error -select_streams v:0 -show_entries packet=pts -of csv=p=0 "$out/$name.mp4" > "$out/$name.pts.txt"
done
cmp "$out/video.pts.txt" "$out/faded.pts.txt"
# Collect native readback evidence; the instrumentation assertion also gates success.
adb logcat -d -s GhostT13:I '*:S' > "$out/t13-gpu.txt"

adb logcat -d -s GhostPairedBlur:I GhostVariation:I '*:S' > "$out/paired-blur-gpu.txt"
ffprobe -v error -select_streams v:0 -show_entries packet=pts_time -of csv=p=0 "$out/paired-blur.mp4" > "$out/paired-blur.pts.txt"
python3 - "$out/paired-blur.pts.txt" <<'PY'
from fractions import Fraction
import sys
pts=[Fraction(x.strip()) for x in open(sys.argv[1]) if x.strip()]
assert pts and all(abs(t-Fraction(i,60))<=Fraction(2,1000000) for i,t in enumerate(pts))
print("Paired blur encoded cadence:",len(pts),"frames")
PY

# Independently validate the recorded native operations and all ten transferred video cadences.
python3 - "$out" <<'PY'
import csv, subprocess, sys
from fractions import Fraction
from pathlib import Path
root=Path(sys.argv[1])
rows=list(csv.DictReader((root/"ratio.csv").open()))
assert len(rows)==10
for i,row in enumerate(rows,1):
    assert int(row["operation"])==i
    expected="VARIATION" if i in (4,7,10) else "ESTABLISHED"
    assert row["requested"]==row["actual"]==expected
    assert int(row["changed"])==(24 if expected=="VARIATION" else 0)
    pts=subprocess.check_output(["ffprobe","-v","error","-select_streams","v:0","-show_entries","packet=pts_time","-of","csv=p=0",str(root/f"ratio-{i}.mp4")],text=True)
    frames=[Fraction(t) for t in pts.splitlines() if t.strip()]
    assert len(frames)==int(row["frames"])
    assert all(abs(t-Fraction(j,60))<=Fraction(2,1000000) for j,t in enumerate(frames))
print("Ten native synthetic exports independently checked: 7 established / 3 variation")
PY
 "$out/scanner-instrumentation.txt"
# Preserve all synthetic stages and verify every transfer before host analysis.
for name in source.mp4 game.f32 mixed.f32 audio.m4a video.mp4 result.mp4 graded.mp4 faded.mp4 paired-blur.mp4 ratio.csv ratio-{1..10}.mp4; do
  remote="cache/ghost-parity-native/$name"
  adb shell run-as "$pkg" ls -l "$remote" | tee -a "$out/device-file.txt"
  adb shell run-as "$pkg" sha256sum "$remote" | tr -d '\r' | tee "$out/$name.device-sha256.txt"
  expected=$(awk 'NR==1{print $1}' "$out/$name.device-sha256.txt")
  [[ "$expected" =~ ^[a-f0-9]{64}$ ]]
  adb exec-out run-as "$pkg" cat "$remote" > "$out/$name"
  test -s "$out/$name"
  printf '%s  %s\n' "$expected" "$out/$name" | sha256sum --check | tee -a "$out/transfer-check.txt"
done
python3 tools/ghost_v1/audio_stage_diagnostics.py "$out" | tee "$out/audio-stages.txt"
python3 tools/ghost_v1/device_fixture.py check "$out/result.mp4" | tee "$out/sync.txt"

# Compare the demuxed video presentations, not rounded nominal durations.
for name in video faded; do
  ffprobe -v error -select_streams v:0 -show_entries packet=pts -of csv=p=0 "$out/$name.mp4" > "$out/$name.pts.txt"
done
cmp "$out/video.pts.txt" "$out/faded.pts.txt"
# Collect native readback evidence; the instrumentation assertion also gates success.
adb logcat -d -s GhostT13:I '*:S' > "$out/t13-gpu.txt"

adb logcat -d -s GhostPairedBlur:I GhostVariation:I '*:S' > "$out/paired-blur-gpu.txt"
ffprobe -v error -select_streams v:0 -show_entries packet=pts_time -of csv=p=0 "$out/paired-blur.mp4" > "$out/paired-blur.pts.txt"
python3 - "$out/paired-blur.pts.txt" <<'PY'
from fractions import Fraction
import sys
pts=[Fraction(x.strip()) for x in open(sys.argv[1]) if x.strip()]
assert pts and all(abs(t-Fraction(i,60))<=Fraction(2,1000000) for i,t in enumerate(pts))
print("Paired blur encoded cadence:",len(pts),"frames")
PY

# Independently validate the recorded native operations and all ten transferred video cadences.
python3 - "$out" <<'PY'
import csv, subprocess, sys
from fractions import Fraction
from pathlib import Path
root=Path(sys.argv[1])
rows=list(csv.DictReader((root/"ratio.csv").open()))
assert len(rows)==10
for i,row in enumerate(rows,1):
    assert int(row["operation"])==i
    expected="VARIATION" if i in (4,7,10) else "ESTABLISHED"
    assert row["requested"]==row["actual"]==expected
    assert int(row["changed"])==(24 if expected=="VARIATION" else 0)
    pts=subprocess.check_output(["ffprobe","-v","error","-select_streams","v:0","-show_entries","packet=pts_time","-of","csv=p=0",str(root/f"ratio-{i}.mp4")],text=True)
    frames=[Fraction(t) for t in pts.splitlines() if t.strip()]
    assert len(frames)==int(row["frames"])
    assert all(abs(t-Fraction(j,60))<=Fraction(2,1000000) for j,t in enumerate(frames))
print("Ten native synthetic exports independently checked: 7 established / 3 variation")
PY
