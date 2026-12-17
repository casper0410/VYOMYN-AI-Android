#!/usr/bin/env bash
# Keep both APKs installed until the exported file is copied and verified.
set -euo pipefail
pkg=${GHOST_TEST_PACKAGE:-com.aistudio.vyomynai.vymnkr.diagnostics}
out=build/ghost-runtime
remote=cache/ghost-parity-native/result.mp4
mkdir -p "$out"
if [[ "${GHOST_LITE:-0}" == 1 ]]; then
  ./gradlew -PghostLite=true :ghost-lite:assembleDebug :ghost-lite:assembleDebugAndroidTest --stacktrace
  apk=$(find ghost-lite/build/outputs/apk/debug -name '*x86_64*debug.apk' -print -quit)
  testapk=$(find ghost-lite/build/outputs/apk/androidTest/debug -name '*androidTest.apk' -print -quit)
  test -s "$apk"; test -s "$testapk"
else
  ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --stacktrace
  apk=app/build/outputs/apk/debug/app-debug.apk
  testapk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
fi
adb install -t -r "$apk"
adb install -t -r "$testapk"
adb shell pm list instrumentation | tr -d '\r' | tee "$out/instrumentation-list.txt"
runner=$(awk -v target="(target=$pkg)" '$2 == target {sub(/^instrumentation:/,"",$1); print $1}' "$out/instrumentation-list.txt")
test -n "$runner"
test "$(printf '%s\n' "$runner" | wc -l)" -eq 1
adb shell am instrument -w -e class com.vyomyn.ai.ghost.v1.V1NativeMediaParityTest "$runner" | tr -d '\r' | tee "$out/instrumentation.txt"
grep -Eq '^OK \(1 test\)[[:space:]]*$' "$out/instrumentation.txt"
if [[ "${GHOST_LITE:-0}" == 1 ]]; then
  adb shell am instrument -w -e class com.vyomyn.ai.ghost.v1.V1LiteDiagnosticsTest "$runner" | tr -d '\r' | tee "$out/lite-diagnostic-test.txt"
  grep -Eq '^OK \(2 tests\)[[:space:]]*$' "$out/lite-diagnostic-test.txt"
fi
# Preserve all synthetic stages and verify every transfer before host analysis.
for name in source.mp4 game.f32 mixed.f32 audio.m4a video.mp4 result.mp4 graded.mp4 faded.mp4 paired-blur.mp4 ratio.csv ratio-{1..10}.mp4 combined-qualified.mp4 combined-evidence.csv; do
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

# Independently exercise native decoder, frozen CounterNet and invalid calibration.
adb shell am instrument -w -e class com.vyomyn.ai.ghost.v1.V1NativeScannerTest "$runner" | tr -d '\r' | tee "$out/scanner-instrumentation.txt"
grep -Eq '^OK \(1 test\)[[:space:]]*$' "$out/scanner-instrumentation.txt"

# Candidate music frontend exercises native PCM, beat features, phrase fit and AAC.
adb shell am instrument -w -e class com.vyomyn.ai.ghost.v1.V1NativeMusicTest "$runner" | tr -d '\r' | tee "$out/music-instrumentation.txt"
grep -Eq '^OK \(1 test\)[[:space:]]*$' "$out/music-instrumentation.txt"
adb logcat -d -s GhostV1Music:I '*:S' > "$out/music-native.txt"

# Combined final mux: independently inspect video grid, stereo AAC and logical sample clock.
python3 - "$out" <<'PY'
import csv,json,subprocess,sys
from fractions import Fraction
from pathlib import Path
root=Path(sys.argv[1])
row=next(csv.DictReader((root/"combined-evidence.csv").open()))
frames=int(row["frames"])
assert int(row["samples"])==800*frames
assert row["status"]=="ORIGINAL_TRIMMED" and row["fade"]=="true"
assert row["lane"]=="VARIATION" and int(row["changed"])>=18
assert float(row["peak"])<=10**(-1/20)
path=str(root/"combined-qualified.mp4")
probe=json.loads(subprocess.check_output(["ffprobe","-v","error","-show_streams","-show_packets","-of","json",path]))
video=next(s for s in probe["streams"] if s["codec_type"]=="video")
audio=next(s for s in probe["streams"] if s["codec_type"]=="audio")
assert audio["codec_name"]=="aac" and audio["sample_rate"]=="48000" and audio["channels"]==2
pts=[Fraction(p["pts_time"]) for p in probe["packets"] if p["stream_index"]==video["index"]]
assert len(pts)==frames and all(abs(v-Fraction(i,60))<=Fraction(2,1000000) for i,v in enumerate(pts))
assert abs(Fraction(audio["duration_ts"])*Fraction(audio["time_base"])-Fraction(frames,60))<=Fraction(1,48000)
print("Combined synthetic final MP4 verified:",row)
PY
adb logcat -d -s GhostV1Combined:I '*:S' > "$out/combined-native.txt"

# Exercise the new full-resolution path, using real decoded LK (not injected
# vectors). Airplane mode is enabled only for this combined native run.
adb shell cmd connectivity airplane-mode enable
trap 'adb shell cmd connectivity airplane-mode disable || true' EXIT
test "$(adb shell settings get global airplane_mode_on | tr -d '\r')" = 1
adb shell am instrument -w -e class com.vyomyn.ai.ghost.v1.V1FullResolutionIntegrationTest "$runner" | tr -d '\r' | tee "$out/full-resolution-instrumentation.txt"
adb logcat -d -s GhostCodec:I '*:S' > "$out/full-resolution-codec.txt"
grep -Eq '^OK \(1 test\)[[:space:]]*$' "$out/full-resolution-instrumentation.txt"
adb shell cmd connectivity airplane-mode disable
trap - EXIT
for name in full-resolution.mp4 full-resolution.csv; do
  remote="cache/ghost-v1-full-resolution/$name"
  expected=$(adb shell run-as "$pkg" sha256sum "$remote" | tr -d '\r' | awk 'NR==1{print $1}')
  [[ "$expected" =~ ^[a-f0-9]{64}$ ]]
  adb exec-out run-as "$pkg" cat "$remote" > "$out/$name"
  printf '%s  %s\n' "$expected" "$out/$name" | sha256sum --check | tee -a "$out/transfer-check.txt"
done
python3 - "$out" <<'PY'
import csv,json,subprocess,sys
from fractions import Fraction
from pathlib import Path
root=Path(sys.argv[1])
row=next(csv.DictReader((root/"full-resolution.csv").open()))
frames=int(row["frames"])
assert int(row["samples"])==800*frames
assert int(row["tracks"])>=18 and int(row["groups"])==2
assert row["lane"]=="VARIATION" and int(row["changed"])>=18
assert row["fade"]=="true" and float(row["peak"])<=10**(-1/20)
probe=json.loads(subprocess.check_output(["ffprobe","-v","error","-show_streams","-show_packets","-of","json",str(root/"full-resolution.mp4")]))
v=next(x for x in probe["streams"] if x["codec_type"]=="video")
a=next(x for x in probe["streams"] if x["codec_type"]=="audio")
assert (v["width"],v["height"])==(1920,1080)
assert a["codec_name"]=="aac" and a["sample_rate"]=="48000" and a["channels"]==2
pts=[Fraction(x["pts_time"]) for x in probe["packets"] if x["stream_index"]==v["index"]]
assert len(pts)==frames and all(abs(t-Fraction(i,60))<=Fraction(2,1000000) for i,t in enumerate(pts))
audio_duration=Fraction(a["duration_ts"])*Fraction(a["time_base"])
expected=Fraction(frames,60)
assert abs(audio_duration-expected)<=Fraction(1,48000), (audio_duration,expected,(audio_duration-expected)*48000)
decoded=json.loads(subprocess.check_output(["ffprobe","-v","error","-count_frames","-select_streams","v:0","-show_entries","stream=nb_read_frames,level,avg_frame_rate","-of","json",str(root/"full-resolution.mp4")]))["streams"][0]
assert int(decoded["nb_read_frames"])==frames
assert Fraction(decoded["avg_frame_rate"])==60
print("Offline full-resolution native LK and final mux (emulator encoder configuration only):",row,decoded)
print("Production 1080p60 encoder capability still requires device qualification.")
PY
