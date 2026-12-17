# Sourced by every device job script (bash): the phone's global settings a run may change, saved on the HOST before the
# run and put back after it, pass, fail, interrupt or a dead run.
#
# Why (the maintainer's Pixel, 2026-12-08): window_animation_scale, transition_animation_scale and animator_duration_scale all
# read 0 on his phone after a day of device runs. The scripts "restored what they found" (1a150cee), and that had a
# hole: the smoke logs read 1 up to 12:14 and 0 from 16:01; at ~15:00 the Pixel dropped off USB mid-tour, the EXIT
# trap's restore could not reach it, and every later run FOUND 0 and "restored" 0. Gradle's
# testOptions.animationsDisabled (am instrument --no-window-animation) zeroes the three for each instrumentation and
# relies on the run ending cleanly to put them back; a run killed mid-way leaves them at 0.
# His rule: never change his phone's global settings without his OK, or save and restore them on every exit.
#
# Again (the maintainer's Pixel, 2026-12-09: "Pixel doesnt have char animation again"): a tour SIGTERMed mid-instrumentation at
# 01:40Z did not finish its exit restore and left its saved file. The 01:41Z job "restored from it first" and printed
# window 1.0 / transition 0 / animator 0 "as found" at both ends, then deleted the file. From the code, that pass needs
# the file's transition and animator lines to hold 0, or to be skipped (empty, missing or truncated: ps_restore and
# ps_check skipped lines without a value and compared only the lines present), or (less likely) to hold null, restored
# by `settings delete`, which may leave the window manager's live scale at 0. Which one is unproven: the file was
# deleted. Every path trusted the file as it stood; none asked a real phone's scales to be non-zero.
# The maintainer, in pm, 2026-12-09: "If u are installing builds on android then you can change the animation settings back".
#
# The rules here:
#   - The originals go to $TEEMOON_DEVICE_SETTINGS_DIR/<serial>.saved (default ~/.teemoon-device-settings), written
#     ONLY when no such file exists. The file holds the owner's true values, never a test's.
#   - A saved file is VALIDATED before anything trusts it (2026-12-09): every key present once with a value, and on a
#     real phone no scale that is 0 or not a number. An invalid file is never restored from: the job stops loudly
#     ("not usable"), the file is kept for inspection, and only the scales are put to 1 (the maintainer's rule above).
#   - At the START of a job, an existing file means an earlier run died (or its restore could not reach the device):
#     restore from it first. If the device is not reachable for that, the job stops.
#   - A real phone's three scales (not emulator-*) END EVERY JOB AT 1 (the maintainer 2026-12-09, quoted above): any scale that
#     is not 1 is put to 1, read back, and logged "<key> was <before>, set to 1, reads <after>"; a read-back that is not
#     1 fails loudly. The same at the start, so a 0 is never saved as his value. Night mode and rotation restore from
#     the validated file. Emulators keep save-as-found for all of them.
#   - On exit (the caller's EXIT trap; INT/TERM/HUP exit through it): restore from the file. The file is deleted only
#     when the restore reached the device and the end check passed; otherwise it is kept for the next job's start.
#     The exit function ignores INT/TERM/HUP first: a second signal in the trap (the TERM trap's `exit 130`) used to
#     end the shell before ps_end ran. smoke_tour.sh restores before it uninstalls.
#   - The end check reads the three scales, the night mode and the rotation and fails loudly ("PHONE SETTINGS NOT
#     RESTORED") when they differ from the saved originals, or, with no file, when the scales are not 1/1/1. On a real
#     phone it compares ALL THREE scales to 1 whatever the file says, and never skips a key.
#   - Nested jobs (smoke_tour.sh -> device.sh): the outermost job owns the file; inner ones do nothing.
#
# Use:   source "$(dirname "$0")/phone_settings.sh"; ps_begin || exit $?
#        cleanup() { local s=$?; trap '' INT TERM HUP; ...; ps_end || exit 4; exit $s; }
#        trap cleanup EXIT; trap 'exit 130' INT TERM HUP
# Also an entry point (tools/pixel_install.py, before and after it installs):
#   bash tools/phone_settings.sh check   read-only: fails on a leftover saved file, or on a 0 / unreadable scale
#   bash tools/phone_settings.sh heal    a real phone's scales to 1 (logged, read back); nothing else
# Tests: tools/test_phone_settings.py (a fake adb; never a device).

PS_SCALES="window_animation_scale transition_animation_scale animator_duration_scale"
PS_ROTATION="accelerometer_rotation user_rotation"
PS_KEYS="global/window_animation_scale global/transition_animation_scale global/animator_duration_scale system/accelerometer_rotation system/user_rotation uimode/night"
ps_owner=0

ps_serial() { if [ -n "${ANDROID_SERIAL:-}" ]; then echo "$ANDROID_SERIAL"; else adb get-serialno 2>/dev/null | tr -d '\r'; fi; }
ps_file() { echo "${TEEMOON_DEVICE_SETTINGS_DIR:-$HOME/.teemoon-device-settings}/$(ps_serial).saved"; }
ps_reachable() { [ "$(adb get-state 2>/dev/null | tr -d '\r')" = device ]; }
ps_real() { case "$(ps_serial)" in emulator-*|'') return 1 ;; esac; return 0; }   # a physical phone, not the AVD
ps_get() {  # $1 = global|system|uimode, $2 = key
  if [ "$1" = uimode ]; then adb shell cmd uimode night 2>/dev/null | tr -d '\r' | sed 's/^Night mode: //'
  else adb shell settings get "$1" "$2" 2>/dev/null | tr -d '\r'; fi
}
ps_put() {  # $1 = namespace, $2 = key, $3 = value
  if [ "$1" = uimode ]; then adb shell cmd uimode night "$3" >/dev/null 2>&1
  elif [ "$3" = null ]; then adb shell settings delete "$1" "$2" >/dev/null 2>&1
  else adb shell settings put "$1" "$2" "$3" >/dev/null 2>&1; fi
}
ps_same() {  # numeric values compare as numbers (1 = 1.0); others as strings
  case "$1$2" in *[!0-9.]*|'') [ "$1" = "$2" ] ;; *) awk -v a="$1" -v b="$2" 'BEGIN { exit !(a + 0 == b + 0) }' ;; esac
}
ps_is_zero() { case "$1" in *[!0-9.]*|'') return 1 ;; esac; awk -v a="$1" 'BEGIN { exit !(a + 0 == 0) }'; }
ps_is_scale() { case " $PS_SCALES " in *" $1 "*) return 0 ;; esac; return 1; }
ps_read_all() {  # "ns key value" lines, the current values
  local k
  for k in $PS_SCALES; do echo "global $k $(ps_get global "$k")"; done
  for k in $PS_ROTATION; do echo "system $k $(ps_get system "$k")"; done
  echo "uimode night $(ps_get uimode night)"
}

# A saved file is trusted only when every key is there once with a value, and (a real phone) no scale is 0 or garbage.
# Prints the problems and returns 1 otherwise. (2026-12-09: an empty, truncated or zero file passed "as found".)
ps_validate() {  # $1 = the file
  local real=0; ps_real && real=1
  local why; why=$(awk -v keys="$PS_KEYS" -v real="$real" '
    BEGIN { n = split(keys, K, " "); for (i = 1; i <= n; i++) want[K[i]] = 1 }
    NF == 0 { next }
    { id = $1 "/" $2
      if (!(id in want)) { bad = bad " unexpected line \"" $0 "\""; next }
      seen[id]++
      if (NF != 3) { bad = bad " " id " has no value"; next }
      if (real && $1 == "global" && $3 != "null" && ($3 !~ /^[0-9]*\.?[0-9]+$/ || $3 + 0 == 0))
        bad = bad " " $2 "=" $3 " (a 0 is never the owner'\''s scale)" }
    END { for (i = 1; i <= n; i++) { k = K[i]; if (!(k in seen)) bad = bad " " k " missing"; else if (seen[k] > 1) bad = bad " " k " repeated" }
          printf "%s", bad }' "$1")
  [ -z "$why" ] && return 0
  echo "$why"; return 1
}

# The maintainer 2026-12-09, in pm: "If u are installing builds on android then you can change the animation settings back".
# A real phone's three scales go to 1 wherever they are not 1, each logged before/after and read back. Returns 1 (loud)
# when a read-back is not 1. Emulators: nothing (their scales are saved and restored as found).
ps_heal_scales() {
  ps_real || return 0
  local k now after bad=""
  for k in $PS_SCALES; do
    now=$(ps_get global "$k")
    ps_same "$now" 1 && continue
    ps_put global "$k" 1; after=$(ps_get global "$k")
    echo "phone settings: $k was ${now:-<unreadable>}, set to 1, reads ${after:-<unreadable>}" >&2
    ps_same "$after" 1 || bad="$bad $k=${after:-<unreadable>}"
  done
  [ -z "$bad" ] && return 0
  echo "PHONE SETTINGS NOT RESTORED on $(ps_serial): the animation scales read back$bad after being set to 1" >&2
  return 1
}

# Put back every saved value that differs. Returns 1 (and keeps the file) when the device cannot be reached or the file
# is not valid. A real phone's scales are left to ps_heal_scales (1, whatever the file says).
ps_restore() {
  local f; f=$(ps_file); [ -f "$f" ] || return 0
  local why; why=$(ps_validate "$f") || {
    echo "PHONE SETTINGS NOT RESTORED: the saved file $f is not usable:$why; nothing restored from it, the file is kept for inspection" >&2
    return 1; }
  if ! ps_reachable; then
    echo "PHONE SETTINGS NOT RESTORED: $(ps_serial) is not reachable; the originals stay in $f and the next device job puts them back first" >&2
    return 1
  fi
  local real=0; ps_real && real=1
  local ns k v now
  while read -r ns k v; do
    [ -n "$k" ] || continue   # a blank line; ps_validate has held every key to a value
    [ "$real" = 1 ] && [ "$ns" = global ] && ps_is_scale "$k" && continue
    now=$(ps_get "$ns" "$k")
    ps_same "$now" "$v" || ps_put "$ns" "$k" "$v"
  done < "$f"
  return 0
}

# The end check: the current values against the saved originals (or 1/1/1 for the scales with no file). On a real
# phone all three scales are held to 1 whatever the file says, and the file must be valid.
ps_check() {
  local f; f=$(ps_file); local bad="" ns k v now real=0
  ps_real && real=1
  ps_reachable || { echo "PHONE SETTINGS NOT RESTORED: $(ps_serial) is not reachable; cannot read its settings" >&2; return 1; }
  if [ -f "$f" ]; then
    local why; why=$(ps_validate "$f") || bad="$bad the saved file is not usable:$why;"
    while read -r ns k v; do
      [ -n "$k" ] && [ -n "$v" ] || continue   # an invalid file is already failed above
      [ "$real" = 1 ] && [ "$ns" = global ] && ps_is_scale "$k" && continue
      now=$(ps_get "$ns" "$k"); ps_same "$now" "$v" || bad="$bad $k=$now (was $v)"
    done < "$f"
  fi
  for k in $PS_SCALES; do
    now=$(ps_get global "$k")
    if [ "$real" = 1 ]; then ps_same "$now" 1 || bad="$bad $k=${now:-<unreadable>} (expected 1)"
    elif [ ! -f "$f" ]; then [ "$now" = null ] || ps_same "$now" 1 || bad="$bad $k=$now (expected 1)"; fi
  done
  local scales=""; for k in $PS_SCALES; do scales="$scales $k=$(ps_get global "$k")"; done
  if [ -n "$bad" ]; then echo "PHONE SETTINGS NOT RESTORED on $(ps_serial):$bad" >&2; return 1; fi
  echo "phone settings at the end ($(ps_serial)):$scales — as found"
}

ps_begin() {
  if [ -n "${PS_OWNER:-}" ] && [ "$PS_OWNER" != "$$" ]; then return 0; fi   # nested: the outer job owns the file
  local serial; serial=$(ps_serial)
  [ -n "$serial" ] || { echo "phone settings: no device serial (set ANDROID_SERIAL)" >&2; return 3; }
  local f; f=$(ps_file); mkdir -p "$(dirname "$f")"
  if [ -f "$f" ]; then
    local why; why=$(ps_validate "$f") || {
      echo "PHONE SETTINGS: $f exists (an earlier run died) but is not usable:$why" >&2
      echo "  Nothing is restored from it and nothing runs; the file is kept for inspection. Move it aside once the phone's" >&2
      echo "  night mode and rotation are checked by hand." >&2
      ps_reachable && ps_heal_scales   # never leave a scale at 0 (the maintainer 2026-12-09)
      return 3; }
    echo "phone settings: $f exists, so an earlier run died or could not reach $serial at its end; restoring from it first" >&2
    ps_restore || return 3
    ps_heal_scales || return 3
    ps_check || return 3
  else
    ps_reachable || { echo "phone settings: $serial is not reachable" >&2; return 3; }
    # a real phone's scales are 1 before they are saved: a 0 (a dead earlier run) is never saved as his value
    ps_heal_scales || return 3
    local now; now=$(ps_read_all)
    if echo "$now" | awk 'NF < 3 { bad = 1 } END { exit !bad }'; then
      echo "phone settings: could not read every setting on $serial; nothing saved, nothing run" >&2; return 3
    fi
    ( set -C; echo "$now" > "$f" ) 2>/dev/null || { echo "phone settings: $f appeared meanwhile; not overwritten" >&2; return 3; }
    local why; why=$(ps_validate "$f") || { echo "PHONE SETTINGS: the file just saved is not usable:$why; kept in $f, nothing run" >&2; return 3; }
  fi
  ps_owner=1; export PS_OWNER=$$
  return 0
}

# The caller's EXIT trap: restore, scales to 1 (a real phone), end check, and drop the file only when all held.
ps_end() {
  trap '' INT TERM HUP   # a second signal must not cut the restore short (the caller's exit function does this first too)
  [ "$ps_owner" = 1 ] || return 0
  local f ok=0; f=$(ps_file)
  ps_restore || ok=1
  if ps_reachable; then ps_heal_scales || ok=1; fi
  if [ "$ok" = 0 ]; then ps_check || ok=1; fi
  if [ "$ok" != 0 ]; then echo "  the originals stay in $f" >&2; return 1; fi
  rm -f "$f"
  ps_owner=0
  return 0
}

# The read-only check (tools/pixel_install.py before and after it installs): a leftover saved file, or a real phone's
# scale at 0 or unreadable, fails loudly. Nothing on the phone is changed.
ps_guard_check() {
  local serial; serial=$(ps_serial)
  [ -n "$serial" ] || { echo "phone settings: no device serial (set ANDROID_SERIAL)" >&2; return 3; }
  ps_reachable || { echo "phone settings: $serial is not reachable" >&2; return 3; }
  local f bad="" k now; f=$(ps_file)
  # A file whose owner (ps_begin's exported PS_OWNER) is still running is that job's own, saved for its exit: proof_clips.sh
  # saves, then installs through pixel_install.py, whose guard runs this check (2026-12-10: every Pixel clip run refused).
  if [ -f "$f" ] && ! { [ -n "${PS_OWNER:-}" ] && kill -0 "$PS_OWNER" 2>/dev/null; }; then
    bad="$bad a saved file $f is left by a run that died (the next device job restores from it, or check it by hand);"
  fi
  if ps_real; then
    for k in $PS_SCALES; do
      now=$(ps_get global "$k")
      if [ -z "$now" ] || ps_is_zero "$now"; then bad="$bad $k=${now:-<unreadable>}"; fi
    done
  fi
  if [ -n "$bad" ]; then echo "PHONE SETTINGS on $serial:$bad" >&2; return 1; fi
  local scales=""; for k in $PS_SCALES; do scales="$scales $k=$(ps_get global "$k")"; done
  echo "phone settings ok ($serial):$scales"
}

if [ "${BASH_SOURCE[0]}" = "$0" ]; then   # run, not sourced
  case "${1:-}" in
    check) ps_guard_check; exit $? ;;
    heal) [ -n "$(ps_serial)" ] && ps_reachable || { echo "phone settings: no reachable device" >&2; exit 3; }
          ps_heal_scales || exit 1
          echo "phone settings: the animation scales on $(ps_serial) read 1" ; exit 0 ;;
    *) echo "usage: bash tools/phone_settings.sh check|heal   (ANDROID_SERIAL names the device)" >&2; exit 2 ;;
  esac
fi
