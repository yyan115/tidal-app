#!/usr/bin/env bash
# Makes sure that the emulator still answers right before the device tests start.
#
# The job marks the emulator as ready when it has prepared it, and it starts the emulator again once when the marker is missing, because the tests
# have not started then and a test has not failed. The build can take a minute after the marker, and the emulator can go offline in that time. A
# test that fails because of that would be a fault of the machine, so the marker is taken back here, before the first test. An emulator that is lost
# while the tests run is found by scripts/run_tests_with_adb.py.
#
# Usage: scripts/emulator_alive.sh
# EMULATOR_READY_FILE is the marker, build-log/emulator-ready when it is not set. ALIVE_SECONDS limits the wait for the answer, 30 when it is not set.
set -u
marker="${EMULATOR_READY_FILE:-build-log/emulator-ready}"
answer="$(timeout "${ALIVE_SECONDS:-30}" adb shell echo alive 2>&1 | tr -d '\r')"
if [ "$answer" = "alive" ]; then
  echo "The emulator answers."
  exit 0
fi
rm -f "$marker"
echo "::error::The emulator does not answer, so no test starts on it. adb says: ${answer:-nothing within ${ALIVE_SECONDS:-30} seconds}"
exit 1
