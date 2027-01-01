#!/usr/bin/env bash
# Checks that one press of play is enough when no screen of the app is open. The process of the app is ended before each press, and then a headset, a watch,
# the widget on a home screen and a car each press play once. The song of the saved queue has to play, and Android has to play the sound of the app. A press
# that brings the queue back and leaves it paused is a failure, and no press is sent twice.
#
# Usage: scripts/check_first_press.sh, with one emulator running and the debug app built (./gradlew :app:assembleDebug).
# It clears the data of the debug app, so it runs on an emulator only.
set -u
cd "$(dirname "$0")/.." || exit 1
source scripts/outside_app.sh

uid="$(adb shell run-as "$pkg" id -u | tr -d '\r')"
# On Android 13 and earlier only the root of the emulator can end a process.
adb root > /dev/null 2>&1 && adb wait-for-device

# How often the debug log holds the text $1.
times() { adb shell run-as "$pkg" cat files/debug/events.log | grep -c "$1"; }

process_of_the_app() { adb shell pidof "$pkg" | tr -d '\r'; }
end_process() { adb shell kill -9 "$1" 2>/dev/null || adb shell run-as "$pkg" kill -9 "$1"; }

# An app whose button was pressed may start its services for some seconds. The time is ended, so that the press before does not help the next one.
forget_presses() { adb shell cmd deviceidle tempwhitelist -r "$pkg" > /dev/null; }

# Ends the player and the process, as Android does with an app that nobody used for a while. Android then starts the process again for the press. The
# service is stopped first, because Android starts the process of a service that is still wanted again by itself.
end_app() {
  local process
  home
  adb shell am stopservice -n "$pkg/$code.playback.PlaybackService" > /dev/null
  for _ in $(seq 1 30); do
    process="$(process_of_the_app)"
    [ -z "$process" ] && forget_presses && return 0
    end_process "$process"
    sleep 1
  done
  echo "The process of the app did not end."
  return 1
}

# Android ends the process of a player when it needs the memory, and starts the player again by itself, without its queue. The button then reaches a player
# that runs and is empty. Android's limits for apps in the background can end that player in the moment of its start ("Stopping service due to app
# idle"), unless the app is on the list of apps that may run, where Android puts it for a while after a press. The app is put there, so that it stays.
player_starts_again() {
  local before
  home
  adb shell cmd deviceidle tempwhitelist -d 60000 "$pkg" > /dev/null
  before="$(times "playback service started")"
  end_process "$(process_of_the_app)"
  # The player writes its first line before other apps can see it.
  for _ in $(seq 1 30); do
    [ "$(times "playback service started")" -gt "$before" ] && [[ "$(watch state)" == "$pkg|"* ]] && forget_presses && return 0
    sleep 1
  done
  echo "Android did not start the player again."
  return 1
}

# The other way: the player that Android started again is ended, and no app sees it any more. Android's limits do that only in a moment that a check
# cannot choose, so the player is stopped here.
player_is_ended_again() {
  player_starts_again || return 1
  adb shell am stopservice -n "$pkg/$code.playback.PlaybackService" > /dev/null
  for _ in $(seq 1 30); do
    [[ "$(watch state)" != "$pkg|"* ]] && return 0
    sleep 1
  done
  echo "The player that Android started again did not end."
  return 1
}

# Shows the widget of the app on a home screen, and prints where its play button is.
widget_button() {
  local place
  adb shell am start -W -n "$standin/.HomeScreen" --es app "$pkg" > /dev/null
  for _ in $(seq 1 30); do
    place="$(watch widget)"
    [[ "$place" =~ ^[0-9]+\ [0-9]+$ ]] && echo "$place" && return 0
    sleep 1
  done
  echo "The widget did not show." >&2
  return 1
}

# Whether Android plays the sound of the app now.
sounds() { adb shell dumpsys audio | tr -d '\r' | grep "u/pid:$uid/" | grep -q "state:started"; }

# Runs the command after the name of the check, which presses play once. The song plays then, and three seconds later it still plays and is heard.
one_press() {
  local name="$1"
  shift
  if "$@" && until_player playing 'Outside Song *' 15 > /dev/null && sleep 3 && until_player playing 'Outside Song *' 1 > /dev/null && sounds; then
    pass "$name"
  else
    fail "$name"
    adb shell run-as "$pkg" tail -n 12 files/debug/events.log
  fi
}

on_a_headset() { end_app && adb shell input keyevent "$1"; }
on_a_headset_after_a_restart() { player_starts_again && adb shell input keyevent "$1"; }
on_a_watch_after_a_restart() { player_starts_again && [ "$(watch play)" != "none" ]; }
# A watch that finds no player of the app sends the button as a key. Android gives it to the player that played last, also while another app, such as
# the search of Google on Android 13, holds a session of its own.
on_a_watch_that_sees_no_player() { player_is_ended_again && [ "$(watch key)" = "pressed" ]; }
# Android asks the app for a widget that is new, which starts the process. So the widget is shown once before the process ends.
on_the_widget() {
  local across down
  widget_button > /dev/null && end_app && read -r across down <<< "$(widget_button)" && adb shell input tap "$across" "$down"
}
in_a_car() { end_app && [ "$(watch drive)" = "pressed" ]; }

# Android 15 gives an app the sound for ten seconds after another app pressed its button, so the first press waits until they are over.
sleep 10
# The button on a cable sends MEDIA_PLAY_PAUSE, and a Bluetooth headset sends MEDIA_PLAY.
one_press "One press of the button on a cable plays the saved queue" on_a_headset KEYCODE_MEDIA_PLAY_PAUSE
one_press "One press on a Bluetooth headset plays the saved queue" on_a_headset KEYCODE_MEDIA_PLAY
one_press "One press on a headset plays the saved queue after Android ended the player" on_a_headset_after_a_restart KEYCODE_MEDIA_PLAY_PAUSE
one_press "One press on a watch that sees no player plays the saved queue" on_a_watch_that_sees_no_player
one_press "One press on a watch that sees the player that Android started again plays the saved queue" on_a_watch_after_a_restart
one_press "One tap on the widget plays the saved queue" on_the_widget
one_press "One press in a car plays the saved queue" in_a_car
watch park > /dev/null

# A press with no saved queue has nothing to play. The button of a headset starts the player with the promise that it moves to the foreground, and Android
# ends an app that does not keep it. So the player has to end by itself.
ends_by_itself() {
  local before
  end_app && [ "$(app forget)" = "forgotten" ] && end_app || return 1
  before="$(times "playback service stopped")"
  adb shell input keyevent KEYCODE_MEDIA_PLAY_PAUSE
  for _ in $(seq 1 10); do
    [ "$(times "playback service stopped")" -gt "$before" ] && return 0
    sleep 1
  done
  return 1
}
if ends_by_itself; then pass "The player ends after a press with no saved queue"; else fail "The player ends after a press with no saved queue"; fi

adb shell am force-stop "$pkg"
adb shell pm clear "$pkg" > /dev/null
# A check that asks for what is not there, such as a line in a log, passes on a device that is gone.
answers || exit 1
[ "$failed" = 0 ] && echo "One press was enough each time." || echo "One press was not enough."
exit "$failed"
