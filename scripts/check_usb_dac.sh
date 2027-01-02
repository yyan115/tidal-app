#!/usr/bin/env bash
# Runs UsbDacPlaybackTest on a USB DAC in software, once while Android refuses the bit-perfect output of the DAC and once while it plays it.
#
# Usage: scripts/check_usb_dac.sh FOLDER
# FOLDER is the one of scripts/usb_dac/build.sh. The debug app and the test app are built before, with ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest.
# usb-dac-results holds the results of both runs, and for each what the DAC played. The emulator keeps the DAC until it is restarted.
set -euo pipefail
cd "$(dirname "$0")/.."
built="${1:?usage: check_usb_dac.sh FOLDER}"
results=usb-dac-results

# When the emulator is lost before the tests start, its marker goes, and the job starts it again once. scripts/run_tests_with_adb.py finds a loss during the tests, and
# a run that has passed by then does not run again.
running=""
trap '[ "$?" = 0 ] || [ -n "$running" ] || scripts/emulator_alive.sh' EXIT
[ "${EMULATOR_ATTEMPT:-1}" = 2 ] || rm -rf "$results"

# The sound of a notification, such as one of an app that Android updates, takes the DAC from the song.
adb shell cmd notification set_dnd priority

failed=0
for turn in $(for i in {1..25}; do echo refuses-$i plays-$i; done); do
  answer=${turn%-*}
  [ ! -f "$results/$turn/passed" ] || continue
  scripts/usb_dac/install.sh "$built" "$answer"
  running=1
  code=0
  EARLIER_FAILURE=$failed python3 scripts/run_tests_with_adb.py class=io.github.yyan115.opentune.UsbDacPlaybackTest usbDac=$answer || code=$?
  rm -rf "${results:?}/$turn"
  mkdir -p "$results/$turn"
  cp -r app/build/outputs/androidTest-results "$results/$turn/"
  adb pull /data/local/tmp/usb-dac/played "$results/$turn/" > /dev/null || true
  # The device was lost, and the job starts it again.
  [ "$code" -ne 3 ] || exit 3
  if [ "$code" -eq 0 ]; then touch "$results/$turn/passed"; else failed=1; fi
done
exit "$failed"
