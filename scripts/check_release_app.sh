#!/usr/bin/env bash
# Uses the release app as a listener does, with the fake TIDAL of the device tests (ReleaseAppTest).
#
# The app is the one of the release build, with its code and its files unchanged. Only its signature differs, because the key of the listeners is not here. The tests
# drive it from outside: they read the screen as a screen reader does, and touch it. The fake TIDAL answers at the addresses of TIDAL (see scripts/release_app_network.sh), so
# the app needs no way in for a test.
#
# Usage: scripts/check_release_app.sh APP
# APP is the release app, signed with a key of the checks (scripts/sign_for_emulator.sh). The debug app and the test app are built before, with
# ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest. STANDIN_APK names the stand-in for other apps when it is built already. The emulator cannot be used for
# anything else afterwards: it trusts an authority of this run and reaches no server.
set -euo pipefail
cd "$(dirname "$0")/.."
app=${1:?usage: check_release_app.sh APP}
package=io.github.yyan115.opentune
standin=$package.standin
standin_apk="${STANDIN_APK:-build-log/standin.apk}"
[ -f "$standin_apk" ] || scripts/build_standin.sh "$standin_apk"

# When the emulator is lost before the tests start, its marker goes, and the job starts it again once. scripts/run_tests_with_adb.py finds a loss during the tests.
started=""
trap '[ "$?" = 0 ] || [ -n "$started" ] || scripts/emulator_alive.sh' EXIT
scripts/release_app_network.sh build-log/release-app

# The stand-in is the browser of the sign-in.
adb install -r "$standin_apk" > /dev/null
adb shell cmd role add-role-holder android.app.role.BROWSER "$standin"

adb uninstall "$package" > /dev/null 2>&1 || true
adb install "$app" > /dev/null
# An app with the parts for the tests is not the one that the listeners get.
if adb shell dumpsys package "$package" | grep -E "^ *(pkgFlags|flags)=" | grep -q DEBUGGABLE; then echo "::error::$app is a debug app."; exit 1; fi
[ -z "${PREPARE_ONLY:-}" ] || exit 0

started=1
python3 scripts/run_tests_with_adb.py class=$package.ReleaseAppTest releaseApp=true
