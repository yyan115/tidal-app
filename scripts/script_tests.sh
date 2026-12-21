#!/usr/bin/env bash
# Runs the tests of the scripts with a temporary folder of their own and fails when a test leaves a file or a folder in it. A test that does not
# remove what it makes fills the temporary folder of the computer over many runs, and on a computer that keeps this folder in memory the runs
# of a day used all of its file entries.
# usage: script_tests.sh [FOLDER_OF_THE_TESTS]
set -uo pipefail
tests="${1:-scripts}"
folder="$(mktemp -d)"
trap 'rm -rf "$folder"' EXIT
TMPDIR="$folder" python3 -m unittest discover -s "$tests" -p 'test_*.py'
status=$?
left="$(ls -A "$folder")"
if [ -n "$left" ]; then
  echo "::error::The tests of the scripts left $(wc -l <<<"$left") files or folders in the temporary folder. A test removes what it makes, for example with addCleanup."
  for name in $left; do
    echo "$name: $(ls -A "$folder/$name" 2> /dev/null | tr '\n' ' ')"
  done
  exit 1
fi
exit "$status"
