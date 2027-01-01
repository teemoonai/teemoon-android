#!/usr/bin/env bash
# Step goldens for the user journeys (app/src/androidTest/.../Goldens.kt).
#   tools/journey_goldens.sh record   — run the journeys in record mode and pull every capture into the assets
#   tools/journey_goldens.sh verify   — run the journeys against the recorded goldens; on drift, pull actual + diff
# Baselines are per AVD: record and verify on the same `teemoon` AVD (see tools/parity_capture_compose.sh). The AVD set's
# connect.where-sheet is recorded WITHOUT the gemma bundle ("download · 2.4 gb"), since 2026-12-06: tools/avd_boot.sh
# clears the apps on every boot (pm clear takes the on-device model with it), so no run that boots that way has one.
set -euo pipefail
cd "$(dirname "$0")/.."
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home}"
# On the dev phone: APP_ID=ai.teemoon.e2e with GRADLE_EXTRA=-Pteemoon.e2eId=true — a third app beside the store build
# AND the owner's release-signed teemoon dev, which a debug build cannot replace without wiping it. Copy the Tensor
# bundle into the e2e app first (run-as); the script uninstalls ai.teemoon.e2e and ai.teemoon.e2e.test when it exits.
app_id="${APP_ID:-ai.teemoon}"
# The e2e app is a debuggable build that takes test seeds, so it does not outlive the run, pass or fail (the local
# audit, 2026-10-13: the uninstall had lived only in comments). EXIT runs after the pulls below.
# The journeys' step goldens are dark, and the app follows the system's appearance since 1.1.2 (Lift): the run pins the
# device dark; tools/phone_settings.sh saves the night mode and the animation scales (which Gradle's animationsDisabled
# zeroes for each run) to a host file first and puts them back on every exit, pass, fail, interrupt or a dead run.
source tools/phone_settings.sh
ps_begin || exit $?
adb shell cmd uimode night yes >/dev/null
cleanup() {
  local s=$?
  trap '' INT TERM HUP   # a second signal must not skip the restore below (2026-12-09)
  if [ "$app_id" = ai.teemoon.e2e ]; then adb uninstall ai.teemoon.e2e.test >/dev/null 2>&1; adb uninstall ai.teemoon.e2e >/dev/null 2>&1; echo "uninstalled ai.teemoon.e2e"; fi
  ps_end || exit 4
  exit $s
}
trap cleanup EXIT
trap 'exit 130' INT TERM HUP
mode="${1:-verify}"; assets=app/src/androidTest/assets/goldens; remote=/sdcard/Android/data/$app_id/files/journeys/goldens
adb shell rm -rf "$remote" >/dev/null 2>&1 || true
# Baselines are per screen profile (goldens/<w>x<h>/): record on EACH device the journeys run on — the teemoon AVD
# (1080x2400) and the Pixel 10 Pro (1080x2410) each keep their own set. GroundedTurnTest carries a golden too.
# ONE CLASS PER GRADLE CALL, as tools/device.sh does. A comma list in the runner argument ran only the first
# class: GroundedTurnTest's golden was never verified from 2026-09-16 until 2026-09-22, and drifted 14% unseen.
# Pin ANDROID_SERIAL when a phone is plugged in too — a connected run targets every attached device.
classes=(ai.teemoon.app.ChatJourneysTest ai.teemoon.app.FirstRunJourneysTest ai.teemoon.app.HomeServerJourneysTest ai.teemoon.app.PhoneModelJourneysTest ai.teemoon.app.PlacesJourneysTest ai.teemoon.app.SettingsJourneysTest ai.teemoon.app.TrustJourneysTest ai.teemoon.app.WebSearchJourneysTest ai.teemoon.app.GroundedTurnTest)
status=0
# NO HIDDEN CRASHES: Gradle's status alone passed a class whose instrumentation crashed part-way when the result
# still read failures="0" — the journeys after the crash never ran, so none failed. Each class's result directory and
# Gradle output go to tools/check_instrumentation.py, which holds them to the class's @Test count and the run's words.
results=app/build/outputs/androidTest-results/connected/debug; logs="${OUT:-build/journey-goldens}.logs"; mkdir -p "$logs"
# The notification prompt (POST_NOTIFICATIONS, asked at the first send) covers the app on a fresh install, and every
# later step then finds no compose hierarchy — two "failed" classes on 2026-10-02 that were a system dialog. Granted
# up front; harmless when the app is not installed yet (the first class installs it, and the grant then follows).
adb shell pm grant "$app_id" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
for cls in "${classes[@]}"; do
  args=(-Pandroid.testInstrumentationRunnerArguments.class=$cls -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true ${GRADLE_EXTRA:-})
  [ "$mode" = record ] && args+=(-Pandroid.testInstrumentationRunnerArguments.goldens=record)
  rm -rf "$results"; log="$logs/${cls##*.}.gradle.log"
  set +e; ./gradlew -q :app:connectedDebugAndroidTest "${args[@]}" 2>&1 | tee "$log"; s=${PIPESTATUS[0]}; set -e
  adb shell pm grant "$app_id" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
  [ $s -ne 0 ] && { echo "$cls FAILED"; status=$s; }
  set +e; python3 -I tools/check_instrumentation.py "$results" --source "$(ls app/src/{androidTest,sharedTest}/kotlin/ai/teemoon/app/${cls##*.}.kt 2>/dev/null)" --log "$log"; c=$?; set -e
  if [ $c -ne 0 ]; then echo "$cls CRASHED (instrumentation did not run to completion)"; if [ $status -eq 0 ]; then status=1; fi; fi
done
case "$mode" in
  record)
    mkdir -p "$assets"; adb pull "$remote/." "$assets/" >/dev/null
    echo "recorded $(find "$assets" -name '*.png' | wc -l | tr -d ' ') goldens across $(ls "$assets" | tr '\n' ' ') — review them, then commit"; exit $status ;;
  verify)
    out="${OUT:-build/journey-goldens}"; rm -rf "$out"; mkdir -p "$out"
    adb pull "$remote/." "$out/" >/dev/null 2>&1 || true
    if [ $status -ne 0 ]; then echo "journeys FAILED — actuals and diffs (if any step drifted) are in $out:"; ls "$out" 2>/dev/null; else echo "journeys green: every step matched its golden"; fi
    exit $status ;;
  *) echo "usage: $0 record|verify"; exit 2 ;;
esac
