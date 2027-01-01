#!/usr/bin/env bash
# Installs an app on the emulator, sends random touches to it with the Monkey of Android, and judges the run (see scripts/monkey_result.py).
#
# The Monkey is held to the app with -p, so it never opens another app or the settings of Android: it refuses every activity of another package and says so.
# The percentages leave out keys, trackball and other events, because a touch app needs touches, and an emulator without a hardware key would stop the Monkey
# for a percentage of keys that it cannot send. A touch is 60 percent, a swipe 28, a pinch 5, a turn of the screen 3 and a start of the app 4.
# The run takes a picture of the screen and notes which app is in front every MONKEY_SHOT_SECONDS, 60 when it is not set, so that the report shows what the
# touches reached. The Monkey stops at the first crash or the first app that does not answer, and the result holds the stack. For an app that does not answer
# the stack of its main thread is read from the traces of Android.
#
# With MONKEY_TEST_APK, the test app of the same build, the debug app runs signed in to the fake TIDAL (see scripts/monkey_holder.sh). The run then fails as well
# when the touches never opened the full player, when they reached fewer pages than MONKEY_PAGES, and when the app asked a server outside the phone.
#
# An emulator that is lost says nothing about the app. When it no longer answers and neither the Monkey nor the log of the emulator names a crash or an app that did not
# answer, the marker of the ready emulator goes, the loss is written down, and the job starts the emulator again once and runs the Monkey again.
#
# Usage: scripts/monkey_run.sh APK PACKAGE SEED EVENTS OUTPUT_FOLDER [LOGCAT_FILE]
# SEED is a whole number, and the same seed sends the same touches. MONKEY_THROTTLE is the pause between two events in milliseconds, 150 when it is not
# set. MONKEY_MAPPING is the mapping file of the shrinking, which turns the names in a stack back into the names of the source.
set -u
if [ "$#" -lt 5 ] || ! [[ "$3" =~ ^[0-9]+$ ]] || ! [[ "$4" =~ ^[1-9][0-9]*$ ]]; then
  echo "Usage: $0 APK PACKAGE SEED EVENTS OUTPUT_FOLDER [LOGCAT_FILE], with a whole number as SEED and EVENTS" >&2
  exit 2
fi
apk="$1"; package="$2"; seed="$3"; events="$4"; out="$5"; logcat="${6:-}"
throttle="${MONKEY_THROTTLE:-150}"
shot_seconds="${MONKEY_SHOT_SECONDS:-60}"
here="$(dirname "$0")"
# A run on an emulator that was started again finds nothing of the run before, such as the file that ends the holder.
rm -rf "${out:?}"/{screens,focus.txt,install.txt,monkey.txt,monkey.pid,anr-traces.txt,holder.txt,holder.pid,holder-over,uid.txt,network.txt,crash.txt,summary.md,TEST-monkey.xml}
mkdir -p "$out/screens" || exit 1
: > "$out/focus.txt"

# Whether the emulator answers. One that stands still takes the connection and never answers.
answers() { [ "$(timeout "${ALIVE_SECONDS:-15}" adb shell echo alive 2> /dev/null | tr -d '\r')" = alive ]; }

installed="$(adb install -g -r "$apk" 2>&1 | tr -d '\r')"
echo "$installed" > "$out/install.txt"
if ! grep -q '^Success' <<< "$installed"; then
  echo "::error::The app could not be installed: $installed"
  exit 1
fi

if [ -n "${MONKEY_TEST_APK:-}" ]; then
  "$here/monkey_holder.sh" start "$MONKEY_TEST_APK" "$package" "$out" || exit 1
fi

# The package that owns the window with the focus, from the dump of the window service. A window of the system, such as a dialog of the quick settings, has a
# title that names no package, so only its owner tells whose window it is.
focus_owner() {
  awk '/^  Window #[0-9]+ Window\{/ { sub(/.*Window\{/, ""); window = $1 }
    window != "" && /mOwnerUid=.* package=/ && !(window in owners) { value = $0; sub(/.* package=/, "", value); sub(/ .*/, "", value); owners[window] = value }
    /mCurrentFocus=Window\{/ && focus == "" { value = $0; sub(/.*mCurrentFocus=Window\{/, "", value); sub(/ .*/, "", value); focus = value }
    END { print owners[focus] }'
}

# A picture of the screen and the app that is in front, every MONKEY_SHOT_SECONDS. The window service names the app in front on every version of Android.
sample() {
  timeout 30 adb exec-out screencap -p > "$out/screens/$1.png" 2> /dev/null || rm -f "$out/screens/$1.png"
  local window front
  window="$(timeout 30 adb shell dumpsys window 2> /dev/null | tr -d '\r')"
  front="$(grep -E 'mCurrentFocus|mFocusedApp' <<< "$window" | tr '\n' ' ')"
  echo "t=$2 ${front}mOwner=$(focus_owner <<< "$window")" >> "$out/focus.txt"
}
began=$SECONDS
(
  trap 'kill "$pause" 2> /dev/null; exit 0' TERM
  number=0
  while true; do
    sleep "$shot_seconds" & pause=$!
    wait "$pause"
    number=$((number + 1))
    sample "$(printf '%03d' "$number")" "$((SECONDS - began))"
    # The Monkey on an emulator that stands still would wait until the limit of the step, so its adb is ended after two questions without an answer.
    answers || { sleep 5; answers; } || kill "$(cat "$out/monkey.pid" 2> /dev/null)" 2> /dev/null
  done
) > /dev/null 2>&1 &
sampler=$!
trap 'kill "$sampler" 2> /dev/null' EXIT

echo "Seed $seed, $events events, $throttle ms between events. The same seed sends the same touches."
{
  adb shell monkey -p "$package" -s "$seed" --throttle "$throttle" \
    --pct-touch 60 --pct-motion 28 --pct-pinchzoom 5 --pct-rotation 3 --pct-appswitch 4 \
    --pct-trackball 0 --pct-nav 0 --pct-majornav 0 --pct-syskeys 0 --pct-flip 0 --pct-anyevent 0 \
    -v -v "$events" &
  echo "$!" > "$out/monkey.pid"
  wait "$!"
} 2>&1 | tee "$out/monkey.txt" | grep --line-buffered -E '^(:Monkey|\*\*|// |Events injected|##)|// Sending event #[0-9]*000$'
code="${PIPESTATUS[0]}"
seconds=$((SECONDS - began))
kill "$sampler" 2> /dev/null
lost=()
if answers; then
  sample final "$seconds"
  [ -z "${MONKEY_TEST_APK:-}" ] || "$here/monkey_holder.sh" stop "$package" "$out"
else
  lost=(--lost)
  # The test that holds the app ends with the emulator, and its script must not end the Monkey of the next start.
  touch "$out/holder-over"
  [ ! -f "$out/holder.pid" ] || kill "$(cat "$out/holder.pid")" 2> /dev/null
fi

# The Monkey cannot read the traces that Android writes for an app that does not answer, and says so. The emulators of the checks allow root, so the traces of
# the ANR are read here: the newest file of the folder holds the stacks of the threads at the time of the ANR, also when the app has not woken since.
if grep -q '^// NOT RESPONDING: ' "$out/monkey.txt"; then
  timeout 60 adb root > /dev/null 2>&1
  timeout 60 adb wait-for-device
  newest="$(timeout 30 adb shell 'ls -t /data/anr | head -n 1' 2> /dev/null | tr -d '\r')"
  [ -n "$newest" ] && timeout 60 adb shell "cat /data/anr/$newest" > "$out/anr-traces.txt" 2> /dev/null
fi

arguments=(--log "$out/monkey.txt" --events "$events" --seed "$seed" --package "$package" --exit-code "$code" --focus "$out/focus.txt"
  --junit "$out/TEST-monkey.xml" --summary "$out/summary.md" --seconds "$seconds")
[ -n "$logcat" ] && arguments+=(--logcat "$logcat")
[ -s "$out/anr-traces.txt" ] && arguments+=(--anr-traces "$out/anr-traces.txt")
[ -n "${MONKEY_MAPPING:-}" ] && arguments+=(--mapping "$MONKEY_MAPPING")
[ -n "${MONKEY_TEST_APK:-}" ] && arguments+=(--holder "$out/holder.txt" --network "$out/network.txt" --crash-log "$out/crash.txt" --pages "${MONKEY_PAGES:?Set MONKEY_PAGES to the pages that a run has to reach}")
python3 "$here/monkey_result.py" "${arguments[@]}" "${lost[@]}"
judged=$?
if [ "$judged" = 3 ]; then
  python3 "$here/lost_emulators.py" --add "the random touches"
  rm -f "${EMULATOR_READY_FILE:-build-log/emulator-ready}"
fi
exit "$judged"
