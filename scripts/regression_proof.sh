#!/usr/bin/env bash
# The unit tests that a pull request adds or changes for a fix, marked `// Fixes: <line of the changelog>`, run on the code of main, where the
# fault is still there, so each of them must fail there. A test that passes on the code of main does not prove its fix. The tests on a device
# of a fix are proved the same way by hand, and the pull request says so.
#
# Usage: scripts/regression_proof.sh [base]   (base defaults to origin/main)
set -euo pipefail

base="${1:-origin/main}"
merge="$(git merge-base "$base" HEAD)"
mapfile -t files < <(git diff --name-only --diff-filter=AM "$merge" HEAD -- 'app/src/test/*.kt' 'core/src/test/*.kt' | xargs -r grep -l '// Fixes: ' || true)
if [ "${#files[@]}" -eq 0 ]; then
  echo "No unit test of this change proves a fix."
  exit 0
fi

restore() { git checkout HEAD -- app/src/main core/src/main; }
trap restore EXIT
git checkout "$merge" -- app/src/main core/src/main

status=0
for file in "${files[@]}"; do
  class="$(basename "$file" .kt)"
  if [[ "$file" == core/* ]]; then task=":core:test"; else task=":app:testDebugUnitTest"; fi
  # Each marked test by its name, so that a test of the same class that passes on main does not hide the one that proves the fix.
  mapfile -t methods < <(grep -A2 '// Fixes: ' "$file" | grep -o '@Test fun [A-Za-z0-9_]*' | sed 's/@Test fun //')
  for method in "${methods[@]}"; do
    log="$(mktemp)"
    if scripts/gradle_with_retry.sh --no-daemon "$task" --tests "*.$class.$method" >"$log" 2>&1; then
      echo "::error file=$file::$class.$method passes on the code of main, so it does not prove its fix"
      status=1
    elif grep -qE 'There were failing tests|tests completed, [0-9]+ failed' "$log"; then
      echo "$class.$method fails on the code of main, as the proof of a fix must"
    elif grep -qE '^e: ' "$log"; then
      echo "$class.$method does not compile against the code of main: the fix adds what it tests"
    else
      # Neither a test failure nor a compile error: the build itself failed, so nothing was proved.
      echo "::error file=$file::$class.$method could not run on the code of main"
      tail -20 "$log"
      status=1
    fi
    rm -f "$log"
  done
done
exit "$status"
