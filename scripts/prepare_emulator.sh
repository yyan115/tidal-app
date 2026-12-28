#!/usr/bin/env bash
# Prepares the emulator of the CI for the device tests.
#
# The emulator of Android 10 sets the memory setting of its image after the system has started, and the system reads it only when it starts.
# An app then gets 16 MB, and the system process gets 16 MB too, where a phone gives 192 MB or more. The emulators of Android 13 and 16 set the
# limit for apps themselves. When the limit is missing, the system is stopped and started again, which makes it read the setting.
# MemoryLimitTest fails when an app still has less than 192 MB.
#
# The restart makes the emulator go offline for a moment, and on Android 10 it did not come back now and then. The wait for it had no limit, and a
# job of the checks waited for an hour. Each wait has a limit now, and the run fails with a message that names the step. The normal restart takes
# about ten seconds.
#
# Every emulator ends the preparation with scripts/settle_home_screen.sh, which gives the launcher a new start, so that it never comes over the app under test by itself.
# WAIT_FOR_DEVICE_SECONDS limits the wait for the emulator after the switch to root, 60 when it is not set.
#
# The log of the emulator gets room for everything since its start, because scripts/run_tests_with_adb.py reads there when Android has read its storage. A restart of the
# system reads the storage once more, so the lines of the first start are removed.
set -u

wait_seconds="${WAIT_SECONDS:-2}"
attempts="${WAIT_ATTEMPTS:-30}"
device_seconds="${WAIT_FOR_DEVICE_SECONDS:-60}"

timeout 30 adb logcat -G 16M || echo "The log of the emulator keeps its size."

limit="$(timeout 30 adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r')"
if [ -n "$limit" ]; then
  echo "Apps may use $limit on this emulator. The system is not restarted."
  exec "$(dirname "$0")/settle_home_screen.sh"
fi

echo "This emulator sets no memory limit for apps. Restarting the system so that it reads the memory setting of the emulator."
timeout 30 adb root
if ! timeout "$device_seconds" adb wait-for-device; then
  echo "The emulator did not come back within $device_seconds seconds after the switch to root."
  exit 1
fi
timeout 30 adb shell setprop sys.boot_completed 0
timeout 30 adb shell stop
timeout 30 adb logcat -b all -c || echo "The log of the first start stays."
timeout 30 adb shell start

started=false
for ((attempt = 1; attempt <= attempts; attempt++)); do
  if [ "$(timeout 20 adb shell getprop sys.boot_completed | tr -d '\r')" = "1" ] && timeout 20 adb shell pm path android > /dev/null 2>&1; then
    started=true
    break
  fi
  sleep "$wait_seconds"
done
if [ "$started" != true ]; then
  echo "The system did not start again after $attempts attempts of $wait_seconds seconds."
  exit 1
fi

# The settings are kept in the settings database, and are set again so that the tests never depend on that.
for setting in window_animation_scale transition_animation_scale animator_duration_scale; do
  timeout 30 adb shell settings put global "$setting" 0
done
echo "The system has started again."
exec "$(dirname "$0")/settle_home_screen.sh"
