import os
import pathlib
import re
import shutil
import subprocess
import tempfile
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
USB_DAC = ROOT / "scripts/usb_dac"
TEST = ROOT / "app/src/androidTest/kotlin/io/github/yyan115/opentune/UsbDacPlaybackTest.kt"

# An adb that writes down what it is asked for, one call on a line with what it gets to read, and answers as an emulator with the files and the DAC in place.
ADB = r"""#!/usr/bin/env bash
case "$*" in "shell sh"*) read="$(cat)" ;; *) read="" ;; esac
echo "$* $read" | tr '\n' ' ' >> "$CALLS"; echo >> "$CALLS"
case "$*" in
  "shell id -u") echo 0 ;;
  "shell echo alive") [ -n "${LOST-}" ] || echo alive ;;
  "shell grep usb-dac /proc/mounts") echo "${LAID-usb-dac}" ;;
  "shell cat /vendor/etc/audio_policy_configuration.xml") printf '  <xi:include href="r_submix_audio_policy_configuration.xml"/>\n' ;;
  *"Software DAC"*) echo "${DAC-Software DAC}" ;;
  "shell dumpsys"* | "shell getprop"*) echo 1 ;;
esac
"""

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


class Run(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = pathlib.Path(folder.name)
        shutil.copytree(USB_DAC, self.folder / "scripts/usb_dac")
        for name in ("check_usb_dac.sh", "emulator_alive.sh"):
            shutil.copy(ROOT / "scripts" / name, self.folder / "scripts")
        (self.folder / "scripts/run_tests_with_adb.py").write_text(RUNNER)
        for name, script in (("adb", ADB), ("sleep", "#!/bin/sh\n")):
            (self.folder / name).write_text(script)
            (self.folder / name).chmod(0o755)
        for name in ("built/audio.usb.default.so", "built/software_dac", "build-log/emulator-ready"):
            (self.folder / name).parent.mkdir(exist_ok=True)
            (self.folder / name).touch()
        self.calls = self.folder / "calls"

    def run_script(self, script: str, *arguments: str, **settings: str) -> tuple[subprocess.CompletedProcess, list[str]]:
        self.calls.write_text("")
        environment = {**os.environ, "PATH": f"{self.folder}:{os.environ['PATH']}", "CALLS": str(self.calls), "EMULATOR_ATTEMPT": "1", **settings}
        done = subprocess.run(["bash", f"scripts/{script}", *arguments], capture_output=True, text=True, env=environment, cwd=self.folder, timeout=60)
        return done, text(self.calls).splitlines()


class Install(Run):
    """scripts/usb_dac/install.sh lays the files over Android once, and gives the DAC the answer that is asked for."""

    def install(self, answer: str, **settings: str) -> tuple[subprocess.CompletedProcess, str]:
        done, calls = self.run_script("usb_dac/install.sh", "built", answer, **settings)
        return done, "\n".join(calls)

    def test_the_first_call_starts_android_again_and_a_later_one_only_its_sound_service(self):
        for laid, again in (("", True), ("usb-dac", False)):
            with self.subTest(laid=laid):
                done, calls = self.install("plays", LAID=laid)
                self.assertEqual(0, done.returncode, done.stdout + done.stderr)
                self.assertEqual(again, "setprop sys.boot_completed 0" in calls)
                self.assertIn("setprop ctl.restart audioserver", calls)

    def test_android_knows_the_name_of_bit_perfect_output_only_when_the_dac_plays(self):
        for answer in ("plays", "refuses"):
            _, calls = self.install(answer)
            self.assertIn(f"if [ {answer} = plays ]; then mount --bind", calls)
            self.assertLess(calls.index("umount"), calls.index("mount --bind"))

    def test_a_dac_that_android_does_not_take_fails(self):
        done, _ = self.install("plays", DAC="")
        self.assertEqual(1, done.returncode)
        self.assertIn("::error::The USB DAC as an output of Android did not come within 30 seconds.", done.stdout)

    def test_another_answer_is_refused_before_anything_changes(self):
        done, calls = self.install("maybe")
        self.assertEqual((2, ""), (done.returncode, calls))

    def test_every_list_of_names_that_is_built_is_laid_over_android(self):
        lists = re.findall(r"(?<=for list in ).*(?=; do)", text(USB_DAC / "build.sh"))[0].split()
        self.assertEqual(2, len(lists))
        for name in lists:
            self.assertIn(name, text(USB_DAC / "install.sh"))


class Check(Run):
    """scripts/check_usb_dac.sh runs the tests with both answers and keeps the results of each."""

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
