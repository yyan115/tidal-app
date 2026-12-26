#!/usr/bin/env bash
# Runs the device tests of the app in several runs, and each run starts the app process again.
# The tests share one app process. On the small emulator of the CI the app has 16 MB of heap, and what the tests leave behind adds up until a
# test runs out of memory. A run for each shard of the tests starts with an empty process and without data, because scripts/run_tests_with_adb.py
# installs the app before each run and removes it after it. The app and the test app are built before, with
# ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest.
# Usage: scripts/run_device_tests.sh API [SHARDS [PART]], two shards when the number is left out
# With PART, a number from 1 to SHARDS, only that part runs. The checks of a pull request start a job for each part, so the parts of one Android
# version run at the same time, each on its own emulator. A part holds the tests that app/src/androidTest/assets/device-test-parts.json gives it,
# so that the parts take about the same time (see scripts/split_device_tests.py). Without PART, the shards of the test runner split the tests.
#
# The checks of a pull request give each Android version a third of the rows of the screen matrix, and the three versions together run all of them.
# A nightly run sets FULL_MATRIX=1, and then every Android version runs every row, the tour of the screens, the crawler and the longest lists.
# SCREEN, such as 1080x2400@420, sets the size and the density of the display before the tests start.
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

# Sets the screen of the run. Android limits a size to twice the screen of the emulator and says nothing, so the size is read back.
set_screen() {
  [ -n "${SCREEN:-}" ] || return 0
  adb shell wm size "${SCREEN%@*}"
  adb shell wm density "${SCREEN#*@}"
  if [ "$(screen_now)" != "$SCREEN" ]; then
    echo "The emulator did not take the screen $SCREEN. It has $(screen_now)."
    return 1
  fi
}

# The emulator can go offline after the check right before the tests (scripts/emulator_alive.sh), while the app is installed. The run then fails
# before the first test, which is a fault of the machine and not of a test. The marker of the ready emulator is taken back then, and the job starts
# the emulator again once. A failure with the result of any test, in this shard or in one before it, stays a failure of the tests, and so does a
# failure without a sign that the device was lost, such as an app that Android does not install.
marker="${EMULATOR_READY_FILE:-build-log/emulator-ready}"
device_lost() {
  grep -rqs "<testcase" app/build/outputs/androidTest-results shard-results && return 1
  grep -qE "device offline|device '[^']*' not found|no devices/emulators found" "$1" && return 0
  [ "$(timeout "${ALIVE_SECONDS:-30}" adb shell echo alive 2> /dev/null | tr -d '\r')" != "alive" ]
}

first=0; last=$((shards - 1))
if [ -n "$part" ]; then first=$((part - 1)); last=$first; fi
status=0
for ((shard = first; shard <= last; shard++)); do
  # The screen is set before each shard, so that a shard never starts with what the shard before it left behind.
  set_screen || exit 1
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
  log="build-log/device-tests-$shard.log"
  python3 "$(dirname "$0")/run_tests_with_adb.py" "${extra[@]}" matrixStride="$stride" matrixOffset="$offset" "${selection[@]}" 2>&1 | tee "$log"
  if [ "${PIPESTATUS[0]}" -ne 0 ]; then
    status=1
    if device_lost "$log"; then
      rm -f "$marker"
      echo "::error::The emulator went offline before the first device test, so no test has run. The marker of the ready emulator is taken back."
      exit 1
    fi
    [ -f scripts/failed_tests.py ] && python3 scripts/failed_tests.py app/build/outputs/androidTest-results
    [ -f scripts/device_crashes.py ] && timeout 30 adb logcat -b crash -d -v threadtime 2> /dev/null | python3 scripts/device_crashes.py
  fi
  # The next run replaces the reports, so each run keeps its own.
  mkdir -p "shard-results/$shard"
  cp -r app/build/outputs/androidTest-results "shard-results/$shard/" 2>/dev/null || true
  # The pictures of a single part stay where they are.
  [ "$first" = "$last" ] || cp -r app/build/outputs/connected_android_test_additional_output "shard-results/$shard/" 2>/dev/null || true
  # A test that changes the screen puts back the screen of the run. One that does not would let the tests after it run on another screen.
  if [ -n "${SCREEN:-}" ] && [ "$(screen_now)" != "$SCREEN" ]; then
    echo "A test of shard $shard left the screen at $(screen_now). The run asked for $SCREEN."
    status=1
  fi
done
exit "$status"
