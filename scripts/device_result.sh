#!/usr/bin/env bash
# Passes when every part of the device tests of one Android version passed in this attempt of the run, or when all of them were left out with proof.
#
# The device tests of a version run in parts, each in its own job. The ruleset of main waits for one check of each version, and the job that
# calls this script reports that check. A part that failed, was cancelled, was skipped or is missing fails the check.
#
# The one exception is a run whose job "Decision on the device tests" found the proof that they passed on the same inputs before
# (scripts/device_tests_of_main.py). DEVICE_TESTS is its answer, skip or run, and DEVICE_JOBS the result that GitHub gives all parts together. The check
# passes without a part only when the answer is skip and GitHub started no part. An answer that is missing changes nothing.
#
# A pull request that stands below another one in a stack leaves the device tests to the top of the stack. FULL_RUN is the answer of the job "Place in the
# stack", skip or run. The check passes then as well, and the required check "Full run" holds the pull request back until the top has passed them
# (scripts/stack_run.py).
#
# Usage: scripts/device_result.sh API PARTS
set -euo pipefail

api="${1:?The Android version, such as 29 or 37.0}"
parts="${2:?The number of parts of the device tests}"
[[ "$api" =~ ^[0-9]+(\.[0-9]+)?$ ]] || { echo "Not an Android version: $api" >&2; exit 2; }
[[ "$parts" =~ ^[1-9][0-9]*$ ]] || { echo "Not a number of parts: $parts" >&2; exit 2; }
: "${GITHUB_REPOSITORY:?}" "${GITHUB_RUN_ID:?}" "${GITHUB_RUN_ATTEMPT:?}"

if [ "${DEVICE_TESTS:-}" = "skip" ] && [ "${DEVICE_JOBS:-}" = "skipped" ]; then
  echo "The device tests of Android $api passed on the same inputs before, so this run left them out. The job 'Decision on the device tests' shows the proof."
  exit 0
fi

if [ "${FULL_RUN:-}" = "skip" ] && [ "${DEVICE_JOBS:-}" = "skipped" ]; then
  echo "This run leaves the device tests of Android $api to the full run of the top of its stack. The check 'Full run' waits for that run."
  exit 0
fi

# The name of a job carries the name of the calling job in front when another workflow calls the checks, so the name is matched by its end.
results() {
  gh api "repos/$GITHUB_REPOSITORY/actions/runs/$GITHUB_RUN_ID/attempts/$GITHUB_RUN_ATTEMPT/jobs?per_page=100" --paginate \
    --jq ".jobs[] | select(.name | test(\"(^|/ )Android ${api//./\\\\.} device tests, part [0-9]+ of ${parts}\$\")) | \"\(.conclusion) \(.name)\""
}

# The list is read again when GitHub does not answer, or when it does not yet hold the result of every part.
list=""
for attempt in 1 2 3 4 5; do
  if list="$(results)" && [ "$(grep -c . <<< "$list")" -eq "$parts" ] && ! grep -q '^null ' <<< "$list"; then break; fi
  [ "$attempt" -eq 5 ] || sleep "${DEVICE_RESULT_WAIT:-10}"
done

echo "Android $api device tests:"
echo "${list:-  no part found}" | sed 's/^/  /'
found="$(grep -c . <<< "$list" || true)"
if [ "$found" -ne "$parts" ]; then
  echo "Expected $parts parts and found $found." >&2
  exit 1
fi
if grep -qv '^success ' <<< "$list"; then
  echo "A part did not pass." >&2
  exit 1
fi
