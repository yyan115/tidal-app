#!/usr/bin/env bash
# Signs the release app of the build with a key of the checks, so that it can be installed on an emulator.
#
# The release build has no key: only the release workflow holds the key of the listeners. The app that the Monkey runs on is this release app, with its
# shrinking and its code unchanged, and only the signature differs. The key is the key of the preview app when the run has it (OPENTUNE_PREVIEW_KEYSTORE,
# OPENTUNE_PREVIEW_STORE_PASSWORD and OPENTUNE_PREVIEW_KEY_ALIAS, which is preview when it is not set). A run without the secrets, such as one of a fork, signs
# with the debug key that the Android build made in the home folder.
#
# Usage: scripts/sign_for_emulator.sh UNSIGNED_APK SIGNED_APK, with ANDROID_HOME set to the Android SDK
set -u
if [ "$#" -ne 2 ]; then
  echo "Usage: $0 UNSIGNED_APK SIGNED_APK" >&2
  exit 2
fi
unsigned="$1"; signed="$2"
[ -f "$unsigned" ] || { echo "::error::The release app $unsigned is missing."; exit 1; }
tools="$(ls -d "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}"/build-tools/* | sort -V | tail -n 1)"
aligned="$(mktemp)"
trap 'rm -f "$aligned"' EXIT

if [ -n "${OPENTUNE_PREVIEW_KEYSTORE:-}" ] && [ -f "$OPENTUNE_PREVIEW_KEYSTORE" ]; then
  echo "Signing with the key of the preview app."
  key=(--ks "$OPENTUNE_PREVIEW_KEYSTORE" --ks-key-alias "${OPENTUNE_PREVIEW_KEY_ALIAS:-preview}" --ks-pass env:OPENTUNE_PREVIEW_STORE_PASSWORD)
else
  echo "Signing with the debug key, because this run has no key of the preview app."
  key=(--ks "$HOME/.android/debug.keystore" --ks-key-alias androiddebugkey --ks-pass pass:android)
fi
# The package of the Android build is aligned already. apksigner needs the alignment, so it is made sure here.
"$tools/zipalign" -f -p 4 "$unsigned" "$aligned" || exit 1
"$tools/apksigner" sign "${key[@]}" --out "$signed" "$aligned" || exit 1
"$tools/apksigner" verify "$signed" || exit 1
echo "The release app is signed: $signed"
