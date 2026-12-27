#!/usr/bin/env bash
# Runs one example in the debug app on the connected device or emulator, prints what it prints,
# and exits with its status:
#
#   ./run.sh gateway-chat-completions
#
# The NEARAI_ variables of this shell, the key among them, go through standard input into the app's
# private storage. The app reads them once and deletes them. So the key is never an argument, an
# intent extra or a line in a log, where other programs could read it.
set -euo pipefail

program="${1:?usage: ./run.sh PROGRAM}"
app=ai.teemoon.nearai.examples

# run-as works only for a debug build.
write_private_file() { adb shell "run-as $app sh -c 'umask 077; mkdir -p files; cat > files/$1'"; }

if [ -n "${NEARAI_IMAGE_PATH:-}" ]; then
  write_private_file image.png <"$NEARAI_IMAGE_PATH"
  export NEARAI_IMAGE_PATH="/data/data/$app/files/image.png"
fi
env | { grep '^NEARAI_' || true; } | write_private_file environment

# logcat can start only at a whole second: begin one that no earlier run has written in.
sleep 1
since="$(adb shell date "'+%m-%d %H:%M:%S.000'" | tr -d '\r')"
adb shell am start -n "$app/.MainActivity" --es program "'$program'" >/dev/null 2>&1

lines="$(mktemp -d)/lines"
mkfifo "$lines"
adb logcat -v raw -T "$since" -s nearai-example >"$lines" &
trap 'kill $! 2>/dev/null; rm -r "$(dirname "$lines")"' EXIT
while IFS= read -r -t 300 line; do
  case "$line" in
    "exit "*) exit "${line#exit }" ;;
    "--------- beginning of "*) ;;
    *) printf '%s\n' "$line" ;;
  esac
done <"$lines"
echo "No output for 300 seconds, or the device is gone." >&2
exit 1
