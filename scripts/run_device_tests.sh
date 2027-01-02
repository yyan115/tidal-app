#!/usr/bin/env bash
# Runs the device tests of the app in several runs, and each run starts the app process again.
# The tests share one app process. On the small emulator of the CI the app has 16 MB of heap, and what the tests leave behind adds up until a
# test runs out of memory. A run for each shard of the tests starts with an empty process and without data, because scripts/run_tests_with_adb.py
# installs the app before each run and removes it after it. The app and the test app are built before, with
# ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest.
# Usage: scripts/run_device_tests.sh API [SHARDS [PART]], two shards when the number is left out
# With PART, a number from 1 to SHARDS, only that part runs. The checks of a pull request start a job for each part, so the parts of one Android
# version run at the same time, each on its own emulator. A part holds the tests that app/src/androidTest/assets/device-test-parts.json gives it,
# so that the parts take about the same time (see scripts/split_device_tests.py). That file is made for the number of parts of the checks. A run with
# another number of parts, such as a night with two, places each test by a checksum of its name (DeviceTestParts). Without PART, the shards of the
# test runner split the tests.
#
# The checks of a pull request give each Android version a third of the rows of the screen matrix, and the three versions together run all of them.
# A nightly run sets FULL_MATRIX=1, and then every Android version runs every row, the tour of the screens, the crawler and the longest lists.
# SCREEN, such as 1080x2400@420, sets the size and the density of the display before the tests start. One that is wider than high, such as 2400x1080@420, is the same device on
# its side. It stays there for all tests, and the tests of scripts/upright_tests.tsv are left out, each for the reason that stands there.
# A nightly run sets FULL_MATRIX=1, and then it gives the runner every class of the tests in an order that SEED gives, the number of the run when it is not set
# (see scripts/shuffled_classes.py). The same seed gives the same order and the same generated cases, so a run by hand repeats a night with the seed of that night.
# The order inside a class stays.
# With REPEAT_TESTS, tests that a pull request adds or changes (see scripts/changed_tests.py) run REPEAT_RUNS times, 10 when the number is left out,
# in the one run of the one shard. They are written as package.Class#method with a space between them, and a share of a parameterized test as
# package.Class#method@2of60 (see RepeatRunner.kt). The first run that has a failure ends the
# runs, and the message of the failure names the number of the run.
set -u
api="$1"; shards="${2:-2}"; part="${3:-}"
if [ -n "$part" ] && { ! [[ "$part" =~ ^[0-9]+$ ]] || [ "$part" -lt 1 ] || [ "$part" -gt "$shards" ]; }; then
  echo "Part $part is not one of the $shards parts of the device tests."
  exit 2
fi
extra=()
stride=3
case "$api" in
  36) extra+=(screenTour=true); offset=2 ;;
  33) extra+=(crawl=true); offset=1 ;;
  *) offset=0 ;;
esac
if [ "${FULL_MATRIX:-}" = "1" ]; then
  seed="${SEED:-${GITHUB_RUN_ID:-1}}"
  # Every size of the long lists runs, and the tests with generated cases make five times as many, other ones each night. The seed names them.
  extra=(screenTour=true crawl=true GENERATED_SEED="$seed" GENERATED_FACTOR=5)
  stride=1; offset=0
  # The tests that run many times are in one class, and the order of the classes has nothing to change there.
  if [ -z "${REPEAT_TESTS:-}" ]; then
    classes="$(python3 "$(dirname "$0")/shuffled_classes.py" "$seed")" || exit 1
    extra+=(class="$classes")
    echo "Seed of this run: $seed. It sets the order of the classes and the generated cases, and a run by hand with this seed repeats them."
    echo "The first classes: $(cut -d, -f1-5 <<< "$classes")"
  fi
else
  extra+=(listSizes=8,500,1000)
fi
# The size and the density that the display has now, as "1080x2400@420". The last line that Android prints is the value in force.
screen_now() {
  local size density
  size="$(adb shell wm size | tail -n 1 | tr -d '\r')"
  density="$(adb shell wm density | tail -n 1 | tr -d '\r')"
  echo "${size##* }@${density##* }"
}

# The screen as Android knows it, which gives the size of a device that stands upright, and whether the device lies on its side.
upright="${SCREEN:-}"
if [[ "$upright" =~ ^([0-9]+)x([0-9]+)(@.*)$ ]] && [ "${BASH_REMATCH[1]}" -gt "${BASH_REMATCH[2]}" ]; then
  upright="${BASH_REMATCH[2]}x${BASH_REMATCH[1]}${BASH_REMATCH[3]}"
  left_out="$(python3 "$(dirname "$0")/upright_tests.py" "$upright")" || exit 1
  # The launcher stays upright, so Android turns the screen with the first screen of the tests, and their runner waits for it (see DeviceTestRunner).
  extra+=(turned=1 notClass="$left_out")
  echo "The device lies on its side. These tests need one that stands upright: $left_out"
fi

# Sets the screen of the run. Android limits a size to twice the screen of the emulator and says nothing, so the size is read back.
set_screen() {
  [ -n "$upright" ] || return 0
  adb shell wm size "${upright%@*}"
  adb shell wm density "${upright#*@}"
  if [ "$upright" != "$SCREEN" ]; then
    adb shell settings put system accelerometer_rotation 0
    adb shell settings put system user_rotation 1
  fi
  if [ "$(screen_now)" != "$upright" ]; then
    echo "The emulator did not take the screen $SCREEN. It has $(screen_now)."
    return 1
  fi
}

# The emulator can be lost while the tests run or while the app is installed, which is a fault of the machine and not of a test. scripts/run_tests_with_adb.py tells
# it from a failure of the tests, takes the marker of the ready emulator back and ends with this code. The job then starts the emulator again once and calls this
# script again, which runs what is left: no shard that has passed, and in the shard of the loss only the tests without a result. When a test failed in an earlier
# shard, the job fails and the emulator is not started again.
lost=3
[ "${EMULATOR_ATTEMPT:-1}" = 2 ] || rm -f shard-results/*/passed

# An emulator that is lost between two shards has no screen. The check takes the marker back when it does not answer, unless a test has failed.
stop_when_lost() { [ "$status" -ne 0 ] || [ "$code" -ne 0 ] || "$(dirname "$0")/emulator_alive.sh" || exit 1; }

# The runner notes here which screen the tests left behind, before it copies their files.
export SCREEN_AFTER=build-log/screen-after-tests

first=0; last=$((shards - 1))
if [ -n "$part" ]; then first=$((part - 1)); last=$first; fi
status=0; code=0
for ((shard = first; shard <= last; shard++)); do
  # The screen is set before each shard, so that a shard never starts with what the shard before it left behind. It is set for a shard that has passed as well,
  # because the checks that follow the tests run on the screen of the run, also on an emulator that was started again.
  set_screen || { stop_when_lost; exit 1; }
  if [ -f "shard-results/$shard/passed" ]; then
    echo "Shard $shard passed before the emulator was lost, so it does not run again."
    continue
  fi
  # To find the tests, the runner loads every class of the test app with those of its libraries, which takes seven seconds on a slow runner. All tests are in the
  # package of the app (see scripts/test_run_device_tests.py), so it looks only there.
  selection=(package=io.github.yyan115.opentune)
  # The runner takes a package or a list of classes and not both.
  [ -z "${classes:-}" ] || selection=()
  if [ -n "${REPEAT_TESTS:-}" ]; then
    selection=(class=io.github.yyan115.opentune.RepeatedDeviceTests repeatTests="${REPEAT_TESTS// /,}" repeatRuns="${REPEAT_RUNS:-10}")
  elif [ -n "$part" ]; then
    selection+=(filter=io.github.yyan115.opentune.DeviceTestParts testPart="$part" testParts="$shards" testVersion="$api")
  else
    selection+=(numShards="$shards" shardIndex="$shard")
  fi
  mkdir -p build-log
  rm -f "$SCREEN_AFTER"
  log="build-log/device-tests-$shard.log"
  EARLIER_FAILURE="$status" python3 "$(dirname "$0")/run_tests_with_adb.py" "${extra[@]}" matrixStride="$stride" matrixOffset="$offset" "${selection[@]}" 2>&1 | tee "$log"
  code="${PIPESTATUS[0]}"
  if [ "$code" -ne 0 ] && [ "$code" -ne "$lost" ]; then
    [ -f scripts/device_crashes.py ] && timeout 30 adb logcat -b crash -d -v threadtime 2> /dev/null | python3 scripts/device_crashes.py
  fi
  # The next run replaces the reports, so each run keeps its own.
  mkdir -p "shard-results/$shard"
  rm -rf "shard-results/$shard/androidTest-results"
  cp -r app/build/outputs/androidTest-results "shard-results/$shard/" 2>/dev/null || true
  # The pictures of a single part stay where they are.
  [ "$first" = "$last" ] || cp -r app/build/outputs/connected_android_test_additional_output "shard-results/$shard/" 2>/dev/null || true
  [ "$code" -ne "$lost" ] || exit "$lost"
  # A test that changes the screen puts back the screen of the run. One that does not would let the tests after it run on another screen.
  if [ -n "${SCREEN:-}" ]; then
    left="$(cat "$SCREEN_AFTER" 2>/dev/null)"
    [ -n "$left" ] || left="$(screen_now)"
    # An emulator that is lost gives "@" and no screen. A shard that has passed stays passed then, and does not run again on a new emulator.
    if [ "$left" != "@" ] && [ "$left" != "$upright" ]; then
      stop_when_lost
      echo "A test of shard $shard left the screen at $left. The run asked for $SCREEN."
      code=1
    fi
  fi
  if [ "$code" -eq 0 ]; then touch "shard-results/$shard/passed"; else status=1; fi
done
exit "$status"
