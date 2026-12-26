#!/usr/bin/env bash
# Holds the app on the fake TIDAL while the Monkey touches it (see scripts/monkey_run.sh).
#
# The fake TIDAL of the device tests lives in the process of the app. The device test MonkeyHolderTest signs the app in to it, opens the app and waits, and the
# Monkey touches the app from outside. "start" installs the test app, starts that test and returns when the app is ready for the touches. The reports of the test
# go into OUTPUT_FOLDER/holder.txt while it runs, so they are there when the app crashes and the test with it. "stop" ends the test after the Monkey.
#
# Without the test the app would have no fake TIDAL, so the Monkey is stopped when the test ends before it. It gets MONKEY_GRACE_SECONDS, 10 when it is not
# set, because after a crash it has a stack to print and stops by itself. The Monkey is stopped as well when the test reports that the main thread gives no answer.
#
# When the app crashes, the runner of the test writes the stack of every thread into the log. On Android 16 the connection to the emulator broke at that moment, and
# the Monkey and its report were cut off with it. So these stacks are switched off, and "stop" reads the crashes that Android kept into OUTPUT_FOLDER/crash.txt.
#
# The run closes two ways out of the app. The firewall of the emulator refuses every packet that the app sends to a place outside the phone, and "stop" writes
# how many it refused into OUTPUT_FOLDER/network.txt. This needs adb as root. The status bar is set as during the first setup of a phone, without the notification
# shade, Home and the recent apps, so that no touch turns the Wi-Fi off or opens the settings.
#
# Usage: scripts/monkey_holder.sh start TEST_APK PACKAGE OUTPUT_FOLDER
#        scripts/monkey_holder.sh stop PACKAGE OUTPUT_FOLDER
# MONKEY_READY_SECONDS limits the wait for the app, 300 when it is not set.
set -u
TEST=io.github.yyan115.opentune.MonkeyHolderTest
REPORT="^INSTRUMENTATION_STATUS: monkey"

fail() { echo "::error::$1"; exit 1; }

# The test itself, in the background from the start to the stop.
hold() {
  local package="$1" out="$2" runner="$3" instrument
  adb shell am instrument -r -w -e class "$TEST" -e monkey true "$runner" > "$out/holder.txt" 2>&1 < /dev/null &
  instrument=$!
  while kill -0 "$instrument" 2> /dev/null && ! grep -q "$REPORT.frozen=" "$out/holder.txt"; do sleep 1; done
  if [ -f "$out/holder-over" ]; then wait "$instrument"; return; fi
  sleep "${MONKEY_GRACE_SECONDS:-10}"
  adb shell 'monkey="$(pidof com.android.commands.monkey)" && kill $monkey' < /dev/null
}

start() {
  local apk="$1" package="$2" out="$3" installed uid runner table pid
  installed="$(adb install -g -r "$apk" 2>&1 | tr -d '\r')"
  grep -q '^Success' <<< "$installed" || fail "The test app could not be installed: $installed"
  [ "$(adb shell id -u | tr -d '\r')" = 0 ] || fail "The firewall of the emulator needs adb as root."
  uid="$(adb shell run-as "$package" id -u | tr -d '\r')"
  [[ "$uid" =~ ^[0-9]+$ ]] || fail "The user of the app was not found: $uid"
  for table in iptables ip6tables; do
    adb shell "$table -w -I OUTPUT ! -o lo -m owner --uid-owner $uid -j REJECT" || fail "The network of the app could not be closed with $table."
  done
  echo "$uid" > "$out/uid.txt"
  adb shell cmd statusbar disable-for-setup true
  adb shell setprop log.tag.THREAD_STATE S
  runner="$(adb shell pm list instrumentation | tr -d '\r' | sed -n "s/^instrumentation:\(.*\) (target=$package)\$/\1/p" | head -n 1)"
  [ -n "$runner" ] || fail "The test app has no runner for $package."
  : > "$out/holder.txt"
  "$0" hold "$package" "$out" "$runner" > /dev/null 2>&1 < /dev/null &
  pid=$!
  echo "$pid" > "$out/holder.pid"
  for ((second = 0; second < ${MONKEY_READY_SECONDS:-300}; second++)); do
    if grep -q "$REPORT.ready=" "$out/holder.txt"; then echo "The app is signed in to the fake TIDAL after $second seconds."; return; fi
    kill -0 "$pid" 2> /dev/null || break
    sleep 1
  done
  cat "$out/holder.txt"
  fail "The app was not ready for the Monkey after $second seconds. The output of the test that holds it is above."
}

stop() {
  local package="$1" out="$2" pid uid table packets
  touch "$out/holder-over"
  timeout 60 adb wait-for-device
  adb shell run-as "$package" touch files/monkey-over
  pid="$(cat "$out/holder.pid")"
  for ((second = 0; second < ${MONKEY_STOP_SECONDS:-60}; second++)); do
    kill -0 "$pid" 2> /dev/null || break
    sleep 1
  done
  kill -0 "$pid" 2> /dev/null && adb shell am force-stop "$package"
  uid="$(cat "$out/uid.txt")"
  : > "$out/network.txt"
  for table in iptables ip6tables; do
    packets="$(adb shell "$table -w -nvxL OUTPUT" | tr -d '\r' | awk -v uid="$uid" '$3 == "REJECT" && $0 ~ "owner UID match " uid "( |$)" { print $1; exit }')"
    echo "$table refused ${packets:-unknown}" >> "$out/network.txt"
  done
  adb shell cmd statusbar disable-for-setup false
  adb logcat -d -b crash -v threadtime > "$out/crash.txt"
}

case "${1:-}:$#" in
  start:4) start "$2" "$3" "$4" ;;
  stop:3) stop "$2" "$3" ;;
  hold:4) hold "$2" "$3" "$4" ;;
  *) echo "Usage: $0 start TEST_APK PACKAGE OUTPUT_FOLDER, or $0 stop PACKAGE OUTPUT_FOLDER" >&2; exit 2 ;;
esac
