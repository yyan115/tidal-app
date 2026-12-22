#!/usr/bin/env bash
# Closes the notices of Android that an app has stopped or does not answer. They came up while the emulator started.
#
# With the setting hide_error_dialogs Android shows no new notice, and it ends an app that does not answer. A notice from before the setting stays on
# the screen until somebody answers it, and Android dims everything under it to 40 % of its brightness. The tests that read the colours of a text then fail.
# An emulator that needs minutes to start is slow enough for such a notice, which can be of any app of the image or of the system itself.
#
# Android 13 and later close these notices when they are asked to close the windows of the system. Android sends that request from one app to the next, and an
# app that does not answer can hold it, so the script waits ten seconds for it at most. An app whose notice is still there is stopped, which takes its notice
# away on every version, and Android starts it again when it is needed. A notice that stays fails the run before the first test, and the emulator is
# then started again once.
#
# Usage: scripts/close_notices.sh, after the setting and after scripts/prepare_emulator.sh
# NOTICE_ATTEMPTS, NOTICE_WAIT_SECONDS and NOTICE_REQUEST_SECONDS change the number of the tries, the wait after each and the limit of the request.
set -u
attempts="${NOTICE_ATTEMPTS:-30}"
wait_seconds="${NOTICE_WAIT_SECONDS:-2}"
request_seconds="${NOTICE_REQUEST_SECONDS:-10}"

if [ "$(adb shell settings get global hide_error_dialogs | tr -d '\r')" != "1" ]; then
  echo "The setting hide_error_dialogs is off, so Android would show the next notice again."
  exit 1
fi

# The titles of the windows of the notices, such as "Application Not Responding: com.android.systemui".
notices() {
  local windows
  windows="$(adb shell dumpsys window windows | tr -d '\r')"
  grep -q 'Window #' <<< "$windows" || return 1
  grep -E 'Window #' <<< "$windows" | grep -oE 'Application (Not Responding|Error): [^} ]+' | sort -u
  return 0
}

# The titles in one line.
in_words() { paste -sd ',' <<< "$1" | sed 's/,/, /g'; }

first=""
for ((attempt = 0; attempt <= attempts; attempt++)); do
  if ! shown="$(notices)"; then
    echo "Android did not list its windows."
    exit 1
  fi
  if [ -z "$shown" ]; then
    if [ -n "$first" ]; then
      echo "Closed the notices that came up while the emulator started: $(in_words "$first")."
    else
      echo "No notice of an app lies on the screen."
    fi
    exit 0
  fi
  [ "$attempt" -lt "$attempts" ] || break
  [ -n "$first" ] || first="$shown"
  if [ "$attempt" -eq 0 ]; then
    timeout "$request_seconds" adb shell am broadcast --receiver-foreground -a android.intent.action.CLOSE_SYSTEM_DIALOGS > /dev/null
  else
    # The title ends with the name of the process, which is the name of the app and, for a second process of it, a colon and a word.
    while read -r title; do
      process="${title##*: }"
      adb shell am force-stop "${process%%:*}" < /dev/null
    done <<< "$shown"
  fi
  sleep "$wait_seconds"
done
echo "::error::A notice of Android stays on the screen: $(in_words "$shown")."
exit 1
