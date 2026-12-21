#!/usr/bin/env bash
# Checks what a test inside the app cannot cause. A separate app with notification access, like the app of a watch, reads the player and presses
# its buttons. Android hides apps from each other, so a stand-in inside the test app does not show what happens on a phone. Then a headset button,
# another app that takes the sound and headphones that are pulled out happen, and the debug log must say why playback paused each time.
#
# Usage: scripts/check_outside_events.sh, with one emulator running and the debug app built (./gradlew :app:assembleDebug).
# It clears the data of the debug app, so it runs on an emulator only.
set -u
cd "$(dirname "$0")/.." || exit 1

pkg=io.github.yyan115.opentune.debug
code=io.github.yyan115.opentune
standin=$code.standin
apk=app/build/outputs/apk/debug/app-debug.apk
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Set ANDROID_HOME to the Android SDK}}"
tools="$(ls -d "$sdk"/build-tools/* | sort -V | tail -n 1)"
jar="$(ls -d "$sdk"/platforms/android-[0-9]*/android.jar | sort -V | tail -n 1)"
javac="${JAVA_HOME:+$JAVA_HOME/bin/}javac"
keytool="${JAVA_HOME:+$JAVA_HOME/bin/}keytool"
work="$(mktemp -d)"
trap 'adb uninstall "$standin" > /dev/null 2>&1; rm -rf "$work"' EXIT

[ -f "$apk" ] || { echo "$apk is missing. Build it with ./gradlew :app:assembleDebug"; exit 1; }
[ "$(adb shell getprop ro.boot.qemu | tr -d '\r')$(adb shell getprop ro.kernel.qemu | tr -d '\r')" != "" ] || { echo "This is not an emulator."; exit 1; }

# The stand-in is built with the tools of the SDK, so it needs no place in the Gradle build.
mkdir -p "$work/classes" "$work/dex"
"$tools/aapt2" link -I "$jar" --manifest scripts/watch_standin/AndroidManifest.xml --min-sdk-version 29 --target-sdk-version 34 -o "$work/unsigned.apk" || exit 1
"$javac" -nowarn --release 11 -classpath "$jar" -d "$work/classes" scripts/watch_standin/Listener.java || exit 1
"$tools/d8" --lib "$jar" --min-api 29 --output "$work/dex" $(find "$work/classes" -name '*.class') || exit 1
(cd "$work/dex" && zip -q "$work/unsigned.apk" classes.dex) || exit 1
"$tools/zipalign" -f 4 "$work/unsigned.apk" "$work/standin.apk" || exit 1
"$keytool" -genkeypair -keystore "$work/key" -storepass android -keypass android -alias key -keyalg RSA -validity 30 -dname CN=standin > /dev/null 2>&1 || exit 1
"$tools/apksigner" sign --ks "$work/key" --ks-pass pass:android "$work/standin.apk" || exit 1

adb install -r -t "$apk" > /dev/null || exit 1
adb install -r "$work/standin.apk" > /dev/null || exit 1
adb shell pm clear "$pkg" > /dev/null || exit 1
adb shell pm grant "$pkg" android.permission.POST_NOTIFICATIONS > /dev/null 2>&1
adb shell cmd notification allow_listener "$standin/$standin.Listener" || exit 1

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
watch() { answer -a "$standin.COMMAND" -p "$standin" --es command "$1"; }

failed=0
pass() { echo "PASS  $1"; }
fail() { echo "FAIL  $1"; failed=1; }

# Asks the stand-in until the player is in the wanted state, and prints the title that it shows.
until_player() {
  local wanted="$1" title="$2" seen="" shown
  for _ in $(seq 1 30); do
    seen="$(watch state)"
    shown="${seen##*|}"
    if [[ "$seen" == "$pkg|$wanted|"* ]] && [[ "$shown" == $title ]]; then echo "$shown"; return 0; fi
    sleep 1
  done
  echo "wanted $wanted $title, the stand-in saw: ${seen:-no answer}" >&2
  return 1
}

[ "$(app seed)" = "seeded 3" ] || { echo "The app did not take the songs."; exit 1; }
adb shell am start -W -a android.media.action.MEDIA_PLAY_FROM_SEARCH -n "$pkg/$code.MainActivity" --es query Outside > /dev/null || exit 1
if first="$(until_player playing 'Outside Song *')"; then pass "A watch app sees the song that plays"; else fail "A watch app sees the song that plays"; exit 1; fi
# The buttons of a watch arrive while the app is in the background. The launcher is opened by its intent and not by the Home key: after an
# app-switch key Android drops every key that is still waiting when the switch takes longer than half a second, and the headset button below
# is such a key on a slow emulator.
adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.HOME > /dev/null

watch pause > /dev/null
if until_player paused "$first" > /dev/null; then pass "Pause from a watch app"; else fail "Pause from a watch app"; fi
watch play > /dev/null
if until_player playing "$first" > /dev/null; then pass "Play from a watch app"; else fail "Play from a watch app"; fi
watch pause > /dev/null
until_player paused "$first" > /dev/null
watch next > /dev/null
second=""
for _ in $(seq 1 30); do
  second="$(watch state)"; second="${second##*|}"
  [ -n "$second" ] && [ "$second" != "$first" ] && break
  sleep 1
done
if [ -n "$second" ] && [ "$second" != "$first" ]; then pass "Next from a watch app"; else fail "Next from a watch app"; fi
# The player is paused at the start of the second song, so Previous goes to the song before it.
watch previous > /dev/null
if [ "$second" != "$first" ] && until_player paused "$first" > /dev/null; then pass "Previous from a watch app"; else fail "Previous from a watch app"; fi

# Whether the debug log gets a line of the category $1 that matches $2. The columns of the file are the category, the time and the words.
logged() {
  for _ in $(seq 1 20); do
    adb shell run-as "$pkg" cat files/debug/events.log 2>/dev/null | awk -F'\t' -v category="$1" '$1 == category { print $3 }' | grep -qE -- "$2" && return 0
    sleep 1
  done
  return 1
}
check_log() { if logged "$1" "$2"; then pass "$3"; else fail "$3"; fi; }

check_log CTRL "^controller connected: $standin$" "The log names the app that connects"
check_log CTRL "^(play or pause|next|previous) from $standin$" "The log names the app that presses a button"

watch play > /dev/null
until_player playing "$first" > /dev/null
adb shell input keyevent KEYCODE_MEDIA_PLAY_PAUSE
if until_player paused "$first" > /dev/null; then pass "Pause from a headset button"; else fail "Pause from a headset button"; fi
check_log CTRL "^button MEDIA_PLAY_PAUSE from " "The log names the headset button"

watch play > /dev/null
until_player playing "$first" > /dev/null
[ "$(watch take)" = "taken" ] || fail "The stand-in could not take the sound"
if until_player paused "$first" > /dev/null; then pass "Pause when another app takes the sound"; else fail "Pause when another app takes the sound"; fi
check_log PLAYER "^pause: audio focus lost to another app$" "The log says that another app took the sound"

watch play > /dev/null
until_player playing "$first" > /dev/null
# Only the system may say that headphones were pulled out, so this needs the root of an emulator image without the Play Store.
if adb root > /dev/null 2>&1 && adb wait-for-device && [ "$(adb shell id -u | tr -d '\r')" = "0" ]; then
  adb shell am broadcast --receiver-foreground -a android.media.AUDIO_BECOMING_NOISY > /dev/null
  if until_player paused "$first" > /dev/null; then pass "Pause when headphones are pulled out"; else fail "Pause when headphones are pulled out"; fi
  check_log PLAYER "^pause: headphones disconnected$" "The log says that headphones were disconnected"
else
  echo "SKIP  Headphones that are pulled out: this emulator image gives no root"
fi

# Nothing of the log names a song or a file of the listener.
if adb shell run-as "$pkg" cat files/debug/events.log | grep -qE "Outside Song|outside-songs|song[123]\.wav"; then fail "The log names no file"; else pass "The log names no file"; fi

adb shell am force-stop "$pkg"
adb shell pm clear "$pkg" > /dev/null
[ "$failed" = 0 ] && echo "All outside checks passed." || echo "An outside check failed."
exit "$failed"
