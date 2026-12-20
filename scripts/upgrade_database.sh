#!/usr/bin/env bash
# Makes the database file of a release for the upgrade test, UpgradeFromReleasesTest.
# The steps in the app are listed in app/src/androidTest/assets/upgrade/README.txt.
#
# Needs adb, ffmpeg, sqlite3 and gh, and an emulator with a root shell (a userdebug image) that
# no other work uses. Set ANDROID_SERIAL when more than one device is connected.
#
#   scripts/upgrade_database.sh songs
#       Writes the five made-up songs and pushes them to the device.
#   scripts/upgrade_database.sh install TAG_OR_APK
#       Installs a release by its tag, such as v0.8.5, from the release page of the project, or an
#       app file, and starts it.
#   scripts/upgrade_database.sh pull PACKAGE VERSION
#       Copies the library database of the app out as library-vVERSION.db, checks it, and removes
#       the app from the device.
set -euo pipefail

root=$(cd "$(dirname "$0")/.." && pwd)
assets=${UPGRADE_ASSETS:-$root/app/src/androidTest/assets/upgrade}
songs=(
  "UpgradeFixtures upgrade-1 Upgrade One|Upgrade Fixtures|220"
  "UpgradeFixtures upgrade-2 Upgrade Two|Upgrade Fixtures|440"
  "UpgradeFixtures upgrade-3 Upgrade Three|Upgrade Fixtures|660"
  "UpgradeFolder folder-1 Folder One|Upgrade Folder|330"
  "UpgradeFolder folder-2 Folder Two|Upgrade Folder|660"
)

make_songs() {
  local work
  work=$(mktemp -d)
  trap 'rm -rf "$work"' RETURN
  for song in "${songs[@]}"; do
    read -r folder file rest <<< "$song"
    IFS='|' read -r title album frequency <<< "$rest"
    # The title and artist are what the app shows. A song of 60 seconds counts as a play after 30.
    ffmpeg -v error -y -f lavfi -i "sine=frequency=$frequency:duration=60:sample_rate=44100" \
      -ac 1 -sample_fmt s16 -metadata "title=$title" -metadata "artist=Upgrade Fixtures" \
      -metadata "album=$album" "$work/$file.flac"
    adb shell mkdir -p "/sdcard/Music/$folder"
    adb push "$work/$file.flac" "/sdcard/Music/$folder/" > /dev/null
  done
  echo "The songs are in /sdcard/Music/UpgradeFixtures and /sdcard/Music/UpgradeFolder."
}

install_release() {
  local source=$1 apk work
  if [ ! -f "$source" ]; then
    work=$(mktemp -d)
    gh release download "$source" --repo yyan115/tidal-app --pattern '*.apk' \
      --pattern SHA256SUMS --dir "$work"
    (cd "$work" && sha256sum -c SHA256SUMS)
    apk=$(ls "$work"/*.apk)
  else
    apk=$source
  fi
  package=$(aapt2 dump packagename "$apk" 2> /dev/null || true)
  adb install -r "$apk"
  if [ -n "$package" ]; then
    adb shell pm grant "$package" android.permission.POST_NOTIFICATIONS || true
    adb shell monkey -p "$package" -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1
    echo "Started $package. Follow the steps in the README next to the database files."
  else
    echo "Installed. Start the app and follow the steps in the README next to the database files."
  fi
}

pull_database() {
  local package=$1 version=$2 target
  target=$assets/library-v$version.db
  adb root > /dev/null
  adb wait-for-device
  adb shell am force-stop "$package"
  # The data is in the write-ahead log until it is moved into the file.
  adb shell "sqlite3 /data/data/$package/databases/library.db 'PRAGMA wal_checkpoint(TRUNCATE);'" \
    > /dev/null
  mkdir -p "$assets"
  adb pull "/data/data/$package/databases/library.db" "$target" > /dev/null
  [ "$(sqlite3 "$target" 'PRAGMA user_version')" = "$version" ] || {
    echo "The file is not of database version $version." >&2
    exit 1
  }
  [ "$(sqlite3 "$target" 'PRAGMA integrity_check')" = ok ] || {
    echo "The integrity check of the file fails." >&2
    exit 1
  }
  [ "$(sqlite3 "$target" 'PRAGMA freelist_count')" = 0 ] || {
    echo "The file has free pages, which can hold data that was removed." >&2
    exit 1
  }
  # Only the made-up library may go into the repository: no account data, no other titles.
  local allowed titles
  allowed=$'Folder One\nFolder Two\nUpgrade One\nUpgrade Three\nUpgrade Two'
  titles=$(sqlite3 "$target" "SELECT json_extract(payload, '$.title') FROM tracks ORDER BY 1")
  if [ -n "$titles" ] && [ -n "$(comm -13 <(echo "$allowed") <(echo "$titles"))" ]; then
    echo "The file holds songs that are not made up:" >&2
    echo "$titles" >&2
    exit 1
  fi
  for table in cloud_cache pending_favorites pending_scrobbles download_files download_queue \
    repeat_releases; do
    if sqlite3 "$target" ".tables" | tr -s ' ' '\n' | grep -qx "$table" &&
      [ "$(sqlite3 "$target" "SELECT COUNT(*) FROM $table")" != 0 ]; then
      echo "The table $table is not empty." >&2
      exit 1
    fi
  done
  adb uninstall "$package" > /dev/null
  echo "Wrote $target ($(wc -c < "$target") bytes) and removed $package from the device."
}

case ${1:-} in
  songs) make_songs ;;
  install) install_release "${2:?usage: upgrade_database.sh install TAG_OR_APK}" ;;
  pull) pull_database "${2:?usage: upgrade_database.sh pull PACKAGE VERSION}" "${3:?version}" ;;
  *) sed -n '2,15p' "$0" | sed 's/^# \{0,1\}//' >&2; exit 2 ;;
esac
