#!/usr/bin/env bash
# The device suites, one class per Gradle call (the runner's comma-separated `class` list runs only the first), with an
# optional screen recording per test kept only when that test fails.
#   tools/device_suite.sh                 — every suite
#   tools/device_suite.sh --record        — every suite, each @Test recorded (screenrecord; ≤3 min per test);
#                                           with Class#method, that one test
#   tools/device_suite.sh FollowContractTest UserJourneysTest
#   tools/device_suite.sh --release JumpCharacterJankTest
#                                         — against the release configuration: the `benchmark` build type (not debuggable,
#                                           debug-signed so the test APK can instrument it) through -Pteemoon.testRelease=true
#                                           and connectedBenchmarkAndroidTest. A frame budget is judged on this, never on debug.
# Results: build/device-suite/summary.txt (+ <Class.method>.mp4 for recorded failures). A run over ten minutes must
# not sit in a foreground tool call — the emulator does not survive the kill.
set -uo pipefail
cd "$(dirname "$0")/.."
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home}"
record=0; release=0; classes=()
for a in "$@"; do case "$a" in --record) record=1 ;; --release) release=1 ;; *) classes+=("$a") ;; esac; done
variant=debug; task=connectedDebugAndroidTest; flavorArgs=""
if [ $release -eq 1 ]; then variant=benchmark; task=connectedBenchmarkAndroidTest; flavorArgs="-Pteemoon.testRelease=true"; fi
[ ${#classes[@]} -eq 0 ] && classes=(UserJourneysTest GroundedTurnTest ScreenInvariantsTest MainThreadNetworkTest FollowContractTest WhereSheetContractTest PlacesKeysContractTest TurnServiceRaceTest TurnChannelsTest ForegroundTimeLimitTest KeyCacheCleanupTest ClipboardClearTest SeedGateTest CleartextGateDeviceTest DownloadServiceTest)
out=build/device-suite; mkdir -p "$out"; summary="$out/summary.txt"; : > "$summary"; failed=0
results=app/build/outputs/androidTest-results/connected/$variant
app_id="${APP_ID:-ai.teemoon}"   # on the dev phone: ai.teemoon.e2e with GRADLE_EXTRA=-Pteemoon.e2eId=true
# The e2e app is a debuggable build that takes test seeds, so it does not outlive the run, pass or fail (the local
# audit, 2026-10-13: the uninstall had lived only in comments). EXIT runs after the pulls below.
# The phone's settings (tools/phone_settings.sh): the three animation scales, the night mode and the rotation are saved to a
# HOST file before the run, only when none exists, and put back from it on exit, pass, fail or interrupt; a file left by a
# dead run is restored first. app/build.gradle.kts's testOptions.animationsDisabled makes AGP start each instrumentation
# with --no-window-animation, which zeroes the scales for the run and relies on the run ending cleanly to put them back
# (the maintainer's Pixel read 0/0/0 on 2026-12-08 after a USB drop mid-tour). The end check fails the run, loudly, when they differ.
source tools/phone_settings.sh
ps_begin || exit $?
# The journeys' step goldens are dark, and the app follows the system's appearance since 1.1.2 (Lift): the run pins the
# device dark; the night mode found is put back with the rest on exit.
adb shell cmd uimode night yes >/dev/null
# RotationJourneysTest freezes the display to rotate it and writes back accelerometer_rotation and user_rotation itself,
# pass or fail; a run killed mid-test is covered by the saved file above.
cleanup() {
  local s=$?
  trap '' INT TERM HUP   # a second signal must not skip the restore below (2026-12-09)
  if [ "$app_id" = ai.teemoon.e2e ]; then adb uninstall ai.teemoon.e2e.test >/dev/null 2>&1; adb uninstall ai.teemoon.e2e >/dev/null 2>&1; echo "uninstalled ai.teemoon.e2e"; fi
  ps_end || exit 4
  exit $s
}
trap cleanup EXIT
trap 'exit 130' INT TERM HUP   # an interrupted run still runs cleanup (EXIT)
run_one() {  # $1 = class[#method]
  # the whole directory: a stale test-result.pb or exit-code file from the last class would be read as this one's
  rm -rf "$results"
  # NotificationPermissionJourneyTest needs the permission NOT granted, and revoking it kills the app — so from here
  case "$1" in NotificationPermissionJourneyTest*) adb shell pm revoke "$app_id" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 ;; esac
  # GRADLE_EXTRA=-Pteemoon.e2eId=true on the dev phone: the test app installs as ai.teemoon.e2e, beside the store
  # build and the owner's release-signed teemoon dev (which a debug build cannot replace without wiping it)
  # The output is kept, not discarded: a crashed instrumentation says so there ("Process crashed") and nowhere the XML
  # has to admit it. Gradle's exit status is kept for the same reason.
  local log="$out/${1//#/.}.gradle.log"
  ./gradlew :app:$task "-Pandroid.testInstrumentationRunnerArguments.class=ai.teemoon.app.$1" -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true $flavorArgs ${GRADLE_EXTRA:-} >"$log" 2>&1
  local gradle_status=$?
  case "$1" in NotificationPermissionJourneyTest*) adb shell pm grant "$app_id" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 ;; esac
  local f; f=$(ls "$results"/TEST-*.xml 2>/dev/null | head -1)
  [ -z "$f" ] && { echo "$1: NO RESULT (build failed? see $log)" | tee -a "$summary"; return 1; }
  local line; line="$1: $(grep -o '<testsuite [^>]*>' "$f" | grep -o 'tests="[0-9]*"\|failures="[0-9]*"\|errors="[0-9]*"\|time="[0-9.]*"' | tr '\n' ' ')"
  echo "$line" | tee -a "$summary"
  # each class's report is kept (the next run_one clears the directory), and every failure is listed with its first line
  # and the test's own line: grep -o cannot see a <failure> on the line after its <testcase>, so this listed nothing
  cp "$f" "$out/${1//#/.}.xml"
  python3 - "$f" <<'PY' | tee -a "$summary"
import html, re, sys
s = open(sys.argv[1]).read()
for m in re.finditer(r'<testcase name="([^"]*)"[^>]*>\s*<failure[^>]*>(.*?)</failure>', s, re.S):
    t = html.unescape(m.group(2)); at = [l.strip()[3:] for l in t.splitlines() if 'Test.kt:' in l and 'ai.teemoon.app.' in l][:1]
    print(f"    {m.group(1)}: {t.strip().splitlines()[0][:220]} {' @ ' + at[0] if at else ''}")
PY
  # NO HIDDEN CRASHES: a crashed or restarted instrumentation can leave failures="0" behind — the tests after the crash
  # never ran, so none failed. The checker holds the XML to the class's @Test count and the run's own words.
  local cls="${1%%#*}"; local -a margs=(); [ "$1" != "$cls" ] && margs=(--method "${1#*#}")
  python3 -I tools/check_instrumentation.py "$results" --source "app/src/androidTest/kotlin/ai/teemoon/app/$cls.kt" ${margs[@]+"${margs[@]}"} \
    --log "$log" --gradle-status "$gradle_status" | sed 's/^/    /' | tee -a "$summary"
  local crash=${PIPESTATUS[0]}
  grep -q 'failures="0"' "$f" && grep -q 'errors="0"' "$f" && [ "$crash" -eq 0 ]
}
for c in "${classes[@]}"; do
  if [ $record -eq 1 ]; then
    # Class#method records that one test; a class records each of its tests
    if [ "$c" != "${c%%#*}" ]; then methods="${c#*#}"; c="${c%%#*}"
    else methods=$(grep -o '@Test fun [A-Za-z0-9_]*' "app/src/androidTest/kotlin/ai/teemoon/app/$c.kt" | awk '{print $3}'); fi
    for m in $methods; do
      adb shell rm -f /sdcard/rec.mp4; adb shell "screenrecord --time-limit 180 /sdcard/rec.mp4" >/dev/null 2>&1 &
      rec=$!; sleep 1
      ok=1; run_one "$c#$m" || { ok=0; failed=1; }
      adb shell pkill -INT screenrecord >/dev/null 2>&1; wait $rec 2>/dev/null; sleep 2
      # judged by run_one, not by the summary's failures="0": a crashed test can read failures="0" and needs its video most
      if [ $ok -eq 0 ]; then adb pull /sdcard/rec.mp4 "$out/$c.$m.mp4" >/dev/null 2>&1 && echo "    recording: $out/$c.$m.mp4" | tee -a "$summary"; fi
    done
  else
    run_one "$c" || failed=1
  fi
done
echo; echo "== $summary"; cat "$summary"; exit $failed
