#!/usr/bin/env bash
# Builds what an emulator needs for the USB DAC in software (software_dac.c): the DAC, and the parts of Android that the emulator images leave out.
#
# - audio.usb.default.so is the USB sound module of Android, from the sources of AOSP. It is linked with the libraries of the running emulator, so a function that the
#   emulator does not have fails the build.
# - The framework and the sound service tell each other about an output by the names of its properties. The interface between them on the emulators is older than
#   bit-perfect output, and a name that it does not know refuses the output. The two lists of these names get AUDIO_OUTPUT_FLAG_BIT_PERFECT in the place of a name that no
#   output of an emulator uses. Current phones have a newer interface with this name.
#
# Usage: scripts/usb_dac/build.sh FOLDER SOURCES
# SOURCES is the folder of sources.sh. It needs a running emulator of Android 14 or later, and the NDK (ANDROID_NDK_HOME, or the newest one of the SDK).
set -euo pipefail
folder="${1:?usage: build.sh FOLDER SOURCES}"
sources="${2:?usage: build.sh FOLDER SOURCES}"
here="$(cd "$(dirname "$0")" && pwd)"
ndk="${ANDROID_NDK_HOME:-$(find "${ANDROID_HOME:-$HOME/Android/Sdk}/ndk" -mindepth 1 -maxdepth 1 | sort -V | tail -n 1)}"
clang="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/clang"
[ -x "$clang" ] || { echo "::error::No NDK found. Set ANDROID_NDK_HOME."; exit 2; }
compile=("$clang" --target=x86_64-linux-android34 -O2)
mkdir -p "$folder/libraries" "$folder/names"

"${compile[@]}" -static -Wall -Wextra -Werror -o "$folder/software_dac" "$here/software_dac.c"

# Android 14 keeps two of the libraries in the system partition.
for library in libtinyalsav2.so libaudioutils.so libcutils.so; do
  adb pull "/vendor/lib64/$library" "$folder/libraries/" > /dev/null 2>&1 || adb pull "/system/lib64/$library" "$folder/libraries/" > /dev/null
done
includes=(-I "$sources/alsa_utils/include")
for headers in "$sources"/include/*; do includes+=(-I "$headers"); done
"${compile[@]}" -shared -fPIC -w -Wl,--no-undefined -Wl,-soname,audio.usb.default.so "${includes[@]}" \
  "$sources/usbaudio/audio_hal.c" "$sources"/alsa_utils/alsa_{device_profile,device_proxy,format,logging}.c \
  "$folder"/libraries/lib{tinyalsav2,audioutils,cutils}.so -llog -lm -o "$folder/audio.usb.default.so"

for list in /vendor/lib64/android.hardware.audio.common@7.1-enums.so /system/lib64/libaudiohal@7.1.so; do
  name="${list##*/}"
  adb pull "$list" "$folder/libraries/" > /dev/null
  LC_ALL=C sed 's/AUDIO_OUTPUT_FLAG_SPATIALIZER/AUDIO_OUTPUT_FLAG_BIT_PERFECT/' "$folder/libraries/$name" > "$folder/names/$name"
  # The two names have the same length and differ in all of their last 11 letters.
  [ "$({ cmp -l "$folder/libraries/$name" "$folder/names/$name" || true; } | wc -l)" = 11 ] || { echo "::error::$list does not hold the name once."; exit 1; }
done
echo "Built the USB DAC in software and its sound module in $folder."
