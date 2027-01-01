#!/usr/bin/env bash
# Checks what a test inside the app cannot cause. A separate app with notification access, like the app of a watch, reads the player and presses
# its buttons. Android hides apps from each other, so a stand-in inside the test app does not show what happens on a phone. Then a headset button,
# another app that takes the sound and headphones that are pulled out happen, and the debug log must say why playback paused each time.
#
# Usage: scripts/check_outside_events.sh, with one emulator running and the debug app built (./gradlew :app:assembleDebug).
# It clears the data of the debug app, so it runs on an emulator only.
set -u
cd "$(dirname "$0")/.." || exit 1
source scripts/outside_app.sh

# The buttons of a watch arrive while the app is in the background.
home

watch pause > /dev/null
if until_player paused "$first" > /dev/null; then pass "Pause from a watch app"; else fail "Pause from a watch app"; fi
watch play > /dev/null
if until_player playing "$first" > /dev/null; then pass "Play from a watch app"; else fail "Play from a watch app"; fi
# Android hands the commands of an app over in their order, so the player has answered the one for the speed when it pauses.
watch faster > /dev/null
watch pause > /dev/null
until_player paused "$first" > /dev/null
watch play > /dev/null
until_player playing "$first" > /dev/null
speed="$(watch speed)"
if [ "$speed" = "1.0" ]; then pass "The speed stays when a watch app asks for another one"; else fail "The speed stays when a watch app asks for another one, and it is ${speed:-unknown}"; fi
watch pause > /dev/null
until_player paused "$first" > /dev/null
watch next > /dev/null
second=""
for _ in $(seq 1 30); do
  second="$(watch state)"; second="${second##*|}"
  [ -n "$second" ] && [ "$second" != "$first" ] && break
  sleep 1
done
if [ -n "$second" ] && [ "$second" != "$first" ]; then pass "Next from a watch app"; else fail "Next from a watch app"; fi
# The player is paused at the start of the second song, so Previous goes to the song before it.
watch previous > /dev/null
if [ "$second" != "$first" ] && until_player paused "$first" > /dev/null; then pass "Previous from a watch app"; else fail "Previous from a watch app"; fi

# Whether the debug log gets a line of the category $1 that matches $2. The columns of the file are the category, the time and the words.
logged() {
  for _ in $(seq 1 20); do
    adb shell run-as "$pkg" cat files/debug/events.log 2>/dev/null | awk -F'\t' -v category="$1" '$1 == category { print $3 }' | grep -qE -- "$2" && return 0
    sleep 1
  done
  return 1
}
check_log() { if logged "$1" "$2"; then pass "$3"; else fail "$3"; fi; }

check_log CTRL "^controller connected: $standin$" "The log names the app that connects"
check_log CTRL "^(play or pause|next|previous) from $standin$" "The log names the app that presses a button"

watch play > /dev/null
until_player playing "$first" > /dev/null
adb shell input keyevent KEYCODE_MEDIA_PLAY_PAUSE
if until_player paused "$first" > /dev/null; then pass "Pause from a headset button"; else fail "Pause from a headset button"; fi
check_log CTRL "^button MEDIA_PLAY_PAUSE from " "The log names the headset button"

watch play > /dev/null
until_player playing "$first" > /dev/null
[ "$(watch take)" = "taken" ] || fail "The stand-in could not take the sound"
if until_player paused "$first" > /dev/null; then pass "Pause when another app takes the sound"; else fail "Pause when another app takes the sound"; fi
check_log PLAYER "^pause: audio focus lost to another app$" "The log says that another app took the sound"

watch play > /dev/null
until_player playing "$first" > /dev/null
# Only the system may say that headphones were pulled out, so this needs the root of an emulator image without the Play Store.
if adb root > /dev/null 2>&1 && adb wait-for-device && [ "$(adb shell id -u | tr -d '\r')" = "0" ]; then
  adb shell am broadcast --receiver-foreground -a android.media.AUDIO_BECOMING_NOISY > /dev/null
  if until_player paused "$first" > /dev/null; then pass "Pause when headphones are pulled out"; else fail "Pause when headphones are pulled out"; fi
  check_log PLAYER "^pause: headphones disconnected$" "The log says that headphones were disconnected"
else
  echo "SKIP  Headphones that are pulled out: this emulator image gives no root"
fi

# Nothing of the log names a song or a file of the listener.
if adb shell run-as "$pkg" cat files/debug/events.log | grep -qE "Outside Song|outside-songs|song[123]\.wav"; then fail "The log names no file"; else pass "The log names no file"; fi

adb shell am force-stop "$pkg"
adb shell pm clear "$pkg" > /dev/null
# A check that asks for what is not there, such as a line in a log, passes on a device that is gone.
answers || exit 1
[ "$failed" = 0 ] && echo "All outside checks passed." || echo "An outside check failed."
exit "$failed"
