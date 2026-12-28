import os
import pathlib
import re
import stat
import subprocess
import tempfile
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "settle_home_screen.sh"
WORKFLOWS = ROOT / ".github" / "workflows"
LAUNCHER = "com.google.android.apps.nexuslauncher"
HOME = f"{LAUNCHER}/.NexusLauncherActivity"
OWN_LIST = f"{LAUNCHER}/com.android.quickstep.RecentsActivity"
SETUP = "com.google.android.sdksetup/.DefaultActivity"
RESOLVE = "shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME"
STOP = f"shell am force-stop {LAUNCHER}"
START = "shell am start -W -a android.intent.action.MAIN -c android.intent.category.HOME"
# The words that a step of a job uses to run tests on an emulator.
RUNS_TESTS = re.compile(r"am instrument|run_device_tests\.sh|run_tests_with_adb\.py|monkey_run\.sh|connectedAndroidTest|connectedDebugAndroidTest")


def activity(name: str, closed: str = "") -> str:
    """A line of the list of activities. [closed] is the brace that Android 13 sets after the name."""
    return f"      * Hist  #0: ActivityRecord{{1d6a7c9 u0 {name}{closed} t8}}"


class SettleHomeScreen(unittest.TestCase):
    """The launcher is started again once the setup of the emulator is over, so that it never brings the home screen over a test by itself."""

    def run_script(self, own_list: bool = True, setup_answers: int = 0, home_comes: bool = True, own_list_stays: bool = False, closed: str = ""):
        """Runs the script with a fake adb. The home screen is the setup screen for the first [setup_answers] questions. [own_list] says whether the launcher
        has a screen of its own for the recent apps, [own_list_stays] whether it is still there after the new start, and [home_comes] whether the home screen
        of the launcher comes back. [closed] is the brace after the name of an activity."""
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            (root / "activities").write_text(activity(OWN_LIST if own_list else HOME, closed) + "\n", encoding="utf-8")
            after = [activity(HOME, closed)] if home_comes else []
            if own_list_stays:
                after.append(activity(OWN_LIST, closed))
            (root / "after").write_text("".join(line + "\n" for line in after), encoding="utf-8")
            adb = root / "adb"
            adb.write_text(f"""#!/usr/bin/env bash
cd "{root}"
echo "$*" >> calls.log
case "$*" in
  "{RESOLVE}")
    echo asked >> asked
    echo "priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=true"
    if [ "$(wc -l < asked)" -le {setup_answers} ]; then echo "{SETUP}"; else echo "{HOME}"; fi ;;
  "shell dumpsys activity activities") cat activities ;;
  "{STOP}") : > activities ;;
  "{START}") cp after activities ;;
esac
""", encoding="utf-8")
            adb.chmod(adb.stat().st_mode | stat.S_IEXEC)
            done = subprocess.run(["bash", str(SCRIPT)], capture_output=True, text=True, timeout=60,
                                  env={**os.environ, "PATH": f"{root}{os.pathsep}{os.environ['PATH']}", "HOME_ATTEMPTS": "4", "HOME_WAIT_SECONDS": "0"})
            calls = (root / "calls.log").read_text(encoding="utf-8").splitlines()
            return done.returncode, done.stdout, calls

    def test_a_launcher_with_a_list_of_its_own_is_started_again_and_the_list_is_gone(self):
        code, output, calls = self.run_script()
        self.assertEqual(0, code, output)
        self.assertLess(calls.index(STOP), calls.index(START))
        self.assertIn("It was started again, and the screen is gone.", output)

    def test_a_launcher_without_one_is_started_again_too_so_that_every_job_has_the_same_launcher(self):
        code, output, calls = self.run_script(own_list=False)
        self.assertEqual(0, code, output)
        self.assertLess(calls.index(STOP), calls.index(START))
        self.assertIn("The launcher was started again with its home screen.", output)

    def test_the_brace_that_android_13_sets_after_the_name_of_an_activity_is_read(self):
        code, output, _ = self.run_script(closed="}")
        self.assertEqual(0, code, output)
        self.assertIn("It was started again, and the screen is gone.", output)
        self.assertEqual(1, self.run_script(closed="}", own_list_stays=True)[0])

    def test_the_launcher_is_not_ended_while_the_setup_screen_is_the_home_screen(self):
        # A launcher that is started again in that moment would take itself for a second launcher once more.
        code, output, calls = self.run_script(setup_answers=2)
        self.assertEqual(0, code, output)
        self.assertEqual(3, calls[:calls.index(STOP)].count(RESOLVE))

    def test_a_setup_screen_that_stays_fails_the_run_and_is_named(self):
        code, output, calls = self.run_script(setup_answers=100)
        self.assertEqual(1, code)
        self.assertIn(f"::error::The home screen of the emulator is still {SETUP} after 4 tries", output)
        self.assertEqual(4, calls.count(RESOLVE))
        self.assertNotIn(STOP, calls)

    def test_a_list_of_its_own_that_stays_fails_the_run(self):
        code, output, _ = self.run_script(own_list_stays=True)
        self.assertEqual(1, code)
        self.assertIn("::error::The launcher did not come back with its home screen alone", output)
        self.assertIn(OWN_LIST, output)

    def test_a_home_screen_that_does_not_come_back_fails_the_run(self):
        code, output, _ = self.run_script(home_comes=False)
        self.assertEqual(1, code)
        self.assertIn("::error::The launcher did not come back with its home screen alone", output)


class EveryJobWithPhoneTests(unittest.TestCase):
    """Every job that runs tests on an emulator prepares it first. The preparation ends with the new start of the launcher, see scripts/test_prepare_emulator.py."""

    def test_the_tests_of_a_job_come_after_the_preparation_of_its_emulator(self):
        jobs = 0
        for path in sorted(WORKFLOWS.glob("*.yml")):
            for key, job in yaml.safe_load(path.read_text(encoding="utf-8"))["jobs"].items():
                for step in job.get("steps") or []:
                    text = f"{step.get('run', '')}\n{(step.get('with') or {}).get('script', '')}"
                    tests = RUNS_TESTS.search(text)
                    if tests is None:
                        continue
                    jobs += 1
                    prepared = text.find("scripts/prepare_emulator.sh")
                    self.assertTrue(0 <= prepared < tests.start(), f"{path.name}:{key} runs tests on an emulator that scripts/prepare_emulator.sh has not prepared")
        self.assertGreaterEqual(jobs, 7)


if __name__ == "__main__":
    unittest.main()
