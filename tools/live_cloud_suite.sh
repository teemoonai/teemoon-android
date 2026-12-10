#!/usr/bin/env bash
# The live cloud cases (LiveCloudTurnsTest): the OpenRouter and NVIDIA presets over the REAL wire, with the host's own
# keys. Kept out of journey_goldens.sh on purpose — those journeys are offline and must stay so; these spend a few cents
# of OpenRouter credit and a few NVIDIA free-tier requests per run, and need the network.
#   TEEMOON_LIVE=1 tools/live_cloud_suite.sh              the teemoon AVD (emulator-5554, or $ANDROID_SERIAL if it names an emulator)
#   TEEMOON_LIVE=1 tools/live_cloud_suite.sh --device ID  a real device, ONLY when named. A connected run without
#                                          leaveApksInstalledAfterRun wiped the user's Pixel on 2026-09-17; this passes
#                                          it, but the phone is the user's, so it is never the default.
#   ... --brave                            also stage the two Brave keys and run the Brave cases (grounding, Brave Answers)
#   ... --dry-run                          print what would be staged and run; touch no device
# REAL KEYS (2026-12-02, after an $11 Brave Answers bill "just for testing"; docs/CI.md "Real keys"): nothing is staged
# unless TEEMOON_LIVE=1 is set — the script refuses and exits 2. The Brave keys also need --brave. The test class skips
# unless the runner passes teemoon_live (and teemoon_live_brave for its Brave cases), which only this script does. On
# exit, on every path, the app is cleared (AVD: `pm clear`; device: the e2e app is uninstalled), so no real key — not
# the staged file, not the copy the seed saved in the app's keystore — outlives the run.
# Keys: ~/.OPENROUTER_API_KEY, ~/.NVIDIA_API_KEY, ~/.NEAR_AI_API_KEY, ~/.XAI_API_KEY, ~/.FIREWORKS_API_KEY, and with --brave ~/.BRAVE_API_KEY, ~/.BRAVE_ANSWERS_API_KEY (the names UiTestSeeding.keyFileNames reads), pushed into the app's
# private uitest-host-keys/ and never printed. A missing file makes its cases skip, not fail — the run exits 0. NOTE: the
# JUnit XML under app/build/outputs/androidTest-results writes an assumption skip as <failure> with
# AssumptionViolatedException (tests=3 failures=3, exit code 0); trust the exit code, not that count.
set -euo pipefail
cd "$(dirname "$0")/.."
usage() { sed -n 2,19p "$0"; }
DEVICE=""; BRAVE=0; DRY=0
while [ $# -gt 0 ]; do case "$1" in
  --device) DEVICE="${2:?--device needs a serial}"; shift 2 ;;
  --brave) BRAVE=1; shift ;;
  --dry-run) DRY=1; shift ;;
  -h|--help) usage; exit 0 ;;
  *) echo "unknown argument $1" >&2; usage >&2; exit 2 ;;
esac; done
KEYS=".OPENROUTER_API_KEY .NVIDIA_API_KEY .NEAR_AI_API_KEY .XAI_API_KEY .FIREWORKS_API_KEY"
[ $BRAVE = 1 ] && KEYS="$KEYS .BRAVE_API_KEY .BRAVE_ANSWERS_API_KEY"
if [ "${TEEMOON_LIVE:-}" != 1 ]; then
  echo "refusing: this run stages REAL host keys and spends real money (keys: $KEYS)." >&2
  echo "set TEEMOON_LIVE=1 to mean it; add --brave only when the run must reach Brave (docs/CI.md, Real keys)." >&2
  exit 2
fi
RUNNER_LIVE=(-Pandroid.testInstrumentationRunnerArguments.teemoon_live=true)
[ $BRAVE = 1 ] && RUNNER_LIVE+=(-Pandroid.testInstrumentationRunnerArguments.teemoon_live_brave=true)
if [ $DRY = 1 ]; then
  echo "dry run: target ${DEVICE:-${ANDROID_SERIAL:-emulator-5554}}; would stage:"
  for f in $KEYS; do [ -s "$HOME/$f" ] && echo "  ~/$f" || echo "  ~/$f (missing: its cases skip)"; done
  echo "runner args: ${RUNNER_LIVE[*]}"; exit 0
fi
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home}"
# On a real device the app goes in as the E2E app (ai.teemoon.e2e), beside the store build and teemoon dev — never over either.
PKG=ai.teemoon; GX=""
# On a device: the e2e app (ai.teemoon.e2e), never teemoon dev — that one is release-signed with the owner's data, so a
# debug build cannot replace it without wiping it. The e2e app, with the staged keys in it, is uninstalled on exit.
if [ -n "$DEVICE" ]; then export ANDROID_SERIAL="$DEVICE"; PKG=ai.teemoon.e2e; GX=-Pteemoon.e2eId=true
else
  export ANDROID_SERIAL="${ANDROID_SERIAL:-emulator-5554}"
  case "$ANDROID_SERIAL" in emulator-*) ;; *) echo "refusing $ANDROID_SERIAL: not an emulator. Name a real device with --device." >&2; exit 2 ;; esac
fi
# Every exit, pass or fail or ^C: no key file left in /data/local/tmp, and the app holding the keys cleared — the
# staged files AND the Brave key the seed saved into the keystore with grounding on, which a later seeded run on this
# AVD would otherwise inherit (the 2026-12-02 bill audit). A device keeps its uninstall.
cleanup() {
  for f in $KEYS; do adb shell rm -f /data/local/tmp/$f >/dev/null 2>&1 || true; done
  if [ -n "$DEVICE" ]; then adb uninstall ai.teemoon.e2e.test >/dev/null 2>&1; adb uninstall ai.teemoon.e2e >/dev/null 2>&1; echo "uninstalled ai.teemoon.e2e"
  else adb shell pm clear "$PKG" >/dev/null 2>&1 && echo "cleared $PKG on $ANDROID_SERIAL (no key outlives the run)"; fi
}
adb get-state >/dev/null || { echo "no device $ANDROID_SERIAL" >&2; exit 2; }
# The phone's settings (tools/phone_settings.sh): saved to a host file before the run, put back on every exit, end-checked.
source tools/phone_settings.sh
ps_begin || exit $?
finish() { local s=$?; trap '' INT TERM HUP; cleanup; ps_end || exit 4; exit $s; }
trap finish EXIT
trap 'exit 130' INT TERM HUP
# The app must exist before its private directory can take the keys.
./gradlew -q :app:installDebug $GX
# The notification prompt (asked at the first send) covers the app on a fresh install, and every case after it finds
# no compose hierarchy — ten "failures" on a fresh AVD (the local audit, 2026-10-13). Granted up front.
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
staged=0
for f in $KEYS; do
  [ -s "$HOME/$f" ] || { echo "no ~/$f — its cases will skip"; continue; }
  adb push "$HOME/$f" /data/local/tmp/$f >/dev/null
  adb shell "run-as $PKG sh -c 'mkdir -p files/uitest-host-keys && rm -f files/uitest-host-keys/$f && cp /data/local/tmp/$f files/uitest-host-keys/$f'"
  adb shell rm /data/local/tmp/$f; staged=$((staged+1))
done
echo "staged $staged key file(s) on $ANDROID_SERIAL"
# LIVE_TEST=<method> runs one case; OLLAMA_ENDPOINT/OLLAMA_MODEL point L2 and the Ollama search case elsewhere
# (default: the Mac's own Ollama at 10.0.2.2; a phone with Tailscale takes the tailnet name).
# LIVE_ARGS="k=v k=v" passes instrumentation arguments through (cache_preset, cache_model, cache_plain_chat).
RUNNER_ARGS=()
for kv in ${LIVE_ARGS:-}; do
  case "$kv" in teemoon_live*) echo "refusing LIVE_ARGS $kv: the live switches come from TEEMOON_LIVE=1 and --brave only" >&2; exit 2 ;; esac
  RUNNER_ARGS+=("-Pandroid.testInstrumentationRunnerArguments.$kv")
done
./gradlew -q :app:connectedDebugAndroidTest \
  "-Pandroid.testInstrumentationRunnerArguments.class=ai.teemoon.app.LiveCloudTurnsTest${LIVE_TEST:+#$LIVE_TEST}" \
  ${OLLAMA_ENDPOINT:+"-Pandroid.testInstrumentationRunnerArguments.ollamaEndpoint=$OLLAMA_ENDPOINT"} \
  ${OLLAMA_MODEL:+"-Pandroid.testInstrumentationRunnerArguments.ollamaModel=$OLLAMA_MODEL"} \
  "${RUNNER_LIVE[@]}" ${RUNNER_ARGS[@]+"${RUNNER_ARGS[@]}"} -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true $GX
