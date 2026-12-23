#!/usr/bin/env bash
# Makes sure that the emulator has a network that Android has validated, before the device tests start.
#
# Android asks a server of Google through each network and marks the network as validated when the answer comes. On a busy runner the answer is
# late or missing now and then. Android uses no network that is not validated for the work of the app, and it does not join a Wi-Fi network
# without internet again by itself after Wi-Fi was switched off. Tests that need a network then fail for a reason outside the app.
#
# The tests talk to a server on the emulator itself, so they need no answer from the internet. This script switches that check off, which makes
# Android mark a network as validated when it connects. A network keeps the mode that it connected with, so both networks are disconnected and
# connected again. The Wi-Fi of the emulator is joined by its name when Android does not join it by itself. The run stops when no network is
# validated.
#
# Wi-Fi connects before mobile data. In the other order Android used mobile data first, changed to Wi-Fi and gave mobile data up 30 seconds later,
# in the middle of the tests. On Android 10 WorkManager stops a job that runs when any network goes, also when the job has another one, and a
# download of a test was stopped that way. Mobile data that connects beside Wi-Fi is only held ready, so no app sees it come or go.
# Usage: scripts/ensure_network.sh, with one emulator running
set -u

wait_seconds="${WAIT_SECONDS:-2}"
attempts="${WAIT_ATTEMPTS:-30}"

# The networks of the emulator, one line for each, as Android lists them.
networks() { adb shell dumpsys connectivity | tr -d '\r' | grep "NetworkAgentInfo{"; }
# The networks that are validated now. The list of capabilities says so. Other parts of a line only say that a network was validated once.
validated() { networks | grep -E "Capabilities: [A-Z_&]*&VALIDATED([^A-Z_]|$)"; }
wifi_validated() { validated | grep -q "Transports: WIFI"; }
none_connected() { [ -z "$(networks)" ]; }

# Waits until [1] is true, and says whether it became true.
wait_for() {
  local attempt
  for ((attempt = 1; attempt <= attempts; attempt++)); do
    if "$1"; then return 0; fi
    sleep "$wait_seconds"
  done
  return 1
}

adb shell settings put global captive_portal_mode 0
adb shell svc data disable
adb shell svc wifi disable
# The networks from before are gone before the new ones are counted.
wait_for none_connected
adb shell svc wifi enable
wifi=yes
wait_for wifi_validated || wifi=no
adb shell svc data enable

if [ "$wifi" = no ]; then
  # The emulator names its Wi-Fi network AndroidWifi, and VirtWifi on some images. Android 10 has no command for this, and its Wi-Fi comes back
  # by itself.
  for name in AndroidWifi VirtWifi; do
    adb shell cmd wifi connect-network "$name" open > /dev/null 2>&1
  done
  wait_for wifi_validated
fi

if [ -n "$(validated)" ]; then
  echo "The emulator has a validated network:"
  validated | sed -E 's/.*(Transports: [A-Z|]+).*/  \1/' | sort -u
  exit 0
fi
echo "The emulator has no validated network. The device tests are not started."
networks | cut -c1-300
exit 1
