#!/usr/bin/env bash
# Runs the tests of the scripts with a temporary folder of their own and fails when a test leaves a file or a folder in it. A test that does not
# remove what it makes fills the temporary folder of the computer over many runs, and on a computer that keeps this folder in memory the runs
# of a day used all of its file entries.
# It also fails when a test calls the adb of the computer. A test gives a script that calls adb a stand-in, because the real adb starts its server when none
# runs, and the server stays after the tests and keeps its log in the temporary folder. The same holds for gh, which asks GitHub, waits for the answer and can
# write there. A test that leaves a new file in the project fails the run as well, because such a file gets into a commit unseen.
# The test files run side by side, one process for each file and as many at a time as the computer has processors, because one after the other
# they took most of the two minutes that their job may take. The output of a file is printed when the file failed.
# usage: script_tests.sh [FOLDER_OF_THE_TESTS]
set -uo pipefail
tests="${1:-scripts}"
folder="$(mktemp -d)"
results="$(mktemp -d)"
trap 'rm -rf "$folder" "$results"' EXIT
started=$SECONDS
export TESTS="$tests" RESULTS="$results"
mkdir "$results/bin"
for tool in adb gh; do
  cat > "$results/bin/$tool" << 'END'
#!/bin/sh
echo "$TEST_FILE: ${0##*/} $*" >> "$RESULTS/calls"
exit 1
END
  chmod +x "$results/bin/$tool"
done
new_files() { git ls-files --others --exclude-standard 2> /dev/null | sort; }
before="$(new_files)"
find "$tests" -maxdepth 1 -name 'test_*.py' -printf '%f\n' | sort |
  TMPDIR="$folder" PATH="$results/bin:$PATH" xargs -r -P "$(nproc)" -I '{}' sh -c \
    'TEST_FILE="$1" python3 -m unittest discover -s "$TESTS" -p "$1" > "$RESULTS/$1.log" 2>&1; echo "$?" > "$RESULTS/$1.status"' sh '{}'
status=0
ran=0
files=0
for log in "$results"/*.log; do
  [ -e "$log" ] || break
  files=$((files + 1))
  count="$(sed -n 's/^Ran \([0-9][0-9]*\) tests\{0,1\} in .*/\1/p' "$log" | tail -1)"
  ran=$((ran + ${count:-0}))
  if [ "$(cat "${log%.log}.status" 2> /dev/null)" != "0" ]; then
    status=1
    echo "::error::$(basename "$log" .log) failed"
    cat "$log"
  elif [ "${count:-0}" -eq 0 ]; then
    # A file that ends by itself before its tests run would otherwise count as passed.
    status=1
    echo "::error::$(basename "$log" .log) ran no test"
    cat "$log"
  fi
done
echo "Ran $ran tests of $files files in $((SECONDS - started)) s"
if [ "$files" -eq 0 ]; then
  echo "::error::No test file in $tests"
  exit 1
fi
left="$(ls -A "$folder")"
if [ -n "$left" ]; then
  echo "::error::The tests of the scripts left $(wc -l <<<"$left") files or folders in the temporary folder. A test removes what it makes, for example with addCleanup."
  for name in $left; do
    echo "$name: $(ls -A "$folder/$name" 2> /dev/null | tr '\n' ' ')"
  done
  exit 1
fi
if [ -e "$results/calls" ]; then
  echo "::error::The tests of the scripts called the adb or the gh of the computer. A test puts a stand-in for them into the PATH of the script."
  sort "$results/calls"
  exit 1
fi
new="$(comm -13 <(printf '%s\n' "$before") <(new_files))"
if [ -n "$new" ]; then
  echo "::error::The tests of the scripts left new files in the project. A test writes into a temporary folder."
  echo "$new"
  exit 1
fi
if [ "$status" -eq 0 ]; then
  echo "OK"
fi
exit "$status"
