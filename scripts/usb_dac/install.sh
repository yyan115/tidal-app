#!/usr/bin/env bash
# Installs the USB audio module and its configuration into an emulator of Android 16, so that an emulated USB DAC becomes an output of Android
# with a bit-perfect port.
#
# The emulator must run with -writable-system (see start_emulator.sh). The first run turns off the verification of the system partitions and
# restarts the emulator, and then the files are copied into /vendor. The files stay in the system image of the device for later starts.
#
# Usage: scripts/usb_dac/install.sh MODULE
# MODULE is audio.usb.default.so from build_hal.sh.
set -euo pipefail

module="${1:?The audio.usb.default.so of build_hal.sh}"
here="$(cd "$(dirname "$0")" && pwd)"
adb="${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

booted() {
  "$adb" wait-for-device
  for _ in $(seq 1 100); do [ "$("$adb" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] && return 0; sleep 3; done
  echo "The emulator did not finish starting." >&2; exit 1
}

booted
"$adb" root > /dev/null; sleep 2; booted
# A system that is still verified cannot be written. Turning the verification off takes effect after a restart.
if ! "$adb" remount > /dev/null 2>&1; then
  "$adb" shell avbctl disable-verification > /dev/null 2>&1 || true
  "$adb" disable-verity > /dev/null 2>&1 || true
  "$adb" reboot; sleep 10; booted
  "$adb" root > /dev/null; sleep 2; booted
  "$adb" remount > /dev/null
fi

# Android loads the USB module that the policy names. The policy of the image is kept and the USB module is added to it.
"$adb" pull /vendor/etc/audio_policy_configuration.xml "$work/original.xml" > /dev/null
if grep -q usb_audio_policy_configuration.xml "$work/original.xml"; then
  cp "$work/original.xml" "$work/audio_policy_configuration.xml"
else
  sed 's#<xi:include href="r_submix_audio_policy_configuration.xml"/>#<xi:include href="r_submix_audio_policy_configuration.xml"/>\n        <xi:include href="usb_audio_policy_configuration.xml"/>#' \
    "$work/original.xml" > "$work/audio_policy_configuration.xml"
fi
"$adb" push "$here/usb_audio_policy_configuration.xml" "$work/audio_policy_configuration.xml" /vendor/etc/ > /dev/null
"$adb" push "$here/android.hardware.usb.host.xml" /vendor/etc/permissions/ > /dev/null
"$adb" push "$module" /vendor/lib64/hw/audio.usb.default.so > /dev/null
"$adb" shell 'chmod 644 /vendor/lib64/hw/audio.usb.default.so /vendor/etc/usb_audio_policy_configuration.xml /vendor/etc/audio_policy_configuration.xml /vendor/etc/permissions/android.hardware.usb.host.xml
  restorecon /vendor/lib64/hw/audio.usb.default.so /vendor/etc/usb_audio_policy_configuration.xml /vendor/etc/audio_policy_configuration.xml /vendor/etc/permissions/android.hardware.usb.host.xml'
"$adb" reboot; sleep 10; booted
echo "Installed. Start the emulator with start_emulator.sh to connect the USB DAC."
