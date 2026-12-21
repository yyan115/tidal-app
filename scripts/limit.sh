#!/usr/bin/env bash
# Runs a command with a time limit, and says what it waited for when the limit is reached.
# A step of a device job that waits for the emulator has no end of its own when the emulator stops answering, and the job then ends only at its
# limit of the whole job, after an hour, with no word about where it stopped. Each step has a limit that fits its normal time instead.
#
# Usage: scripts/limit.sh [-i] SECONDS WHAT COMMAND [ARGUMENT...]
# WHAT names the step in the message, such as "The preparation of the emulator". A command that is cut at the limit ends this script with 124.
# With -i a command that fails is no error, as with "|| true", but a command that is cut at the limit still is. A command that does not end ten seconds after
# the request to end is stopped by force, and LIMIT_KILL_AFTER changes these ten seconds.
set -u
ignore=false
if [ "${1:-}" = "-i" ]; then ignore=true; shift; fi
if [ "$#" -lt 3 ] || ! [[ "$1" =~ ^[0-9]+$ ]]; then
  echo "Usage: $0 [-i] SECONDS WHAT COMMAND [ARGUMENT...]" >&2
  exit 2
fi
seconds="$1"; what="$2"; shift 2

began=$SECONDS
timeout --kill-after="${LIMIT_KILL_AFTER:-10}" "$seconds" "$@"
code=$?
# 137 is the status of a command that did not end after the request to end and was stopped by force.
if [ "$code" -eq 124 ] || { [ "$code" -eq 137 ] && [ $((SECONDS - began)) -ge "$seconds" ]; }; then
  echo "::error::$what did not end within $seconds seconds, so it was stopped."
  if command -v adb > /dev/null 2>&1; then
    echo "The devices that adb sees:"
    timeout 10 adb devices -l 2>&1 || true
  fi
  exit 124
fi
if [ "$code" -ne 0 ] && [ "$ignore" = true ]; then exit 0; fi
exit "$code"
