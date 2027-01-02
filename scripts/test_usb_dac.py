import os
import pathlib
import re
import shutil
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
USB_DAC = ROOT / "scripts/usb_dac"

# An adb that writes down what it is asked for, one call on a line with what it gets to read, and answers as an emulator with the files and the DAC in place.
ADB = r"""#!/usr/bin/env bash
case "$*" in "shell sh"*) read="$(cat)" ;; *) read="" ;; esac
echo "$* $read" | tr '\n' ' ' >> "$CALLS"; echo >> "$CALLS"
case "$*" in
  "shell id -u") echo 0 ;;
  "shell echo alive") [ -n "${LOST-}" ] || echo alive ;;
  "shell getprop ro.boot.qemu") echo "${QEMU-1}" ;;
  "shell getprop ro.kernel.qemu") ;;
  "shell grep usb-dac /proc/mounts") echo "${LAID-usb-dac}" ;;
  "shell cat /vendor/etc/audio_policy_configuration.xml") printf '  <xi:include href="r_submix_audio_policy_configuration.xml"/>\n' ;;
  *"Software DAC"*) echo "${DAC-Software DAC}" ;;
  "shell date"*) echo 1000.5 ;;
  *"logcat -d -T 1000.5 "*"Audioserver started"*) echo "${NOTICED-started}" ;;
  "shell dumpsys"* | "shell getprop"*) echo 1 ;;
esac
"""


def text(path: pathlib.Path) -> str:
    return path.read_text(encoding="utf-8")


class Run(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = pathlib.Path(folder.name)
        shutil.copytree(USB_DAC, self.folder / "scripts/usb_dac")
        for name, script in (("adb", ADB), ("sleep", "#!/bin/sh\n")):
            (self.folder / name).write_text(script)
            (self.folder / name).chmod(0o755)
        for name in ("built/audio.usb.default.so", "built/software_dac"):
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
            self.assertIn(f"if [ {answer} = plays ] && [ $laid = 0 ]; then mount --bind", calls)
            self.assertIn(f"if [ {answer} = refuses ] && [ $laid != 0 ]; then umount -l", calls)

    def test_a_dac_that_android_does_not_take_fails(self):
        done, _ = self.install("plays", DAC="")
        self.assertEqual(1, done.returncode)
        self.assertIn("::error::The USB DAC as an output of Android did not come within 30 seconds.", done.stdout)

    def test_the_dac_is_plugged_in_after_android_noticed_the_restart_of_the_sound_service(self):
        _, calls = self.install("plays")
        order = [calls.index(part) for part in ("shell date", "setprop ctl.restart audioserver", "Audioserver started", "setsid ")]
        self.assertEqual(sorted(order), order)
        done, calls = self.install("plays", NOTICED="")
        self.assertEqual(1, done.returncode)
        self.assertNotIn("setsid ", calls)

    def test_it_changes_nothing_on_a_phone(self):
        done, calls = self.install("plays", QEMU="")
        self.assertEqual(1, done.returncode)
        self.assertIn("This is not an emulator.", done.stdout)
        self.assertEqual(["shell getprop ro.boot.qemu", "shell getprop ro.kernel.qemu"], [line.strip() for line in calls.splitlines()])

    def test_another_answer_is_refused_before_anything_changes(self):
        done, calls = self.install("maybe")
        self.assertEqual((2, ""), (done.returncode, calls))

    def test_every_list_of_names_that_is_built_is_laid_over_android(self):
        lists = re.findall(r"(?<=for list in ).*(?=; do)", text(USB_DAC / "build.sh"))[0].split()
        self.assertEqual(2, len(lists))
        for name in lists:
            self.assertIn(name, text(USB_DAC / "install.sh"))


if __name__ == "__main__":
    unittest.main()
