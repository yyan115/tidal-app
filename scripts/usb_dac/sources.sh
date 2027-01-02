#!/usr/bin/env bash
# Fetches the sources of the USB sound module of Android and of the headers that it needs, from AOSP at a release tag. The emulator images have no such module (see build.sh).
# The interface between Android and a sound module has been the same from Android 14 to 17, so one version of the sources serves all of them.
#
# Usage: scripts/usb_dac/sources.sh FOLDER
set -euo pipefail
folder="${1:?usage: sources.sh FOLDER}"
tag=android-16.0.0_r1
archive="$(mktemp)"
trap 'rm -f "$archive"' EXIT

fetch() {
  curl -sSfL --retry 6 --retry-delay 10 --retry-all-errors --max-time 120 -o "$archive" "https://android.googlesource.com/platform/$1/+archive/refs/tags/$tag/$3.tar.gz"
  mkdir -p "$folder/$2"
  tar -xzf "$archive" -C "$folder/$2"
}
fetch hardware/libhardware usbaudio modules/usbaudio
fetch system/media alsa_utils alsa_utils
fetch hardware/libhardware include/hardware include_all
fetch hardware/libhardware include/hardware_vendor include_vendor
fetch system/media include/audio audio/include
fetch system/media include/audio_utils audio_utils/include
fetch external/tinyalsa_new include/tinyalsa include
fetch system/core include/cutils libcutils/include
fetch system/core include/system libsystem/include
fetch system/logging include/log liblog/include
echo "The sources of AOSP $tag are in $folder."
