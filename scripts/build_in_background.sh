#!/usr/bin/env bash
# Builds the app and the test app while the emulator of a device job starts, and waits for that build before the tests.
# The build and the start of the emulator each take one to two minutes, and one does not need the other.
#
# Usage:
#   scripts/build_in_background.sh start TASK...   starts the Gradle build of the tasks and returns at once
#   scripts/build_in_background.sh wait            waits for the build, prints its output and exits with its result
#
# The build runs in the Gradle daemon, which stays for the tests of the same job, so their Gradle start finds the build done and ready.
# BUILD_LOG_FOLDER sets the folder of the output and the result, build-log when it is not set. BUILD_WAIT_SECONDS limits the wait, 1800 when it
# is not set. BUILD_FIRST is a command that runs in the background before Gradle, such as the fetch of the build cache that the build job of the run
# hands over. Its output comes first in the output of the build, and when it fails the build still runs and builds what the cache does not hold.
#
# The command wait writes the moment at which it was called, when the tests waited for nothing but the build, and the moment at which the build ended.
# scripts/check_job_times.py reads both from the log of the job and finds out how much the build delayed the tests.
set -u
folder="${BUILD_LOG_FOLDER:-build-log}"
gradle="$(dirname "$0")/gradle_with_retry.sh"

case "${1:-}" in
  start)
    shift
    [ "$#" -gt 0 ] || { echo "Name the Gradle tasks to build." >&2; exit 2; }
    mkdir -p "$folder"
    rm -f "$folder/result" "$folder/result.part"
    # The build holds none of the outputs of the step, so the step ends at once and the build goes on. It runs at the lowest priority of the
    # processor, so that the emulator gets the processor first, and the build takes the time that the emulator leaves.
    nohup nice -n 19 "$0" run "$@" < /dev/null > /dev/null 2>&1 &
    echo "The build of $* runs in the background."
    ;;
  run)
    shift
    : > "$folder/output.txt"
    if [ -n "${BUILD_FIRST:-}" ]; then
      bash -c "$BUILD_FIRST" >> "$folder/output.txt" 2>&1 || echo "The command before the build failed with $?." >> "$folder/output.txt"
    fi
    "$gradle" --daemon "$@" >> "$folder/output.txt" 2>&1
    # The result is written when the build ends, and only then, so that a build that is still running is never read as done.
    echo "$?" > "$folder/result.part"
    mv "$folder/result.part" "$folder/result"
    ;;
  wait)
    limit="${BUILD_WAIT_SECONDS:-1800}"
    asked="$(date -u +%FT%TZ)"
    waited=0
    while [ ! -f "$folder/result" ]; do
      if [ ! -d "$folder" ]; then echo "No build was started in the background." >&2; exit 2; fi
      if [ "$waited" -ge "$limit" ]; then
        echo "The build did not end within $limit seconds. Its output so far:" >&2
        cat "$folder/output.txt" >&2 2>/dev/null
        exit 1
      fi
      sleep 1
      waited=$((waited + 1))
    done
    cat "$folder/output.txt" 2>/dev/null
    result="$(cat "$folder/result")"
    echo "The build ended with $result after a wait of $waited seconds."
    echo "Moment of the job: tests_ready $asked"
    echo "Moment of the job: build_ended $(date -u -r "$folder/result" +%FT%TZ)"
    exit "$result"
    ;;
  *)
    echo "Usage: $0 start TASK... | wait" >&2
    exit 2
    ;;
esac
