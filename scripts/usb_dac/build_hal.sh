#!/usr/bin/env bash
# Builds the USB audio module of Android (audio.usb.default.so) for the x86_64 emulator of Android 16.
#
# The emulator images have no USB audio module, so Android does not offer an emulated USB DAC as an output. This module is the one of AOSP,
# built from its sources at a release tag with the NDK. It links against three libraries of the emulator image, which are copied from a running
# emulator, so that the module matches the libraries that load it.
#
# Usage: scripts/usb_dac/build_hal.sh OUT_FOLDER
# Needs: a running emulator of Android 16 (adb), the NDK (ANDROID_NDK_HOME, or the newest NDK of the SDK), curl and tar.
set -euo pipefail

out="${1:?The folder for the sources and the built module}"
tag="${AOSP_TAG:-android-16.0.0_r1}"
sdk="${ANDROID_HOME:-$HOME/Android/Sdk}"
ndk="${ANDROID_NDK_HOME:-$(ls -d "$sdk"/ndk/* 2>/dev/null | sort -V | tail -n 1)}"
clang="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/clang"
[ -x "$clang" ] || { echo "No NDK found. Set ANDROID_NDK_HOME." >&2; exit 2; }
adb="$sdk/platform-tools/adb"

mkdir -p "$out" && cd "$out"
# The parts of AOSP that the module needs: its own code, the ALSA helpers of the media sources and the headers of the libraries it calls.
fetch() {
  mkdir -p "$2"
  curl -sSfL "https://android.googlesource.com/platform/$1/+archive/refs/tags/$tag/$3.tar.gz" | tar -xz -C "$2"
}
fetch hardware/libhardware usbaudio modules/usbaudio
fetch hardware/libhardware libhardware_include include_all
fetch hardware/libhardware libhardware_vendor include_vendor
fetch system/media alsa_utils alsa_utils
fetch system/media system_media_audio_include audio/include
fetch system/media audio_utils_include audio_utils/include
fetch external/tinyalsa_new tinyalsa_include include
fetch system/core cutils_include libcutils/include
fetch system/core libsystem_include libsystem/include
fetch system/logging liblog_include liblog/include

mkdir -p devlibs
for library in libtinyalsav2.so libaudioutils.so libcutils.so; do "$adb" pull "/vendor/lib64/$library" devlibs/ > /dev/null; done

"$clang" --target=x86_64-linux-android34 -shared -fPIC -O2 -Wno-unused-parameter -Wno-unknown-pragmas \
  -I alsa_utils/include -I libhardware_vendor -I libhardware_include -I system_media_audio_include -I audio_utils_include -I tinyalsa_include \
  -I cutils_include -I libsystem_include -I liblog_include \
  usbaudio/audio_hal.c alsa_utils/alsa_device_profile.c alsa_utils/alsa_device_proxy.c alsa_utils/alsa_format.c alsa_utils/alsa_logging.c \
  -L devlibs -l:libtinyalsav2.so -l:libaudioutils.so -l:libcutils.so -llog -lm -Wl,-soname,audio.usb.default.so -o audio.usb.default.so
echo "Built $out/audio.usb.default.so from AOSP $tag"
