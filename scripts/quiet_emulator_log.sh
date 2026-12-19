#!/usr/bin/env bash
# Silences the apps of Google that fill the log of an emulator, above all its keyboard.
#
# The keyboard writes lines of several kilobytes each time the language of the phone changes, and PseudoLocaleTest changes it often. The log went through
# the same connection as the tests, fifty megabytes in eight minutes. On Android 15 the connection broke in the middle of such a flood for less than a
# second, and the run of the tests ended with it: "Test run failed to complete" with no failed test. The lines of the app and of Android itself stay.
#
# Usage: scripts/quiet_emulator_log.sh
set -u
tags=(InputMethodEntryManager GoogleInputMethodService SuperDelight SP LmManager KeyboardHeightUtil SystemSubtypesReportModule KeyboardThemeProvider
  SuperpacksManagerImpl StyledKeyboardThemeBuilder AndroidIME DataFileManager AbstractSyncResultCallback KeyboardModeManager KeyboardGroupDefParser StylusModule
  AiAiEcho GoogleApiManager GoogleApiAvailability GoogleCertificates GooglePlayServicesUtil)
commands=""
for tag in "${tags[@]}"; do commands+="setprop log.tag.$tag S; "; done
adb shell "$commands"
quiet="$(adb shell getprop "log.tag.${tags[0]}" | tr -d '\r')"
[ "$quiet" = "S" ] || { echo "The emulator did not take the log level of ${tags[0]}."; exit 1; }
echo "The log of ${#tags[@]} parts of the Google apps is off."
