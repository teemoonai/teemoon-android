#!/usr/bin/env bash
# The device runner: the device suites, in one of two modes (was tools/device_suite.sh and tools/device_fast.sh).
#
# suite (the default): one class per Gradle call (the runner's comma-separated `class` list runs only the first), with an
# optional screen recording per test kept only when that test fails.
#   tools/device.sh                       — every suite
#   tools/device.sh --record              — every suite, each @Test recorded (screenrecord; ≤3 min per test);
#                                           with Class#method, that one test
#   tools/device.sh FollowContractTest ChatJourneysTest     (or: tools/device.sh suite FollowContractTest …)
#   tools/device.sh --release JumpCharacterJankTest
#                                         — against the release configuration: the `benchmark` build type (not debuggable,
#                                           debug-signed so the test APK can instrument it) through -Pteemoon.testRelease=true
#                                           and connectedBenchmarkAndroidTest. A frame budget is judged on this, never on debug.
# Results: build/device-suite/summary.txt (+ <Class.method>.mp4 for recorded failures). A run over ten minutes must
# not sit in a foreground tool call — the emulator does not survive the kill.
#
# fast: device tests in ONE instrumentation run: install once, then `am instrument` with every class / Class#method at once.
#   tools/device.sh fast FirstRunJourneysTest#connectAComputerFromWhereAndChatOnIt KeyCacheCleanupTest
#   tools/device.sh fast --no-install ClipboardClearTest      (the APKs on the device are current)
#   EXTRA="-e goldens record" tools/device.sh fast SettingsJourneysTest
# Results: build/device-fast/summary.txt and build/device-fast/run.log.
# Why it exists: suite mode runs one Gradle call per class or method, and each call configures the build and reinstalls
# both APKs — a nine-journey subset spent more time in Gradle than in tests (2026-10-13). The "one class per Gradle call"
# rule there is about Gradle's runner-argument plumbing (a comma list ran only the first class); `am instrument -e class`
# takes the list itself. Use suite mode when you want its per-test screen recordings.
#
# Pin ANDROID_SERIAL when a phone is plugged in too. On the dev phone: APP_ID=ai.teemoon.e2e GRADLE_EXTRA=-Pteemoon.e2eId=true.
set -uo pipefail
cd "$(dirname "$0")/.."
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home}"
mode=suite
case "${1:-}" in fast) mode=fast; shift ;; suite) shift ;; esac
app_id="${APP_ID:-ai.teemoon}"   # on the dev phone: ai.teemoon.e2e with GRADLE_EXTRA=-Pteemoon.e2eId=true

if [ $mode = suite ]; then
  record=0; release=0; classes=()
  for a in "$@"; do case "$a" in --record) record=1 ;; --release) release=1 ;; *) classes+=("$a") ;; esac; done
  variant=debug; task=connectedDebugAndroidTest; flavorArgs=""
  if [ $release -eq 1 ]; then variant=benchmark; task=connectedBenchmarkAndroidTest; flavorArgs="-Pteemoon.testRelease=true"; fi
  [ ${#classes[@]} -eq 0 ] && classes=(ChatJourneysTest FirstRunJourneysTest HomeServerJourneysTest PhoneModelJourneysTest PlacesJourneysTest SettingsJourneysTest TrustJourneysTest WebSearchJourneysTest GroundedTurnTest ScreenInvariantsTest MainThreadNetworkTest FollowContractTest WhereSheetContractTest PlacesKeysContractTest TurnServiceRaceTest TurnChannelsTest ForegroundTimeLimitTest KeyCacheCleanupTest ClipboardClearTest SeedGateTest CleartextGateDeviceTest DownloadServiceTest LeaveFormMidSlideTest)
  out=build/device-suite; mkdir -p "$out"; summary="$out/summary.txt"; : > "$summary"; failed=0
  results=app/build/outputs/androidTest-results/connected/$variant
else
  install=1; tests=()
  for a in "$@"; do case "$a" in --no-install) install=0 ;; *) tests+=("ai.teemoon.app.$a") ;; esac; done
  [ ${#tests[@]} -eq 0 ] && { echo "name at least one class or Class#method" >&2; exit 2; }
  out=build/device-fast; mkdir -p "$out"; summary="$out/summary.txt"; log="$out/run.log"; : > "$summary"; : > "$log"
fi

# The e2e app is a debuggable build that takes test seeds, so it does not outlive the run, pass or fail (the local
# audit, 2026-10-13: the uninstall had lived only in comments). EXIT runs after the pulls below.
# The phone's settings (tools/phone_settings.sh): the three animation scales, the night mode and the rotation are saved to a
# HOST file before the run, only when none exists, and put back from it on exit, pass, fail or interrupt; a file left by a
# dead run is restored first. app/build.gradle.kts's testOptions.animationsDisabled makes AGP start each instrumentation
# with --no-window-animation, which zeroes the scales for the run and relies on the run ending cleanly to put them back
# (a Pixel read 0/0/0 after a USB drop mid-tour). The end check fails the run, loudly, when they differ.
# Every adb call here and in phone_settings.sh names the device when a serial is set, and Gradle gets the same one.
if [ -n "${ANDROID_SERIAL:-}" ]; then export ANDROID_SERIAL; adb() { command adb -s "$ANDROID_SERIAL" "$@"; }; fi
source tools/phone_settings.sh
ps_begin || exit $?
cleanup() {
  local s=$?
  trap '' INT TERM HUP   # a second signal must not skip the restore below (2026-12-09)
  if [ "$app_id" = ai.teemoon.e2e ]; then adb uninstall ai.teemoon.e2e.test >/dev/null 2>&1; adb uninstall ai.teemoon.e2e >/dev/null 2>&1; echo "uninstalled ai.teemoon.e2e"; fi
  ps_end || exit 4
  exit $s
}
trap cleanup EXIT
trap 'exit 130' INT TERM HUP   # an interrupted run still runs cleanup (EXIT)

if [ $mode = suite ]; then
  # The journeys' step goldens are dark, and the app follows the system's appearance since 1.1.2 (Lift): the run pins the
  # device dark; the night mode found is put back with the rest on exit.
  adb shell cmd uimode night yes >/dev/null
  # RotationJourneysTest freezes the display to rotate it and writes back accelerometer_rotation and user_rotation itself,
  # pass or fail; a run killed mid-test is covered by the saved file above.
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
    python3 -I tools/check_instrumentation.py "$results" --source "$(ls app/src/{androidTest,sharedTest}/kotlin/ai/teemoon/app/$cls.kt 2>/dev/null)" ${margs[@]+"${margs[@]}"} \
      --log "$log" --gradle-status "$gradle_status" | sed 's/^/    /' | tee -a "$summary"
    local crash=${PIPESTATUS[0]}
    grep -q 'failures="0"' "$f" && grep -q 'errors="0"' "$f" && [ "$crash" -eq 0 ]
  }
  for c in "${classes[@]}"; do
    if [ $record -eq 1 ]; then
      # Class#method records that one test; a class records each of its tests
      if [ "$c" != "${c%%#*}" ]; then methods="${c#*#}"; c="${c%%#*}"
      else methods=$(grep -o '@Test fun [A-Za-z0-9_]*' "$(ls app/src/{androidTest,sharedTest}/kotlin/ai/teemoon/app/$c.kt 2>/dev/null)" | awk '{print $3}'); fi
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
fi

# ── fast
if [ $install -eq 1 ]; then
  ./gradlew -q :app:installDebug :app:installDebugAndroidTest ${GRADLE_EXTRA:-} || { echo "install failed" | tee -a "$summary"; exit 1; }
  # compiled ahead: a freshly installed debug APK stalled ~70 s in ART before the first test on a loaded host (2026-10-13)
  adb shell cmd package compile -m speed -f "$app_id" >/dev/null 2>&1
  adb shell cmd package compile -m speed -f "$app_id.test" >/dev/null 2>&1
fi
runner="$app_id.test/ai.teemoon.app.TeemoonTestRunner"   # the runner arms seeding (UiTestSeeding.armed)

# NotificationPermissionJourneyTest needs the permission NOT granted (revoking kills the app), so it runs on its own.
plain=(); perm=()
for t in "${tests[@]}"; do case "$t" in *NotificationPermissionJourneyTest*) perm+=("$t") ;; *) plain+=("$t") ;; esac; done
failed=0
run() {   # $1 = comma list
  adb shell am instrument -w ${EXTRA:-} -e class "$1" "$runner" 2>&1 | tee -a "$log" > "$out/last.txt"
  python3 - "$out/last.txt" <<'PY' | tee -a "$summary"
import re, sys
s = open(sys.argv[1], errors="ignore").read()
m = re.search(r"OK \((\d+) tests?\)", s)
if m: print(f"ok: {m.group(1)} tests"); sys.exit(0)
m = re.search(r"Tests run: (\d+),\s+Failures: (\d+)", s)
print(f"FAILED: {m.group(2)} of {m.group(1)}" if m else "NO RESULT (crash?): " + " ".join(s.split())[-300:])
for f in re.finditer(r"^\d+\) (\S+)\((\S+)\)\n(.*?)(?=^\d+\) |\Z|^FAILURES)", s, re.S | re.M):
    body = f.group(3).strip().splitlines()
    at = next((l.strip()[3:] for l in body if "ai.teemoon.app." in l and "Test.kt:" in l), "")
    print(f"    {f.group(1)}: {body[0][:220] if body else ''}{'  @ ' + at if at else ''}")
sys.exit(1)
PY
  [ "${PIPESTATUS[0]}" -eq 0 ] || failed=1
}
adb shell pm grant "$app_id" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
[ ${#plain[@]} -gt 0 ] && run "$(IFS=,; echo "${plain[*]}")"
if [ ${#perm[@]} -gt 0 ]; then
  adb shell pm revoke "$app_id" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1
  run "$(IFS=,; echo "${perm[*]}")"
  adb shell pm grant "$app_id" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1
fi
grep -q "FAILED\|NO RESULT" "$summary" && failed=1
echo; echo "== $summary"; cat "$summary"; exit $failed
