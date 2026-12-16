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
grep -Eq '^OK \(1 test\)[[:space:]]*$' "$out/instrumentation.txt"
# Never interpret adb error output as an MP4. Verify on-device size and hash first.
adb shell run-as "$pkg" ls -l "$remote" | tee "$out/device-file.txt"
adb shell run-as "$pkg" sha256sum "$remote" | tr -d '\r' | tee "$out/device-sha256.txt"
expected=$(awk 'NR==1{print $1}' "$out/device-sha256.txt")
[[ "$expected" =~ ^[a-f0-9]{64}$ ]]
adb exec-out run-as "$pkg" cat "$remote" > "$out/result.mp4"
test -s "$out/result.mp4"
printf '%s  %s\n' "$expected" "$out/result.mp4" | sha256sum --check | tee "$out/transfer-check.txt"
python3 tools/ghost_v1/device_fixture.py check "$out/result.mp4" | tee "$out/sync.txt"
