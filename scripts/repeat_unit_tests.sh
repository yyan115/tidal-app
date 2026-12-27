#!/usr/bin/env bash
# Runs the unit tests that a pull request adds or changes many times (see scripts/changed_tests.py).
#
# Usage: TESTS="core:package.Class#method app:package.Class#method" REPEAT_RUNS=50 scripts/repeat_unit_tests.sh
# TESTS names each test with the module that it is in (core, app or lint-rules), with a space between the tests. Each module runs in one run of
# Gradle, and the runner in core/src/repeat runs each test REPEAT_RUNS times, 50 when the number is left out. The first run that has a failure ends
# the runs of its module, and the message of the failure names the number of the run. A module that failed does not keep the next one from running.
#
# The parts are planned by the time that each test takes (scripts/changed_tests.py). After the runs, scripts/check_repeat_times.py compares the
# times of the reports with what the plan counts, and names each test that takes much longer. No run begins after REPEAT_UNTIL, a time in seconds since
# 1970, 14 minutes after the start of the script when the environment gives none. The job may take 20 minutes, and one that reaches that limit is
# cancelled without a report, while runs that stop by themselves leave the times that they took.
#
# A walk or a random run tries thousands of cases by itself, and the job Unit tests runs all of them. Fifty times all of them takes longer than the
# job may, so each run here takes a short walk and a few seeds, one for each class that shares them, unless the environment gives other numbers.
set -u
export PLAYER_SEEDS="${PLAYER_SEEDS:-2}" PLAYER_WALK_LENGTH="${PLAYER_WALK_LENGTH:-1}"
export OUTPUT_WALK_LENGTH="${OUTPUT_WALK_LENGTH:-3}" OUTPUT_WALK_RUNS="${OUTPUT_WALK_RUNS:-50}"
export CONNECTION_WALK_LENGTH="${CONNECTION_WALK_LENGTH:-3}" CONNECTION_WALK_RUNS="${CONNECTION_WALK_RUNS:-50}"
: "${TESTS:?Name the tests, such as core:package.Class#method}"
runs="${REPEAT_RUNS:-50}"
[[ "$runs" =~ ^[1-9][0-9]*$ ]] || { echo "::error::$runs is not a number of runs."; exit 2; }
for entry in $TESTS; do
  [[ "$entry" =~ ^(core|app|lint-rules):[A-Za-z_][A-Za-z0-9_.]*#[A-Za-z0-9_]+(@[0-9]+of[0-9]+)?$ ]] || { echo "::error::$entry is not a test of the form module:package.Class#method, with @SHAREofSHARES when it is shared."; exit 2; }
done
gradle="$(dirname "$0")/gradle_with_retry.sh"
export REPEAT_UNTIL="${REPEAT_UNTIL:-$(($(date +%s) + 14 * 60))}"
status=0
# The tests whose reports the check of the times reads.
timed=()
for module in core app lint-rules; do
  selected=()
  for entry in $TESTS; do
    if [ "${entry%%:*}" = "$module" ]; then selected+=("${entry#*:}"); fi
  done
  [ "${#selected[@]}" -gt 0 ] || continue
  case "$module" in
    core) task=":core:test"; results="core/build/test-results/test" ;;
    app) task=":app:testDebugUnitTest"; results="app/build/test-results/testDebugUnitTest" ;;
    lint-rules) task=":lint-rules:test"; results="lint-rules/build/test-results/test" ;;
  esac
  echo "$module: ${#selected[@]} tests, $runs runs of each"
  # The task runs again also when the same tests ran before, and only the class of the many runs is selected.
  failed=0
  if ! REPEAT_TESTS="${selected[*]}" REPEAT_RUNS="$runs" "$gradle" --no-daemon "$task" --rerun --tests "io.github.yyan115.opentune.core.RepeatedUnitTests"; then
    failed=1
    status=1
    python3 "$(dirname "$0")/failed_tests.py" "$results" "Failed unit test"
  fi
  # A build that failed before its first test has no report to read.
  if [ "$failed" = 0 ] || compgen -G "$results/TEST-*.xml" > /dev/null; then
    timed+=("${selected[@]/#/$module:}")
  fi
done
if [ "${#timed[@]}" -gt 0 ]; then
  python3 "$(dirname "$0")/check_repeat_times.py" unit "$runs" "${timed[@]}" || status=1
fi
exit "$status"
