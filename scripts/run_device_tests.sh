#!/usr/bin/env bash
# Runs the device tests of the app in several runs, and each run starts the app process again.
# The tests share one app process. On the small emulator of the CI the app has 16 MB of heap, and what the tests leave behind adds up until a
# test runs out of memory. A run for each shard of the tests starts with an empty process.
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
# in the one run of the one shard. They are written as package.Class#method with a space between them. The first run that has a failure ends the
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
  36) extra+=(-Pandroid.testInstrumentationRunnerArguments.screenTour=true); offset=2 ;;
  33) extra+=(-Pandroid.testInstrumentationRunnerArguments.crawl=true); offset=1 ;;
  *) offset=0 ;;
esac
if [ "${FULL_MATRIX:-}" = "1" ]; then
  seed="${SEED:-${GITHUB_RUN_ID:-1}}"
  # Every size of the long lists runs, and the tests with generated cases make five times as many, other ones each night. The seed names them.
  extra=(-Pandroid.testInstrumentationRunnerArguments.screenTour=true -Pandroid.testInstrumentationRunnerArguments.crawl=true
    -Pandroid.testInstrumentationRunnerArguments.GENERATED_SEED="$seed" -Pandroid.testInstrumentationRunnerArguments.GENERATED_FACTOR=5)
  stride=1; offset=0
  # The tests that run many times are in one class, and the order of the classes has nothing to change there.
  if [ -z "${REPEAT_TESTS:-}" ]; then
    classes="$(python3 "$(dirname "$0")/shuffled_classes.py" "$seed")" || exit 1
    extra+=(-Pandroid.testInstrumentationRunnerArguments.class="$classes")
    echo "Seed of this run: $seed. It sets the order of the classes and the generated cases, and a run by hand with this seed repeats them."
    echo "The first classes: $(cut -d, -f1-5 <<< "$classes")"
  fi
else
  extra+=(-Pandroid.testInstrumentationRunnerArguments.listSizes=8,500,1000)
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

# Gradle is started through the script that tries again when Maven Central refuses a download. The tests have not started when that happens. A
# failed test is never tried again.
gradle="$(dirname "$0")/gradle_with_retry.sh"

# The emulator can go offline after the check right before the tests (scripts/emulator_alive.sh), while Gradle prepares the device and installs
# the app. Gradle then fails before the first test, which is a fault of the machine and not of a test. The marker of the ready emulator is taken
# back then, and the job starts the emulator again once. A failure with the result of any test, in this shard or in one before it, stays a
# failure of the tests, and so does a failure without a sign that the device was lost, such as a build that does not compile.
marker="${EMULATOR_READY_FILE:-build-log/emulator-ready}"
device_lost() {
  grep -rqs "<testcase" app/build/outputs/androidTest-results shard-results && return 1
  grep -qE "device offline|No connected devices|device '[^']*' not found|InstallException" "$1" && return 0
  [ "$(timeout "${ALIVE_SECONDS:-30}" adb shell echo alive 2> /dev/null | tr -d '\r')" != "alive" ]
}

first=0; last=$((shards - 1))
if [ -n "$part" ]; then first=$((part - 1)); last=$first; fi
status=0
for ((shard = first; shard <= last; shard++)); do
  # The screen is set before each shard, so that a shard never starts with what the shard before it left behind.
  set_screen || exit 1
  if [ -n "${REPEAT_TESTS:-}" ]; then
    selection=(-Pandroid.testInstrumentationRunnerArguments.class=io.github.yyan115.opentune.RepeatedDeviceTests
      -Pandroid.testInstrumentationRunnerArguments.repeatTests="${REPEAT_TESTS// /,}"
      -Pandroid.testInstrumentationRunnerArguments.repeatRuns="${REPEAT_RUNS:-10}")
  elif [ -n "$part" ]; then
    selection=(-Pandroid.testInstrumentationRunnerArguments.filter=io.github.yyan115.opentune.DeviceTestParts
      -Pandroid.testInstrumentationRunnerArguments.testPart="$part"
      -Pandroid.testInstrumentationRunnerArguments.testParts="$shards"
      -Pandroid.testInstrumentationRunnerArguments.testVersion="$api")
  else
    selection=(-Pandroid.testInstrumentationRunnerArguments.numShards="$shards"
      -Pandroid.testInstrumentationRunnerArguments.shardIndex="$shard")
  fi
  # GRADLE_DAEMON=1 uses the Gradle daemon that an earlier build of the same job left running, such as the build that
  # scripts/build_in_background.sh started while the emulator started.
  daemon=(--no-daemon)
  [ "${GRADLE_DAEMON:-}" = "1" ] && daemon=(--daemon)
  mkdir -p build-log
  log="build-log/device-tests-$shard.log"
  "$gradle" "${daemon[@]}" :app:connectedDebugAndroidTest "${extra[@]}" \
    -Pandroid.testInstrumentationRunnerArguments.matrixStride="$stride" \
    -Pandroid.testInstrumentationRunnerArguments.matrixOffset="$offset" \
    "${selection[@]}" 2>&1 | tee "$log"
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
  cp -r app/build/reports/androidTests app/build/outputs/androidTest-results "shard-results/$shard/" 2>/dev/null || true
  # The pictures of a single part stay where they are.
  [ "$first" = "$last" ] || cp -r app/build/outputs/connected_android_test_additional_output "shard-results/$shard/" 2>/dev/null || true
  # A test that changes the screen puts back the screen of the run. One that does not would let the tests after it run on another screen.
  if [ -n "${SCREEN:-}" ] && [ "$(screen_now)" != "$SCREEN" ]; then
    echo "A test of shard $shard left the screen at $(screen_now). The run asked for $SCREEN."
    status=1
  fi
done
exit "$status"
