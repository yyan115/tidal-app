#!/usr/bin/env bash
# The unit tests that a pull request adds or changes for a fix, marked `// Fixes: <line of the changelog>`, run on the code of main, where the
# fault is still there, so each of them must fail there. A test that passes on the code of main does not prove its fix. The tests of the kind of a
# fault, marked `// Fixes the kind (<form>): <line of the changelog>`, run the same way, because the fault is one of its kind. A new line under Fixed has
# at least one such unit test (scripts/check_fixes.py). The tests on a device of a fix are proved by hand, and the pull request says so.
#
# Only a fix that the pull request adds is proved. Its line of the changelog is in Unreleased at the head and not in Unreleased at the base. A
# marked test of an older fix, in a file that the pull request only reformats or edits, passes on the code of main, because the fault is gone
# there. Such a test is named and not run. scripts/regression_tests.py chooses the tests, which a test can check without Gradle.
#
# The code under test is exactly the code of app/src/main and core/src/main at the base. A file that exists only at the head is gone during the
# run, so a test that needs it does not compile. The tests of a module are compiled together, so one test that needs new code stops all of them. A
# marked test runs again then with the tests of the base around it, so that it is not taken for a test that needs new code itself. The head is
# restored afterwards, also when the script is interrupted.
#
# Usage: scripts/regression_proof.sh [base]   (base defaults to origin/main)
set -euo pipefail

base="${1:-origin/main}"
merge="$(git merge-base "$base" HEAD)"
selected="$(python3 "$(dirname "${BASH_SOURCE[0]}")/regression_tests.py" "$merge" HEAD)"

files=()
methods=()
while IFS=$'\t' read -r kind file method; do
  [ -n "$kind" ] || continue
  if [ "$kind" = skip ]; then
    echo "$(basename "$file" .kt).$method belongs to a fix that is already in the base"
  else
    files+=("$file")
    methods+=("$method")
  fi
done <<<"$selected"
if [ "${#files[@]}" -eq 0 ]; then
  echo "No unit test of this change proves a fix."
  exit 0
fi

# Removes every file of the main code, also the files that exist only at the head or only at the base, and writes the files of a commit.
main_code() {
  git rm -r -q -f --ignore-unmatch -- app/src/main core/src/main
  git checkout "$1" -- app/src/main core/src/main
}
# Does the same with the Kotlin files of the tests that run without a device. The other files of the tests, such as saved answers, stay as they are.
test_files() { grep -zE '^(app|core)/src/.*\.kt$' | grep -zvE '^(app/src/(main|debug|preview|androidTest)|core/src/main)/' || true; }
test_code() {
  git ls-files -z -- app/src core/src | test_files | xargs -0 -r git rm -q -f --
  git ls-tree -r -z --name-only "$1" -- app/src core/src | test_files | xargs -0 -r git checkout -q "$1" --
}
log="$(mktemp)"
restore() { main_code HEAD; test_code HEAD; rm -f "$log"; }
trap restore EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
trap 'exit 129' HUP
main_code "$merge"

# Runs one test by its name, so that a test of the same class that passes on main does not hide the one that proves the fix, and sets the result:
# passed, failed for a test that failed, uncompiled for a compile error, or broken for a build that failed for another reason.
try() {
  local task=":app:testDebugUnitTest"
  [[ "$1" == core/* ]] && task=":core:test"
  # The unit tests leave the checks of the threads out, and a task of their own runs them.
  [[ "$1" == app/src/test/*/threads/* ]] && task=":app:threadChecks"
  # The saved inputs of the fuzz tests run at the end of :core:test, and one of them can fail on the code of main for the same fix. Only the marked
  # test decides.
  if scripts/gradle_with_retry.sh --no-daemon "$task" -x :core:fuzzRegression --tests "*.$2" >"$log" 2>&1; then
    result=passed
  elif grep -qE 'There were failing tests|tests completed, [0-9]+ failed' "$log"; then
    result=failed
  elif grep -qE '^e: ' "$log"; then
    result=uncompiled
  else
    result=broken
  fi
}

status=0
# The modules whose tests do not compile as a whole against the code of main.
uncompiled=" "
for index in "${!files[@]}"; do
  file="${files[$index]}"
  module="${file%%/*}"
  test="$(basename "$file" .kt).${methods[$index]}"
  result=""
  if [[ "$uncompiled" != *" $module "* ]]; then
    try "$file" "$test"
    [ "$result" = uncompiled ] && uncompiled+="$module "
  fi
  if [[ "$uncompiled" == *" $module "* ]]; then
    test_code "$merge"
    git checkout HEAD -- "$file"
    try "$file" "$test"
    test_code HEAD
  fi
  case "$result" in
    passed)
      echo "::error file=$file::$test passes on the code of main, so it does not prove its fix"
      status=1
      ;;
    failed) echo "$test fails on the code of main, as the proof of a fix must" ;;
    uncompiled)
      echo "::warning file=$file::$test does not compile against the code of main: the fix adds what it tests, so this shows nothing about its behaviour"
      ;;
    *)
      # Neither a test failure nor a compile error: the build itself failed, so nothing was proved.
      echo "::error file=$file::$test could not run on the code of main"
      tail -20 "$log"
      status=1
      ;;
  esac
done
exit "$status"
