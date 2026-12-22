#!/usr/bin/env bash
# Builds the stand-in for other apps, which the checks from outside the app install (scripts/outside_app.sh). It is built with the tools of the SDK, so it needs no place
# in the Gradle build. That takes ten seconds and no emulator, so a device job does it while the emulator starts.
#
# Usage: scripts/build_standin.sh APK
# APK is the file to write. It is there only when it is complete.
set -eu
cd "$(dirname "$0")/.."
target="$1"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Set ANDROID_HOME to the Android SDK}}"
tools="$(ls -d "$sdk"/build-tools/* | sort -V | tail -n 1)"
jar="$(ls -d "$sdk"/platforms/android-[0-9]*/android.jar | sort -V | tail -n 1)"
java="${JAVA_HOME:+$JAVA_HOME/bin/}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

mkdir -p "$work/classes" "$work/dex" "$(dirname "$target")"
"$tools/aapt2" link -I "$jar" --manifest scripts/watch_standin/AndroidManifest.xml --min-sdk-version 29 --target-sdk-version 34 -o "$work/unsigned.apk"
"${java}javac" -nowarn --release 11 -classpath "$jar" -d "$work/classes" scripts/watch_standin/*.java
"$tools/d8" --lib "$jar" --min-api 29 --output "$work/dex" $(find "$work/classes" -name '*.class')
(cd "$work/dex" && zip -q "$work/unsigned.apk" classes.dex)
"$tools/zipalign" -f 4 "$work/unsigned.apk" "$work/standin.apk"
"${java}keytool" -genkeypair -keystore "$work/key" -storepass android -keypass android -alias key -keyalg RSA -validity 30 -dname CN=standin > /dev/null 2>&1
"$tools/apksigner" sign --ks "$work/key" --ks-pass pass:android "$work/standin.apk"
mv "$work/standin.apk" "$target"
