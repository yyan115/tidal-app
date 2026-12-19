import os
import pathlib
import shutil
import stat
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).with_name("quiet_emulator_log.sh")
WORKFLOWS = pathlib.Path(__file__).resolve().parent.parent / ".github" / "workflows"


class QuietEmulatorLog(unittest.TestCase):
    """The script silences the apps of Google that flood the log of an emulator. A flood broke the connection of the Android 15 emulator and ended the run."""

    def run_script(self, level: str):
        """Runs the script with a fake adb that answers [level] as the log level of the keyboard."""
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            shutil.copy(SCRIPT, root / SCRIPT.name)
            adb = root / "adb"
            adb.write_text(f"""#!/usr/bin/env bash
echo "$*" >> calls.log
case "$*" in "shell getprop log.tag."*) echo "{level}" ;; esac
""", encoding="utf-8")
            adb.chmod(adb.stat().st_mode | stat.S_IEXEC)
            done = subprocess.run(["bash", SCRIPT.name], cwd=root, capture_output=True, text=True, env={**os.environ, "PATH": f"{root}:{os.environ['PATH']}"})
            return done.returncode, (root / "calls.log").read_text(encoding="utf-8")

    def test_the_keyboard_is_silenced_and_the_app_is_not(self):
        code, calls = self.run_script("S")
        self.assertEqual(0, code)
        self.assertIn("setprop log.tag.InputMethodEntryManager S;", calls)
        self.assertIn("setprop log.tag.GoogleInputMethodService S;", calls)
        # These lines are read when a test fails.
        for tag in ("TestRunner", "DebugLogOnFailure", "AndroidRuntime", "ActivityManager", "ScreenMatrix"):
            self.assertNotIn(f"log.tag.{tag} ", calls)

    def test_an_emulator_that_does_not_take_the_level_fails_the_run(self):
        self.assertNotEqual(0, self.run_script("")[0])

    def test_every_device_job_silences_them_before_the_log_is_read(self):
        for name in ("check.yml", "nightly.yml"):
            for job in (WORKFLOWS / name).read_text(encoding="utf-8").split("reactivecircus/android-emulator-runner@")[1:]:
                self.assertIn("scripts/quiet_emulator_log.sh", job, name)
                self.assertLess(job.index("scripts/quiet_emulator_log.sh"), job.index("adb logcat"), name)


if __name__ == "__main__":
    unittest.main()
