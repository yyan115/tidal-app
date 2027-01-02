#!/usr/bin/env bash
# The part that the checks from outside the app share: scripts/check_outside_events.sh and scripts/check_first_press.sh read it in with "source". It installs
# the debug app and the stand-in for other apps, gives the app three songs, starts to play them, and holds the functions that press buttons and look.
# It clears the data of the debug app, so it runs on an emulator only.
#
# The emulator can be lost in a check as it can in the tests, which says nothing about the app. When a script fails and the emulator no longer answers, the marker of the
# ready emulator goes, the loss is written down and the job starts the emulator again once and runs the checks again. A check that had failed before keeps the job red,
# and so does a test that had failed before, which the job says with EARLIER_FAILURE set to another number than 0.

pkg=io.github.yyan115.opentune.debug
code=io.github.yyan115.opentune
standin=$code.standin
apk=app/build/outputs/apk/debug/app-debug.apk
standin_apk="${STANDIN_APK:-build-log/standin.apk}"
work="$(mktemp -d)"
failed=0

# Whether the emulator answers. The wait is short, because scripts/limit.sh ends a script by force ten seconds after its limit.
answers() { [ "$(timeout "${ALIVE_SECONDS:-5}" adb shell echo alive 2> /dev/null | tr -d '\r')" = alive ]; }
# Whether no check has failed and no test before the checks.
clean() { [ "$failed" = 0 ] && [ "${EARLIER_FAILURE:-0}" = 0 ]; }

end() {
  local code=$?
  [ -z "${log_of_root:-}" ] || kill "$log_of_root" 2> /dev/null
  if [ "$code" != 0 ] && clean && ! answers; then
    python3 scripts/lost_emulators.py --add "${0##*/}"
    rm -f "${EMULATOR_READY_FILE:-build-log/emulator-ready}"
    echo "::warning title=Lost emulator::The emulator was lost during ${0##*/}."
  else
    timeout 30 adb uninstall "$standin" > /dev/null 2>&1
  fi
  rm -rf "$work"
  exit "$code"
}
trap end EXIT
# Without these a script that scripts/limit.sh ends would reach its end with the status 0.
trap 'exit 143' INT TERM

[ -f "$apk" ] || { echo "$apk is missing. Build it with ./gradlew :app:assembleDebug"; exit 1; }
[ "$(adb shell getprop ro.boot.qemu | tr -d '\r')$(adb shell getprop ro.kernel.qemu | tr -d '\r')" != "" ] || { echo "This is not an emulator."; exit 1; }

# A job of the checks has built the stand-in while its emulator started.
if [ ! -f "$standin_apk" ]; then
  standin_apk="$work/standin.apk"
  scripts/build_standin.sh "$standin_apk" || exit 1
fi

adb install -r -t "$apk" > /dev/null || exit 1
adb install -r "$standin_apk" > /dev/null || exit 1
adb shell pm clear "$pkg" > /dev/null || exit 1
adb shell pm grant "$pkg" android.permission.POST_NOTIFICATIONS > /dev/null 2>&1
adb shell cmd notification allow_listener "$standin/$standin.Listener" || exit 1
adb shell appwidget grantbind --package "$standin" --user 0 || exit 1

# Three songs of silence, which the app gets as files of its own. They last ten minutes, so no song ends by itself during a check.
python3 - "$work" <<'PY'
import sys, wave
for number in (1, 2, 3):
    with wave.open(f"{sys.argv[1]}/song{number}.wav", "wb") as song:
        song.setnchannels(1); song.setsampwidth(1); song.setframerate(8000)
        song.writeframes(b"\x80" * (8000 * 600))
PY
adb shell run-as "$pkg" mkdir -p files/outside-songs || exit 1
for number in 1 2 3; do
  adb push "$work/song$number.wav" "/data/local/tmp/outside$number.wav" > /dev/null || exit 1
  adb shell run-as "$pkg" cp "/data/local/tmp/outside$number.wav" "files/outside-songs/song$number.wav" || exit 1
  adb shell rm "/data/local/tmp/outside$number.wav"
done

# Prints the answer of a receiver, or nothing. The shell waits for the end of a broadcast. On Android 13 and earlier a broadcast of the background
# waits behind the background broadcasts of every other app, so the commands go to the line of the foreground, which Android delivers at once.
answer() { adb shell am broadcast --receiver-foreground --include-stopped-packages "$@" 2>/dev/null | tr -d '\r' | sed -n 's/.*data="\(.*\)"$/\1/p'; }
app() { answer -n "$pkg/$code.preview.OutsideCheckReceiver" --es command "$1"; }
watch() { answer -a "$standin.COMMAND" -p "$standin" --es command "$1" --es app "$pkg"; }
# The launcher is opened by its intent and not by the Home key: after an app-switch key Android drops every key that is still waiting when the switch
# takes longer than half a second, and the button of a headset is such a key on a slow emulator.
home() { adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.HOME > /dev/null; }

pass() { echo "PASS  $1"; }
fail() {
  echo "FAIL  $1"
  echo "::error title=Failed check from outside::${0##*/}: $1"
  # The checks after a device that is gone say nothing about the app, so the script ends, and its end tells whether the emulator was lost.
  ! clean || answers || exit 1
  failed=1
}

# Asks the stand-in until the player is in the wanted state, and prints the title that it shows.
until_player() {
  local wanted="$1" title="$2" seen="" shown
  for _ in $(seq 1 "${3:-30}"); do
    seen="$(watch state)"
    shown="${seen##*|}"
    if [[ "$seen" == "$pkg|$wanted|"* ]] && [[ "$shown" == $title ]]; then echo "$shown"; return 0; fi
    sleep 1
  done
  echo "wanted $wanted $title, the stand-in saw: ${seen:-no answer}" >&2
  return 1
}

# Switches adb to root, which the emulator images without the Play Store allow. The answer of "adb root" can be lost although the switch took place, so the emulator is
# asked. The switch ends the log of the emulator that the job writes, so a second one goes into a file of its own in logcat/.
to_root() {
  adb root > /dev/null 2>&1
  adb wait-for-device
  local user=""
  for _ in $(seq 1 10); do
    user="$(adb shell id -u | tr -d '\r')"
    [ "$user" = 0 ] && break
    sleep 1
  done
  [ "$user" = 0 ] || { fail "The emulator gave no root, and adb shell runs as user ${user:-unknown}"; return 1; }
  if [ -d logcat ]; then
    local name="${0##*/}"
    adb logcat -v threadtime -b main,system,crash '*:I' > "logcat/${name%.sh}-start-${EMULATOR_ATTEMPT:-1}.txt" 2>&1 < /dev/null &
    log_of_root=$!
  fi
}

[ "$(app seed)" = "seeded 3" ] || { echo "The app did not take the songs."; exit 1; }
adb shell am start -W -a android.media.action.MEDIA_PLAY_FROM_SEARCH -n "$pkg/$code.MainActivity" --es query Outside > /dev/null || exit 1
if first="$(until_player playing 'Outside Song *')"; then pass "A watch app sees the song that plays"; else fail "A watch app sees the song that plays"; exit 1; fi
