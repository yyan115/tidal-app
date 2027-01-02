#!/usr/bin/env bash
# Starts a new emulator for a device job and waits until Android has started on it. The emulator has no window, no sound and no data of an earlier run.
#
# Usage: scripts/boot_emulator.sh API [PROFILE]
# API is the version in the name of the system image, such as 29 or 37.0, which scripts/install_emulator.py has installed. PROFILE is the hardware profile of the
# device, such as pixel_6, and the default of the emulator when it is left out.
# EMULATOR_CORES is the number of cores of the emulator, 2 when it is not set. EMULATOR_BOOT_SECONDS limits the start, 240 when it is not set: the emulators of
# the checks start in 20 to 60 seconds, and in two minutes on a slow day. EMULATOR_LOG is the file with the words of the emulator.
set -eu
api="$1"; profile="${2:-}"
log="${EMULATOR_LOG:-build-log/emulator-start-${EMULATOR_ATTEMPT:-1}.txt}"
limit="${EMULATOR_BOOT_SECONDS:-240}"
sdk="$ANDROID_HOME"
# avdmanager and the emulator look for the device in the same folder, whatever other settings of the runner say.
export ANDROID_AVD_HOME="${ANDROID_AVD_HOME:-$HOME/.android/avd}"
mkdir -p "$ANDROID_AVD_HOME" "$(dirname "$log")"

device=()
[ -z "$profile" ] || device=(--device "$profile")
echo no | "$sdk/cmdline-tools/latest/bin/avdmanager" create avd --force --name test --package "system-images;android-$api;google_apis;x86_64" "${device[@]}" > "$log" 2>&1 ||
  { cat "$log"; exit 1; }
# The kernel of the Android 10 image uses the counter of the processor as its clock when it trusts the counter and can measure its speed. It trusts no AMD processor,
# which tsc=reliable changes. It measures the speed against the clock of the emulator, and gives up when a read of that clock takes 50,000 steps of the counter or
# more, as on the slowest Intel machines. A counter of 1 GHz takes fewer steps. Without the two options, the kernel asks the emulator for the time on these machines,
# which takes 10 to 20 microseconds and not 0.05. Android reads the clock for every text that an app hands to it, so a play queue of 10,000 songs took 0.6 seconds to
# hand over, and the test of the long lists failed now and then for a freeze that no phone has. Later images have a clock for virtual machines. EmulatorClockTest
# fails when the clock is slow, or when it differs between the processors. Everything after -qemu goes to the machine, so these options are the last ones.
clock=()
[ "$api" != 29 ] || clock=(-qemu -append tsc=reliable -global x86_64-cpu.tsc-frequency=1000000000)
# The Android 17 image leaves too little room for the app in the default data partition.
printf '%s\n' "hw.cpu.ncore=${EMULATOR_CORES:-2}" hw.ramSize=2048M disk.dataPartition.size=6G >> "$ANDROID_AVD_HOME/test.avd/config.ini"
"$(dirname "$0")/fix_avd_target.sh" "$api"

# A phone puts its windows together with a part of its display chip. The emulator does it on the host, for each frame and for the whole display, and without a graphics
# card that is work for the processor. Android waits for it by asking again and again, so up to half a processor of the device did nothing else, and the main thread
# of the app waited up to three times as long for a processor as it ran. Without that feature Android puts the windows together itself with OpenGL and waits without
# asking. The tests take a fifth less time, and their pictures do not change, because Android always draws a picture of the screen for a test itself.
adb start-server > /dev/null 2>&1
nohup "$sdk/emulator/emulator" -avd test -port 5554 -show-kernel -no-window -gpu swiftshader_indirect -feature -HostComposition -no-snapshot -noaudio -no-boot-anim -camera-back none -no-metrics "${clock[@]}" \
  >> "$log" 2>&1 < /dev/null &
emulator=$!
began=$SECONDS
until [ "$(timeout 10 adb -s emulator-5554 shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" = "1" ]; do
  reason=""
  kill -0 "$emulator" 2> /dev/null || reason="The emulator ended before Android had started."
  [ $((SECONDS - began)) -lt "$limit" ] || reason="Android did not start on the emulator within $limit seconds."
  if [ -n "$reason" ]; then
    echo "::warning::$reason"
    tail -n 40 "$log"
    exit 1
  fi
  sleep 1
done
echo "Android has started after $((SECONDS - began)) seconds."
# The key that opens the lock screen.
adb shell input keyevent 82
"$(dirname "$0")/set_animations.sh"
