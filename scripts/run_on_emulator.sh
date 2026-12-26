#!/usr/bin/env bash
# Installs and starts an emulator and runs the commands of a device job on it. The action run-on-emulator calls it, and calls it once more when the emulator did not
# come up or was lost.
#
# Usage: scripts/run_on_emulator.sh API [PROFILE], with the commands in the environment as COMMANDS, one on each line.
# The first command that fails ends the script with its result. Each command is written into the log before it runs.
set -eu
export PATH="$ANDROID_HOME/platform-tools:$PATH"
here="$(dirname "$0")"
echo "Moment of the job: emulator_install_began $(date -u +%FT%TZ)"
"$here/install_emulator.py" "$1"
echo "Moment of the job: emulator_installed $(date -u +%FT%TZ)"
"$here/boot_emulator.sh" "$1" "${2:-}"
file="$(mktemp)"
# An emulator that stands still takes the connection and never answers.
trap 'rm -f "$file"; timeout "${EMULATOR_STOP_SECONDS:-10}" adb -s emulator-5554 emu kill > /dev/null 2>&1 || true' EXIT
printf '%s\n' "$COMMANDS" > "$file"
PS4='[command] ' bash -exo pipefail "$file"
