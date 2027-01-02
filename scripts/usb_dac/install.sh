#!/usr/bin/env bash
# Connects the USB DAC in software to an emulator of Android 14 or later, whose kernel has the USB controller for it.
#
# The image of the emulator stays as it is: the files of Android that the DAC needs lie over it in the memory, and a restart of the emulator takes them away. The first call
# lays them over and starts Android again, so that it finds them.
#
# Usage: scripts/usb_dac/install.sh FOLDER ANSWER [RATES BITS]
# FOLDER is the one of build.sh. With the ANSWER "plays" Android opens the bit-perfect output of the DAC, and with "refuses" it offers the output and then refuses it, as a phone
# without full support for it does. The DAC takes 16 bits and 48,000 Hz when RATES and BITS are left out. What it plays lies in /data/local/tmp/usb-dac/played (see software_dac.c).
# The emulator needs an image with root, such as google_apis. To take the DAC away: adb shell pkill software_dac
set -euo pipefail
folder="${1:?usage: install.sh FOLDER ANSWER}"
answer="${2:?usage: install.sh FOLDER ANSWER}"
rates="${3:-48000}"; bits="${4:-16}"
here="$(cd "$(dirname "$0")" && pwd)"
there=/data/local/tmp/usb-dac
case "$answer" in plays | refuses) ;; *) echo "The answer of the DAC is plays or refuses, and not $answer."; exit 2 ;; esac

wait_for() { # WHAT SECONDS COMMAND
  for _ in $(seq 1 "$2"); do [ -z "$(adb shell "$3" 2> /dev/null)" ] || return 0; sleep 1; done
  echo "::error::$1 did not come within $2 seconds."
  return 1
}

[ "$(adb shell getprop ro.boot.qemu | tr -d '\r')$(adb shell getprop ro.kernel.qemu | tr -d '\r')" != "" ] || { echo "::error::This is not an emulator."; exit 1; }
if [ "$(adb shell id -u | tr -d '\r')" != 0 ]; then adb root > /dev/null; adb wait-for-device; fi
if [ -z "$(adb shell 'grep usb-dac /proc/mounts')" ]; then
  work="$(mktemp -d)"
  trap 'rm -rf "$work"' EXIT
  mkdir -p "$work/vendor/etc/permissions" "$work/vendor/lib64/hw"
  cp "$here/android.hardware.usb.host.xml" "$work/vendor/etc/permissions/"
  cp "$here/usb_audio_policy_configuration.xml" "$work/vendor/etc/"
  cp "$folder/audio.usb.default.so" "$work/vendor/lib64/hw/"
  # Android loads the sound modules that its policy names. The policy of the image is kept, and the USB module is added to it.
  adb shell cat /vendor/etc/audio_policy_configuration.xml |
    sed 's#^ *<xi:include href="r_submix_audio_policy_configuration.xml"/>#&\n        <xi:include href="usb_audio_policy_configuration.xml"/>#' > "$work/vendor/etc/audio_policy_configuration.xml"
  grep -q usb_audio "$work/vendor/etc/audio_policy_configuration.xml"
  adb shell "rm -rf $there; mkdir -p $there"
  adb push "$work/vendor" "$folder/names" "$folder/software_dac" "$there/" > /dev/null
  adb shell sh -e << END
# A folder can lie over another one only when its file system tells upper and lower case apart, which the one of $there does not.
mkdir -p /mnt/usb-dac
mount -t tmpfs usb-dac /mnt/usb-dac
cp -r $there/vendor $there/names /mnt/usb-dac/
cd /mnt/usb-dac
chmod -R u=rwX,go=rX .
chcon -R u:object_r:vendor_configs_file:s0 vendor/etc
chcon u:object_r:vendor_file:s0 vendor/lib64/hw/* names/android.hardware.audio.common@7.1-enums.so
chcon u:object_r:system_lib_file:s0 names/libaudiohal@7.1.so
for folder in vendor/etc vendor/etc/permissions vendor/lib64/hw; do chcon \$(ls -Zd /\$folder | cut -d' ' -f1) \$folder; done
for folder in vendor/etc vendor/lib64/hw; do mount -t overlay usb-dac -o lowerdir=/mnt/usb-dac/\$folder:/\$folder /\$folder; done
chmod 755 $there/software_dac
# An output holds the DAC until it has been silent for this time, which is three seconds by itself, and the other output does not open before.
setprop ro.audio.flinger_standbytime_ms 100
stop
setprop sys.boot_completed 0
setprop ctl.restart vendor.audio-hal
start
END
  wait_for "Android with the USB sound module" 120 "getprop sys.boot_completed | grep 1"
fi

# The DAC is unplugged while the sound service starts again with the names that it knows now.
restart="$(adb shell date +%s.%N | tr -d '\r')"
adb shell sh -e << END
pkill software_dac || true
for list in /vendor/lib64/android.hardware.audio.common@7.1-enums.so /system/lib64/libaudiohal@7.1.so; do
  laid=\$(grep -c " \$list " /proc/mounts || true)
  # The sound service still holds the list, so the list goes away for good only with the restart below.
  if [ $answer = refuses ] && [ \$laid != 0 ]; then umount -l \$list; fi
  if [ $answer = plays ] && [ \$laid = 0 ]; then mount --bind /mnt/usb-dac/names/\${list##*/} \$list; fi
done
setprop ctl.restart vendor.audio-hal
setprop ctl.restart audioserver
rm -rf $there/played
mkdir -p $there/played
END
wait_for "The sound service" 30 "dumpsys media.audio_policy | grep -F AUDIO_DEVICE_OUT_SPEAKER"
# Android notices the restart some seconds later and connects its devices again. A DAC that is plugged in before that gets connected twice, and its output then keeps the number
# of the first connection, so that no app can learn which device the sound goes to.
wait_for "The notice of Android that the sound service started again" 60 "logcat -d -T $restart -s AS.AudioService:I | grep -F 'Audioserver started'"
adb shell "setsid $there/software_dac $there/played $rates $bits > $there/played/messages.txt 2>&1 < /dev/null &"
wait_for "The USB DAC as an output of Android" 30 "dumpsys media.audio_policy | grep -F 'Software DAC'" ||
  { adb shell "cat $there/played/*.txt /proc/asound/cards"; exit 1; }
echo "Android has a USB DAC that takes $bits bits at $rates Hz, and $answer bit-perfect output."
