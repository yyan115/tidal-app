"""The checks from outside the app take the marker of the ready emulator back when the emulator is lost in them, and only when nothing had failed before."""
import json
import os
import pathlib
import shutil
import stat
import subprocess
import tempfile
import unittest

SCRIPTS = pathlib.Path(__file__).resolve().parent
PACKAGE = "io.github.yyan115.opentune.debug"
# A stand-in for adb. It answers what the setup of the checks asks, and fails every call once the file "lost" is there, which the call "shell lose" makes.
ADB = f"""#!/usr/bin/env bash
folder="$(cd "$(dirname "$0")/.." && pwd)"
[ ! -f "$folder/lost" ] || {{ echo "error: device offline" >&2; exit 1; }}
case "$*" in
  "shell lose") touch "$folder/lost" ;;
  "shell getprop ro.boot.qemu") echo 1 ;;
  "shell echo alive") echo alive ;;
  "shell id -u") cat "$folder/user" 2> /dev/null || echo 2000 ;;
  logcat*) echo "a line of the log" ;;
  *"--es command seed") echo 'Broadcast completed: result=0, data="seeded 3"' ;;
  *"--es command state"*) echo 'Broadcast completed: result=0, data="{PACKAGE}|playing|Outside Song 1"' ;;
esac
"""


class LostDuringTheChecks(unittest.TestCase):
    def setUp(self):
        self.root = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root, True)
        for folder in ("scripts", "bin", "app/build/outputs/apk/debug", "build-log"):
            (self.root / folder).mkdir(parents=True)
        for name in ("outside_app.sh", "lost_emulators.py", "ask_again.py", "emulator_alive.sh"):
            shutil.copy(SCRIPTS / name, self.root / "scripts")
        (self.root / "app/build/outputs/apk/debug/app-debug.apk").touch()
        (self.root / "standin.apk").touch()
        adb = self.root / "bin" / "adb"
        adb.write_text(ADB, encoding="utf-8")
        adb.chmod(adb.stat().st_mode | stat.S_IEXEC)
        self.marker = self.root / "build-log" / "emulator-ready"

    def check(self, steps: str, **env: str) -> subprocess.CompletedProcess:
        """A script like check_outside_events.sh, whose checks are the given lines."""
        script = self.root / "scripts" / "check.sh"
        script.write_text(f'#!/usr/bin/env bash\nset -u\ncd "$(dirname "$0")/.." || exit 1\nsource scripts/outside_app.sh\n{steps}\nexit "$failed"\n')
        script.chmod(0o755)
        (self.root / "lost").unlink(missing_ok=True)
        self.marker.touch()
        given = {**{name: value for name, value in os.environ.items() if name != "EARLIER_FAILURE"}, "PATH": f"{self.root / 'bin'}{os.pathsep}{os.environ['PATH']}", "STANDIN_APK": str(self.root / "standin.apk"), "ALIVE_SECONDS": "5", **env}
        return subprocess.run(["bash", "scripts/check.sh"], cwd=self.root, capture_output=True, text=True, env=given, timeout=60)

    def losses(self) -> list[str]:
        path = self.root / "build-log" / "lost-emulators.json"
        return [loss["test"] for loss in json.loads(path.read_text())] if path.exists() else []

    def test_a_check_on_a_lost_emulator_takes_the_marker_back_and_writes_the_loss_down(self):
        done = self.check('adb shell lose\nfail "Pause from a watch app"\necho "not reached"')
        self.assertNotEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertFalse(self.marker.exists(), done.stdout + done.stderr)
        self.assertNotIn("not reached", done.stdout)
        self.assertIn("::warning title=Lost emulator::The emulator was lost during check.sh.", done.stdout)
        self.assertEqual(["check.sh"], self.losses())

    def test_a_script_that_is_ended_on_a_lost_emulator_takes_the_marker_back(self):
        done = self.check('adb shell lose\nkill -TERM $$\nsleep 1')
        self.assertEqual(143, done.returncode, done.stdout + done.stderr)
        self.assertFalse(self.marker.exists())

    def test_a_failed_check_or_test_before_the_loss_keeps_the_marker(self):
        for steps, env in (('fail "One"\nadb shell lose\nfail "Two"', {}), ('adb shell lose\nfail "Two"', {"EARLIER_FAILURE": "1"})):
            with self.subTest(steps):
                done = self.check(steps, **env)
                self.assertEqual(1, done.returncode, done.stdout + done.stderr)
                self.assertTrue(self.marker.exists())
                self.assertEqual([], self.losses())

    def test_a_failed_check_on_an_emulator_that_answers_keeps_the_marker(self):
        done = self.check('fail "One"')
        self.assertEqual(1, done.returncode, done.stdout + done.stderr)
        self.assertTrue(self.marker.exists())
        self.assertIn("FAIL  One", done.stdout)
        self.assertIn("::error title=Failed check from outside::check.sh: One\n", done.stdout)

    def test_an_emulator_without_root_fails_the_checks_that_need_it(self):
        done = self.check('to_root || exit 1')
        self.assertEqual(1, done.returncode, done.stdout + done.stderr)
        self.assertIn("FAIL  The emulator gave no root, and adb shell runs as user 2000", done.stdout)

    def test_a_second_log_of_the_emulator_is_written_after_the_switch_to_root(self):
        (self.root / "logcat").mkdir()
        (self.root / "user").write_text("0\n")
        done = self.check('to_root\nsleep 1', EMULATOR_ATTEMPT="2")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertEqual("a line of the log\n", (self.root / "logcat" / "check-start-2.txt").read_text())

    def test_no_check_from_outside_leaves_itself_out(self):
        for script in ("check_outside_events.sh", "check_first_press.sh"):
            self.assertNotIn("SKIP", (SCRIPTS / script).read_text(encoding="utf-8"), script)


if __name__ == "__main__":
    unittest.main()
