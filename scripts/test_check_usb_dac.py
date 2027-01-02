import pathlib
import shutil
import subprocess
import unittest

import test_usb_dac
import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
TEST = ROOT / "app/src/androidTest/kotlin/io/github/yyan115/opentune/UsbDacPlaybackTest.kt"

# The run of the tests gives the results of RESULTS, one for each run, and notes its arguments.
RUNNER = """import os, pathlib, sys
calls = pathlib.Path(os.environ["CALLS"])
turn = calls.read_text().count("tests ")
with calls.open("a") as file:
    file.write(f"tests {' '.join(sys.argv[1:])} earlier={os.environ['EARLIER_FAILURE']}\\n")
pathlib.Path("app/build/outputs/androidTest-results").mkdir(parents=True, exist_ok=True)
sys.exit(int(os.environ["RESULTS"].split()[turn]))
"""


def text(path: pathlib.Path) -> str:
    return path.read_text(encoding="utf-8")


class Check(test_usb_dac.Run):
    """scripts/check_usb_dac.sh runs the tests with both answers and keeps the results of each."""

    def setUp(self):
        super().setUp()
        for name in ("check_usb_dac.sh", "emulator_alive.sh"):
            shutil.copy(ROOT / "scripts" / name, self.folder / "scripts")
        (self.folder / "scripts/run_tests_with_adb.py").write_text(RUNNER)
        (self.folder / "build-log").mkdir()
        (self.folder / "build-log/emulator-ready").touch()

    def check(self, **settings: str) -> tuple[subprocess.CompletedProcess, list[str]]:
        done, calls = self.run_script("check_usb_dac.sh", "built", **settings)
        return done, [line for line in calls if line.startswith("tests ")]

    def test_both_answers_are_tested_and_a_failure_of_the_first_does_not_hide_the_second(self):
        for results, code, earlier in (("0 0", 0, 0), ("1 0", 1, 1), ("0 1", 1, 0)):
            with self.subTest(results=results):
                done, tests = self.check(RESULTS=results)
                self.assertEqual(code, done.returncode, done.stdout + done.stderr)
                name = "class=io.github.yyan115.opentune.UsbDacPlaybackTest"
                self.assertEqual([f"tests {name} usbDac=refuses earlier=0", f"tests {name} usbDac=plays earlier={earlier}"], tests)
                self.assertTrue((self.folder / "usb-dac-results/plays/androidTest-results").is_dir())

    def test_an_answer_that_passed_before_the_device_was_lost_does_not_run_again(self):
        self.assertEqual(3, self.check(RESULTS="0 3")[0].returncode)
        done, tests = self.check(RESULTS="0", EMULATOR_ATTEMPT="2")
        self.assertEqual((0, 1), (done.returncode, len(tests)))
        self.assertIn("usbDac=plays", tests[0])

    def test_an_emulator_that_is_lost_before_the_tests_loses_its_marker(self):
        marker = self.folder / "build-log/emulator-ready"
        for lost in ("", "1"):
            self.assertEqual(1, self.check(RESULTS="0 0", DAC="", LOST=lost)[0].returncode)
            self.assertEqual(not lost, marker.exists())

    def test_the_test_knows_both_answers(self):
        self.assertIn('expected == "plays" || expected == "refuses"', text(TEST))


class Job(unittest.TestCase):
    """The job of the night that runs the tests with the USB DAC."""

    def test_it_runs_on_every_version_that_offers_bit_perfect_output_and_reaches_the_record_of_the_night(self):
        jobs = yaml.safe_load(text(ROOT / ".github/workflows/nightly.yml"))["jobs"]
        every = jobs["device"]["strategy"]["matrix"]["api"]
        self.assertEqual([api for api in every if float(api) >= 34], jobs["usb-dac"]["strategy"]["matrix"]["api"])
        for name in ("flaky-tests", "last-times", "budgets"):
            self.assertIn("usb-dac", jobs[name]["needs"])
        steps = jobs["usb-dac"]["steps"]
        record = next(step for step in steps if "record_tests.py" in step.get("run", ""))
        self.assertEqual("always()", record["if"])
        self.assertIn("usb-dac-results --android", record["run"])
        script = next(step for step in steps if step.get("uses") == "./.github/actions/run-on-emulator")["with"]["script"]
        # Android starts again for its sound module, so the preparation of the emulator comes after it.
        self.assertLess(script.index("usb_dac/install.sh"), script.index("prepare_emulator.sh"))


if __name__ == "__main__":
    unittest.main()
