#!/usr/bin/env bash
# Corrects the Android version of a new emulator device.
#
# The command-line tools of the CI runners cannot read the version of the Android 17 system image and write target=android-0 for the new device. The
# emulator chooses its graphics features by that line, and with the wrong one the screen service of Android 17 aborts again and again, which
# restarts the whole system. A line with a real version is left as it is.
# Usage: scripts/fix_avd_target.sh API [DEVICE NAME], the device of the CI when the name is left out
set -eu
file="${ANDROID_AVD_HOME:-$HOME/.android/avd}/${2:-test}.ini"
sed -i "s/^target=android-0$/target=android-$1/" "$file"
grep "^target=" "$file"
