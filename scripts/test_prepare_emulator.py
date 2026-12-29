import os
import pathlib
import shutil
import stat
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).with_name("prepare_emulator.sh")


class PrepareEmulator(unittest.TestCase):
    """The script restarts the system of an emulator that sets no memory limit for apps, and leaves the other emulators alone. Each of them ends the preparation
    with the new start of the launcher."""

    def run_script(self, limit: str, boots: str = "yes", device: str = "yes", settles: int = 0):
        """Runs the script with a fake adb. [limit] is the memory limit that it reports, and [boots] says whether the system starts again.
        [settles] is the result of the new start of the launcher."""
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            (root / "scripts").mkdir()
            for script in (SCRIPT, SCRIPT.with_name("set_animations.sh")):
                shutil.copy(script, root / "scripts" / script.name)
            settle = root / "scripts" / "settle_home_screen.sh"
            settle.write_text(f"#!/usr/bin/env bash\necho settled >> calls.log\nexit {settles}\n", encoding="utf-8")
            settle.chmod(settle.stat().st_mode | stat.S_IEXEC)
            adb = root / "adb"
            adb.write_text(f"""#!/usr/bin/env bash
echo "$*" >> calls.log
case "$*" in
  "shell getprop dalvik.vm.heapgrowthlimit") echo "{limit}" ;;
  "shell getprop sys.boot_completed") [ "{boots}" = yes ] && echo 1 || echo 0 ;;
  "shell pm path android") [ "{boots}" = yes ] || exit 1 ;;
  "wait-for-device") [ "{device}" = yes ] || sleep 60 ;;
esac
exit 0
""", encoding="utf-8")
            adb.chmod(adb.stat().st_mode | stat.S_IEXEC)
            done = subprocess.run(["bash", "scripts/prepare_emulator.sh"], cwd=root, capture_output=True, text=True,
                                  env={**os.environ, "PATH": f"{root}:{os.environ['PATH']}", "WAIT_SECONDS": "0", "WAIT_ATTEMPTS": "3", "WAIT_FOR_DEVICE_SECONDS": "1"},
                                  timeout=30)
            calls = (root / "calls.log").read_text(encoding="utf-8").splitlines()
            self.output = done.stdout
            return done.returncode, calls

    def test_an_emulator_with_a_limit_is_not_restarted(self):
        code, calls = self.run_script("192m")
        self.assertEqual(0, code)
        self.assertEqual(["logcat -G 16M", "shell getprop dalvik.vm.heapgrowthlimit", "settled"], calls)

    def test_an_emulator_without_a_limit_is_restarted_in_order(self):
        code, calls = self.run_script("")
        self.assertEqual(0, code)
        # The log of the first start goes while the system stands still, so what is in the log later belongs to the second one.
        order = [calls.index(call) for call in ("root", "shell stop", "logcat -b all -c", "shell start")]
        self.assertEqual(sorted(order), order)
        self.assertLess(calls.index("shell start"), calls.index("shell pm path android"))
        # The launcher gets its new start in the system that the tests run on.
        self.assertEqual("settled", calls[-1])

    def test_a_launcher_that_cannot_get_its_new_start_fails_the_preparation(self):
        for limit in ("192m", ""):
            with self.subTest(limit=limit):
                self.assertEqual(7, self.run_script(limit, settles=7)[0])

    def test_the_boot_flag_is_cleared_before_the_stop_so_that_the_wait_means_something(self):
        _, calls = self.run_script("")
        self.assertLess(calls.index("shell setprop sys.boot_completed 0"), calls.index("shell stop"))

    def test_the_animations_are_switched_off_again_after_the_restart(self):
        _, calls = self.run_script("")
        for setting in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
            self.assertIn(f"shell settings put global {setting} 0", calls)
            self.assertGreater(calls.index(f"shell settings put global {setting} 0"), calls.index("shell start"))

    def test_a_system_that_does_not_start_again_fails_the_run(self):
        code, calls = self.run_script("", boots="no")
        self.assertNotEqual(0, code)
        self.assertNotIn("shell settings put global window_animation_scale 0", calls)
        self.assertNotIn("settled", calls)

    def test_an_emulator_that_does_not_come_back_after_the_switch_to_root_fails_the_run_at_once(self):
        # This wait had no limit, and a job of the checks waited an hour in it.
        code, calls = self.run_script("", device="no")
        self.assertEqual(1, code)
        self.assertIn("did not come back within 1 seconds", self.output)
        self.assertNotIn("shell stop", calls)

    def test_the_wait_is_limited(self):
        _, calls = self.run_script("", boots="no")
        self.assertEqual(3, calls.count("shell getprop sys.boot_completed"))


if __name__ == "__main__":
    unittest.main()
