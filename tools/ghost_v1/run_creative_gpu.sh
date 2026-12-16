#!/usr/bin/env bash
set -euo pipefail
pkg=com.aistudio.vyomynai.vymnkr.diagnostics
out=build/ghost-creative
mkdir -p "$out"
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --stacktrace
adb install -t -r app/build/outputs/apk/debug/app-debug.apk
adb install -t -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm list instrumentation | tr -d '\r' | tee "$out/instrumentation-list.txt"
runner=$(awk -v target="(target=$pkg)" '$2 == target {sub(/^instrumentation:/,"",$1); print $1}' "$out/instrumentation-list.txt")
test -n "$runner"
test "$(printf '%s\n' "$runner" | wc -l)" -eq 1
adb logcat -c
adb shell am instrument -w -e class com.vyomyn.ai.ghost.v1.V1GpuMotionParityTest "$runner" | tr -d '\r' | tee "$out/instrumentation.txt"
adb logcat -d -s GhostCreative:I '*:S' | tee "$out/motion.txt"
grep -Eq '^OK \(1 test\)[[:space:]]*$' "$out/instrumentation.txt"
test "$(grep -c 'maxError=' "$out/motion.txt")" -eq 4
