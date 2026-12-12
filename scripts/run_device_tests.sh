#!/usr/bin/env bash
# Runs the device tests of the app in several runs, and each run starts the app process again.
# The tests share one app process. On the small emulator of the CI the app has 16 MB of heap, and what the tests leave behind adds up until a
# test runs out of memory. A run for each shard of the tests starts with an empty process.
# Usage: scripts/run_device_tests.sh API [SHARDS [PART]], two shards when the number is left out
# With PART, a number from 1 to SHARDS, only that shard runs. The checks of a pull request start a job for each part, so the parts of one Android
# version run at the same time, each on its own emulator.
#
# The checks of a pull request give each Android version a third of the rows of the screen matrix, and the three versions together run all of them.
# A nightly run sets FULL_MATRIX=1, and then every Android version runs every row, the tour of the screens and the crawler.
# SCREEN, such as 1080x2400@420, sets the size and the density of the display before the tests start.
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
  extra=(-Pandroid.testInstrumentationRunnerArguments.screenTour=true -Pandroid.testInstrumentationRunnerArguments.crawl=true)
  stride=1; offset=0
fi
if [ -n "${SCREEN:-}" ]; then
  adb shell wm size "${SCREEN%@*}"
  adb shell wm density "${SCREEN#*@}"
  # Android limits a size to twice the screen of the emulator and says nothing, so another screen than the named one would be tested.
  applied="$(adb shell wm size | tail -n 1 | tr -d '\r')"
  if [ "${applied##* }" != "${SCREEN%@*}" ]; then
    echo "The emulator did not take the screen size ${SCREEN%@*}. $applied"
    exit 1
  fi
fi

# Gradle is started through the script that tries again when Maven Central refuses a download. The tests have not started when that happens. A
# failed test is never tried again.
gradle="$(dirname "$0")/gradle_with_retry.sh"

first=0; last=$((shards - 1))
if [ -n "$part" ]; then first=$((part - 1)); last=$first; fi
status=0
for ((shard = first; shard <= last; shard++)); do
  "$gradle" --no-daemon :app:connectedDebugAndroidTest "${extra[@]}" \
    -Pandroid.testInstrumentationRunnerArguments.matrixStride="$stride" \
    -Pandroid.testInstrumentationRunnerArguments.matrixOffset="$offset" \
    -Pandroid.testInstrumentationRunnerArguments.numShards="$shards" \
    -Pandroid.testInstrumentationRunnerArguments.shardIndex="$shard" || status=1
  # The next run replaces the reports, so each run keeps its own.
  mkdir -p "shard-results/$shard"
  cp -r app/build/reports/androidTests app/build/outputs/androidTest-results "shard-results/$shard/" 2>/dev/null || true
done
exit "$status"
