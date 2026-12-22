#!/usr/bin/env bash
# Starts an emulator with an emulated USB DAC, for UsbDacPlaybackTest and for checks of bit-perfect output by hand.
#
# The emulator gets a USB controller and the USB audio device of QEMU, which takes 16-bit 48 kHz. The sound that reaches the DAC is written to a
# WAV file on the computer, so a check can compare it with the song. Android offers the DAC as an output only after install.sh.
#
# Usage: scripts/usb_dac/start_emulator.sh AVD [WAV_FILE]
# The emulator runs in the foreground. Then, in another terminal:
#   adb shell am instrument -w -e usbDac refuses -e class io.github.yyan115.opentune.UsbDacPlaybackTest \
#     io.github.yyan115.opentune.debug.test/io.github.yyan115.opentune.DeviceTestRunner
# The sound system of the emulator refuses the bit-perfect output, or opens it and then fails to take the audio. The second happens on the first
# bit-perfect output after the sound system starts, and `adb root; adb shell killall audioserver` starts it again.
set -euo pipefail

avd="${1:?The name of the emulator, such as dac_api36}"
wav="${2:-$PWD/usb-dac.wav}"
emulator="${ANDROID_HOME:-$HOME/Android/Sdk}/emulator/emulator"

export QEMU_AUDIO_DRV=wav QEMU_WAV_PATH="$wav" QEMU_AUDIO_DAC_FIXED_SETTINGS=0
exec "$emulator" -avd "$avd" -writable-system -no-snapshot -no-boot-anim -memory 3072 \
  -qemu -device qemu-xhci,id=xhci -device usb-audio,bus=xhci.0
