#!/usr/bin/env bash
# Makes the launcher of the emulator start again after the first setup of the emulator is over, so that it never starts the home screen by itself during a test.
#
# A new emulator has a setup screen as its home screen for a moment. A launcher that comes up in that moment takes itself for one that is not the home screen, and
# makes a screen of its own for the list of recent apps (com.android.quickstep.RecentsActivity) instead of the list inside its home screen. It keeps that screen
# when the setup is over, and Android can show it where the home screen belongs. When the list of that screen loses its last app, the launcher starts the home
# screen. A test that closes the app is followed by a test that starts it before the launcher has done so, and the home screen then comes over the app of the next
# test, which nothing brings back. The list inside the home screen starts nothing. A test of Android 12L failed this way. In the logs of the jobs only Android 12L
# showed the screen of its own. The launcher of Android 12 to 16 has the code for it.
#
# The script waits until the home screen is the one of the launcher, which says that the setup is over. Then it ends the launcher and starts the home screen.
# The new launcher finds that it is the home screen and makes no screen of its own for the list. This happens in every job, so that every job has the same
# launcher, and a screen of its own that is still there after it fails the run before the first test.
#
# Usage: scripts/settle_home_screen.sh, with one emulator running. scripts/prepare_emulator.sh calls it.
# HOME_ATTEMPTS and HOME_WAIT_SECONDS change the number of the tries of each wait and the wait after each.
set -u
attempts="${HOME_ATTEMPTS:-60}"
wait_seconds="${HOME_WAIT_SECONDS:-1}"
launcher=com.google.android.apps.nexuslauncher

# The activity that Android starts for the key that leads home.
home_screen() { timeout 30 adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tr -d '\r' | tail -n 1; }
# The activities that Android holds now, one line for each, such as "* Hist #0: ActivityRecord{1d6a7c9 u0 com.example/.MainActivity t8}".
activities() { timeout 30 adb shell dumpsys activity activities | tr -d '\r' | grep "Hist "; }
own_list() { grep -q "$launcher/com.android.quickstep.RecentsActivity" <<< "$1"; }

# Waits until [1] is true, and says whether it became true.
wait_for() {
  local attempt
  for ((attempt = 1; attempt <= attempts; attempt++)); do
    "$1" && return 0
    sleep "$wait_seconds"
  done
  return 1
}

of_the_launcher() { home="$(home_screen)"; [[ "$home" == "$launcher"/* ]]; }
# The home screen is there, and the list of recent apps has no screen of its own. Android 13 closes the brace after the name of the activity, and other versions only at
# the end of the line.
settled() {
  now="$(activities)"
  grep -qF -e " $home " -e " $home}" <<< "$now" && ! own_list "$now"
}

home=""
if ! wait_for of_the_launcher; then
  echo "::error::The home screen of the emulator is still ${home:-not known} after $attempts tries, and not the one of the launcher."
  exit 1
fi
had_own_list=no
own_list "$(activities)" && had_own_list=yes
timeout 30 adb shell am force-stop "$launcher"
timeout 30 adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.HOME > /dev/null
now=""
if ! wait_for settled; then
  echo "::error::The launcher did not come back with its home screen alone after $attempts tries. Android holds these activities:"
  echo "$now"
  exit 1
fi
if [ "$had_own_list" = yes ]; then
  echo "The launcher had a screen of its own for the recent apps. It was started again, and the screen is gone."
else
  echo "The launcher was started again with its home screen."
fi
