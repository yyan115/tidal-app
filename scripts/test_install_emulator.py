import hashlib
import os
import pathlib
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import time
import unittest
import xml.etree.ElementTree as ET
import zipfile

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
SCRIPTS = ROOT / "scripts"
IMAGE = "system-images;android-36;google_apis;x86_64"
# What gives the emulator of Android 10 a fast clock, see scripts/boot_emulator.sh.
FAST_CLOCK = "-qemu -append tsc=reliable -global x86_64-cpu.tsc-frequency=1000000000"


KINDS = 'xmlns:sys-img="http://schemas.android.com/sdk/android/repo/sys-img2/03" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"'


def package(path: str, url: str, checksum: str, revision: str = "7", channel: str = "channel-0", system: str = "") -> str:
    numbers = "".join(f"<{part}>{number}</{part}>" for part, number in zip(("major", "minor", "micro"), revision.split(".")))
    host = f"<host-os>{system.split()[0]}</host-os><host-arch>{system.split()[1]}</host-arch>" if system else ""
    return (f'<remotePackage path="{path}"><type-details xsi:type="sys-img:sysImgDetailsType"/><revision>{numbers}</revision><display-name>A package</display-name>'
            f'<uses-license ref="terms"/><channelRef ref="{channel}"/><archives><archive><complete><size>1</size>'
            f'<checksum type="sha1">{checksum}</checksum><url>{url}</url></complete>{host}</archive></archives></remotePackage>')


class InstallEmulator(unittest.TestCase):
    """The script takes the lists and the packages from a folder in place of the server of Google."""

    def setUp(self):
        self.root = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root, True)
        self.server, self.sdk = self.root / "server", self.root / "sdk"
        (self.server / "sys-img/google_apis").mkdir(parents=True)
        manager = self.sdk / "cmdline-tools/latest/bin/sdkmanager"
        manager.parent.mkdir(parents=True)
        manager.write_text(f'#!/usr/bin/env bash\necho "$*" >> "{self.root}/sdkmanager"\nexit "${{SDKMANAGER_RESULT:-0}}"\n')
        manager.chmod(0o755)
        self.emulator = self.archive("emulator.zip", {"emulator/emulator": ("the emulator", 0o755), "emulator/lib/real.so": ("a library", 0o644), "emulator/lib/link.so": ("real.so", None)})
        self.image = self.archive("sys-img/google_apis/image.zip", {"x86_64/system.img": ("the system", 0o644), "x86_64/data/empty.txt": ("", 0o644)})
        self.lists(emulator=package("emulator", "emulator.zip", self.emulator, "37.3.10", system="linux x64"), image=package(IMAGE, "image.zip", self.image))

    def archive(self, name: str, files: dict[str, tuple[str, int | None]]) -> str:
        """Writes an archive and returns its checksum. A file without rights is a link to its content."""
        with zipfile.ZipFile(self.server / name, "w") as archive:
            for path, (text, rights) in files.items():
                entry = zipfile.ZipInfo(path)
                entry.external_attr = ((stat.S_IFLNK | 0o777) if rights is None else (stat.S_IFREG | rights)) << 16
                archive.writestr(entry, text)
        return hashlib.sha1((self.server / name).read_bytes()).hexdigest()

    def lists(self, emulator: str, image: str) -> None:
        for name, packages in (("repository2-3.xml", emulator), ("sys-img/google_apis/sys-img2-3.xml", image)):
            (self.server / name).write_text(f'<?xml version="1.0"?><sys-img:sdk {KINDS}><license id="other">No</license><license id="terms">Terms &amp; more</license>{packages}</sys-img:sdk>')

    def run_script(self, *arguments: str, **env: str) -> subprocess.CompletedProcess:
        return subprocess.run([sys.executable, str(SCRIPTS / "install_emulator.py"), *(arguments or ("36",))], capture_output=True, text=True, timeout=60,
                              env={**os.environ, "ANDROID_HOME": str(self.sdk), "ANDROID_REPOSITORY": self.server.as_uri(), **env})

    def asked(self) -> list[str]:
        return (self.root / "sdkmanager").read_text().splitlines() if (self.root / "sdkmanager").exists() else []

    def test_the_emulator_and_the_image_are_where_sdkmanager_puts_them(self):
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertEqual("the system", (self.sdk / "system-images/android-36/google_apis/x86_64/system.img").read_text())
        self.assertTrue(os.access(self.sdk / "emulator/emulator", os.X_OK))
        self.assertFalse(os.access(self.sdk / "emulator/lib/real.so", os.X_OK))
        link = self.sdk / "emulator/lib/link.so"
        self.assertTrue(link.is_symlink())
        self.assertEqual("a library", link.read_text())
        self.assertEqual([], self.asked())
        # Nothing of the downloads stays.
        self.assertEqual([], [path.name for path in self.sdk.rglob(".download-*")])

    def test_a_file_with_blocks_of_zeros_is_the_same_file_and_takes_less_room(self):
        text = "start" + chr(0) * (5 << 20) + "middle" + chr(0) * (3 << 20)
        self.image = self.archive("sys-img/google_apis/image.zip", {"x86_64/system.img": (text, 0o644)})
        self.lists(emulator=package("emulator", "emulator.zip", self.emulator, "37.3.10", system="linux x64"), image=package(IMAGE, "image.zip", self.image))
        self.assertEqual(0, self.run_script().returncode)
        file = self.sdk / "system-images/android-36/google_apis/x86_64/system.img"
        self.assertEqual(text, file.read_text())
        self.assertEqual(len(text), file.stat().st_size)
        self.assertLess(file.stat().st_blocks * 512, 4 << 20)

    def test_a_file_outside_of_the_package_is_not_written(self):
        self.image = self.archive("sys-img/google_apis/image.zip", {"x86_64/system.img": ("the system", 0o644), "x86_64/../../../../outside.txt": ("no", 0o644)})
        self.lists(emulator=package("emulator", "emulator.zip", self.emulator, "37.3.10", system="linux x64"), image=package(IMAGE, "image.zip", self.image))
        done = self.run_script()
        self.assertIn("is outside of the folder", done.stdout)
        self.assertFalse([path for path in self.root.rglob("outside.txt")])
        self.assertEqual(["--install system-images;android-36;google_apis;x86_64 --channel=0"], self.asked())

    def test_the_tools_of_the_sdk_find_the_description_of_each_package(self):
        # avdmanager makes no device while the emulator or the image has no package.xml.
        self.run_script()
        for path, folder in (("emulator", "emulator"), (IMAGE, "system-images/android-36/google_apis/x86_64")):
            root = ET.parse(self.sdk / folder / "package.xml").getroot()
            self.assertEqual("{http://schemas.android.com/repository/android/common/02}repository", root.tag)
            self.assertEqual([("terms", "Terms & more")], [(terms.get("id"), terms.text) for terms in root.findall("license")])
            package = root.find("localPackage")
            self.assertEqual((path, "false"), (package.get("path"), package.get("obsolete")))
            self.assertEqual(["type-details", "revision", "display-name", "uses-license"], [part.tag for part in package])
            self.assertEqual("sys-img:sysImgDetailsType", package.find("type-details").get("{http://www.w3.org/2001/XMLSchema-instance}type"))
            self.assertIn('xmlns:sys-img="http://schemas.android.com/sdk/android/repo/sys-img2/03"', (self.sdk / folder / "package.xml").read_text())

    def test_the_newest_stable_package_for_this_computer_is_taken(self):
        nothing = "0" * 40
        self.lists(emulator=package("emulator", "dev.zip", nothing, "38.1.1", "channel-2", "linux x64") + package("emulator", "mac.zip", nothing, "37.3.11", system="macosx x64")
                   + package("emulator", "old.zip", nothing, "37.3.9", system="linux x64") + package("emulator", "arm.zip", nothing, "37.4.1", system="linux aarch64")
                   + package("emulator", "emulator.zip", self.emulator, "37.3.10", system="linux x64"),
                   image=package(IMAGE, "old.zip", nothing, "6") + package(IMAGE, "image.zip", self.image, "10") + package(IMAGE.replace("36", "36.1"), "other.zip", nothing, "11"))
        done = self.run_script()
        self.assertEqual([], self.asked(), done.stdout + done.stderr)
        self.assertTrue((self.sdk / "emulator/emulator").exists())

    def test_a_package_that_is_there_is_left_as_it_is(self):
        self.run_script()
        shutil.rmtree(self.server)
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertEqual([], self.asked())

    def test_a_package_that_does_not_match_its_checksum_or_is_not_listed_is_left_to_sdkmanager(self):
        self.lists(emulator=package("emulator", "emulator.zip", "0" * 40, "37.3.10", system="linux x64"), image=package(IMAGE, "image.zip", self.image))
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertEqual(["--install emulator --channel=0"], self.asked())
        self.assertRegex(done.stdout, r"::warning::emulator was not installed directly, so sdkmanager installs it: .*checksum")
        self.assertFalse((self.sdk / "emulator").exists())
        self.assertTrue((self.sdk / "system-images/android-36/google_apis/x86_64/system.img").exists())
        self.run_script("37.0")
        self.assertEqual("--install emulator system-images;android-37.0;google_apis;x86_64 --channel=0", self.asked()[-1])

    def test_the_result_of_sdkmanager_is_the_result_of_the_script(self):
        shutil.rmtree(self.server)
        self.assertEqual(3, self.run_script(SDKMANAGER_RESULT="3").returncode)

    def test_wrong_arguments_are_refused(self):
        for arguments in (("36", "29"), ("newest",), ("../36",)):
            self.assertEqual(2, self.run_script(*arguments).returncode, arguments)


class StartEmulator(unittest.TestCase):
    """The scripts run with stand-ins for avdmanager, for the emulator and for adb."""

    def setUp(self):
        self.root = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root, True)
        self.sdk = self.root / "sdk"
        shutil.copytree(SCRIPTS, self.root / "scripts", ignore=shutil.ignore_patterns("test_*", "__pycache__", "assets", "usb_dac"))
        calls = self.root / "calls"
        self.tool("cmdline-tools/latest/bin/avdmanager", f"""echo "avdmanager $*" >> "{calls}"
mkdir -p "$ANDROID_AVD_HOME/test.avd"; echo "hw.lcd.width=320" > "$ANDROID_AVD_HOME/test.avd/config.ini"; echo "target=android-0" > "$ANDROID_AVD_HOME/test.ini"
exit "${{AVDMANAGER_RESULT:-0}}" """)
        self.tool("emulator/emulator", f"""echo "emulator $*" >> "{calls}"; echo "words of the emulator"
[ "${{EMULATOR_ENDS:-}}" = "" ] || exit 1
touch "{self.root}/runs"; for _ in $(seq 100); do [ -f "{self.root}/ended" ] && exit 0; sleep 0.1; done""")
        self.tool("platform-tools/adb", f"""echo "adb $*" >> "{calls}"
case "$*" in
  *"getprop sys.boot_completed") [ -f "{self.root}/runs" ] && [ "${{NEVER_READY:-}}" = "" ] && echo 1 ;;
  *"getprop ro.build.version.sdk") echo "${{SDK:-}}" ;;
  *"emu kill") [ "${{STANDS_STILL:-}}" = "" ] || exec sleep 30; touch "{self.root}/ended" ;;
esac
exit 0""")
        self.env = {**os.environ, "ANDROID_HOME": str(self.sdk), "ANDROID_AVD_HOME": str(self.root / "avd"), "PATH": f"{self.sdk / 'platform-tools'}{os.pathsep}{os.environ['PATH']}"}

    def tool(self, name: str, body: str) -> None:
        path = self.sdk / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(f"#!/usr/bin/env bash\n{body}\n", encoding="utf-8")
        path.chmod(0o755)

    def run_script(self, *arguments: str, **env: str) -> subprocess.CompletedProcess:
        self.addCleanup((self.root / "ended").touch)
        return subprocess.run(["bash", *arguments], cwd=self.root, capture_output=True, text=True, timeout=60, env={**self.env, **env})

    def calls(self) -> list[str]:
        return (self.root / "calls").read_text().splitlines()

    def test_the_emulator_starts_without_window_sound_and_earlier_data_and_the_script_waits_for_android(self):
        done = self.run_script("scripts/boot_emulator.sh", "37.0", EMULATOR_CORES="4", EMULATOR_ATTEMPT="2")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        create = next(call for call in self.calls() if call.startswith("avdmanager"))
        self.assertEqual("avdmanager create avd --force --name test --package system-images;android-37.0;google_apis;x86_64", create)
        start = next(call for call in self.calls() if call.startswith("emulator"))
        for option in ("-avd test", "-port 5554", "-no-window", "-gpu swiftshader_indirect", "-feature -HostComposition", "-no-snapshot", "-noaudio", "-no-boot-anim", "-camera-back none"):
            self.assertIn(option, start)
        self.assertEqual(["hw.lcd.width=320", "hw.cpu.ncore=4", "hw.ramSize=2048M", "disk.dataPartition.size=6G"], (self.root / "avd/test.avd/config.ini").read_text().split())
        # The version that the tools of the runner cannot read is corrected before the start.
        self.assertEqual("target=android-37.0", (self.root / "avd/test.ini").read_text().strip())
        self.assertIn("words of the emulator", (self.root / "build-log/emulator-start-2.txt").read_text())
        for setting in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
            self.assertIn(f"adb shell settings put global {setting} 0", self.calls())

    def test_android_10_alone_starts_with_the_counter_of_the_processor_as_its_clock(self):
        for api in ("29", "30", "36", "37.0"):
            (self.root / "calls").unlink(missing_ok=True)
            self.assertEqual(0, self.run_script("scripts/boot_emulator.sh", api).returncode)
            start = next(call for call in self.calls() if call.startswith("emulator"))
            # Everything after -qemu goes to the machine, so these options are the last ones.
            self.assertEqual([FAST_CLOCK] if api == "29" else [], re.findall(r"-qemu.*$", start), api)

    def test_android_10_alone_keeps_its_window_animations_at_a_hundredth(self):
        for sdk, window in (("29", "0.01"), ("30", "0"), ("36", "0")):
            (self.root / "calls").unlink(missing_ok=True)
            self.assertEqual(0, self.run_script("scripts/set_animations.sh", SDK=sdk).returncode)
            expected = [f"window_animation_scale {window}", "transition_animation_scale 0", "animator_duration_scale 0"]
            self.assertEqual([f"adb shell settings put global {setting}" for setting in expected], self.calls()[1:], sdk)

    def test_the_device_gets_the_profile_that_is_asked_for(self):
        self.run_script("scripts/boot_emulator.sh", "36", "pixel_6")
        self.assertTrue(self.calls()[0].endswith("--device pixel_6"), self.calls()[0])

    def test_an_emulator_that_ends_or_does_not_come_up_fails_with_its_words(self):
        for env, words in (({"EMULATOR_ENDS": "1"}, "ended before Android had started"), ({"NEVER_READY": "1", "EMULATOR_BOOT_SECONDS": "2"}, "did not start on the emulator within 2 seconds")):
            done = self.run_script("scripts/boot_emulator.sh", "36", **env)
            self.assertEqual(1, done.returncode, env)
            self.assertIn(words, done.stdout)
            self.assertIn("words of the emulator", done.stdout)

    def test_a_device_that_is_not_made_fails_the_start(self):
        done = self.run_script("scripts/boot_emulator.sh", "36", AVDMANAGER_RESULT="1")
        self.assertEqual(1, done.returncode)
        self.assertFalse([call for call in self.calls() if call.startswith("emulator")])

    def run_commands(self, commands: str, **env: str) -> subprocess.CompletedProcess:
        (self.root / "scripts/install_emulator.py").write_text("#!/usr/bin/env python3\nimport sys\nprint('installs', sys.argv[1])\n")
        return self.run_script("scripts/run_on_emulator.sh", "36", "", COMMANDS=commands, **env)

    def test_the_commands_run_on_the_emulator_one_after_the_other(self):
        done = self.run_commands("echo first > order\n(sleep 20 && echo late >> order) > /dev/null 2>&1 < /dev/null &\nif [ 1 = 1 ]; then echo \"$EMULATOR_ATTEMPT\" >> order; fi", EMULATOR_ATTEMPT="7")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn("installs 36", done.stdout)
        self.assertEqual(["first", "7"], (self.root / "order").read_text().split())
        self.assertIn("[command] echo first", done.stdout + done.stderr)
        self.assertEqual("adb -s emulator-5554 emu kill", self.calls()[-1])

    def test_the_first_command_that_fails_ends_the_run_with_its_result(self):
        for commands in ("exit 5\ntouch later", "if [ 1 = 1 ]; then bash -c 'exit 5'; fi\ntouch later", "bash -c 'exit 5' | cat\ntouch later"):
            done = self.run_commands(commands)
            self.assertEqual(5, done.returncode, commands)
            self.assertFalse((self.root / "later").exists())
            self.assertEqual("adb -s emulator-5554 emu kill", self.calls()[-1])

    def test_an_emulator_that_stands_still_does_not_hold_the_job_at_its_end(self):
        began = time.monotonic()
        self.assertEqual(3, self.run_commands("exit 3", STANDS_STILL="1", EMULATOR_STOP_SECONDS="0.5").returncode)
        self.assertLess(time.monotonic() - began, 15)

    def test_no_command_runs_when_the_emulator_does_not_come_up(self):
        done = self.run_commands("touch later", EMULATOR_ENDS="1")
        self.assertEqual(1, done.returncode)
        self.assertFalse((self.root / "later").exists())


# What starts an emulator: the action of another project, the command of the emulator with the name of a device, and a device that Gradle manages.
STARTS = re.compile(r"android-emulator-runner@|(?<![\w-])-avd\s|emulator[\"']?\s+@\w|managedDevices")
# The emulator with a USB DAC is one of Android 16, because install.sh installs its audio module into nothing else.
NEVER_ANDROID_10 = {"scripts/usb_dac/start_emulator.sh"}


def slow_starts(name: str, text: str) -> list[str]:
    """The starts of an emulator in the file [name] that give Android 10 no fast clock. Without it, a read of the clock is 200 times as slow on most machines, and the
    device tests measure the emulator and not the app."""
    lines = [line for line in text.splitlines() if STARTS.search(line) and not line.lstrip().startswith("#")]
    if not lines or name in NEVER_ANDROID_10:
        return []
    if not name.endswith((".yml", ".yaml")):
        return [] if FAST_CLOCK in text and "managedDevices" not in text else lines
    file = yaml.safe_load(text)
    parts = file["jobs"].values() if "jobs" in file else [file["runs"]]
    steps = [step for part in parts for step in part.get("steps") or [] if "android-emulator-runner@" in str(step.get("uses"))]
    given = re.compile(r" \$\{\{ (inputs\.api-level|matrix\.api) == 29 && '" + re.escape(FAST_CLOCK) + r"' \|\| '' \}\}$")
    fast = [step for step in steps if given.search(str(step["with"].get("emulator-options")))]
    # A line of a workflow that starts an emulator in another way than with the action is a slow start too.
    return lines if len(fast) < len(lines) else []


class OneWayToAnEmulator(unittest.TestCase):
    def test_every_start_of_an_android_10_emulator_has_a_fast_clock(self):
        found = []
        for path in sorted([*(ROOT / ".github").rglob("*.y*ml"), *SCRIPTS.rglob("*"), *ROOT.glob("*.kts"), *ROOT.glob("*/*.kts")]):
            if not path.is_file() or path.suffix not in {".yml", ".yaml", ".sh", ".py", ".kts"} or path.name.startswith("test_"):
                continue
            text, name = path.read_text(encoding="utf-8"), path.relative_to(ROOT).as_posix()
            self.assertEqual([], slow_starts(name, text), f"{name} starts an emulator without the options that boot_emulator.sh gives to Android 10")
            if STARTS.search(text):
                found.append(name)
        self.assertEqual([".github/workflows/release.yml", "scripts/boot_emulator.sh", "scripts/usb_dac/start_emulator.sh"], found)
        self.assertIn("an emulator of Android 16", (SCRIPTS / "usb_dac/install.sh").read_text(encoding="utf-8"))

    def test_a_start_without_a_fast_clock_is_found(self):
        release = (ROOT / ".github/workflows/release.yml").read_text(encoding="utf-8")
        boot = (SCRIPTS / "boot_emulator.sh").read_text(encoding="utf-8")
        for name, text in (("release.yml", release.replace(FAST_CLOCK, "-qemu -append tsc=reliable")), ("release.yml", release.replace("matrix.api == 29", "matrix.api == 30")),
                           ("release.yml", re.sub(r"\n +emulator-options: .*", "", release)), ("boot_emulator.sh", boot.replace(FAST_CLOCK, "")),
                           ("check.yml", "jobs:\n  device:\n    steps:\n      - run: $ANDROID_HOME/emulator/emulator -avd test -no-window &"),
                           ("new.sh", '"$sdk/emulator/emulator" @test -no-window'), ("build.gradle.kts", 'testOptions { managedDevices { } }')):
            self.assertEqual(1, len(slow_starts(name, text)), f"{name}: {text[-100:]}")

    def test_every_emulator_of_the_checks_and_of_the_nightly_run_is_started_by_the_action(self):
        for path in [ROOT / ".github/workflows/check.yml", ROOT / ".github/workflows/nightly.yml", *(ROOT / ".github/actions").glob("*/action.yml")]:
            text = path.read_text(encoding="utf-8")
            used = re.findall(r"boot_emulator|run_on_emulator|install_emulator|emulator-runner@", text)
            self.assertEqual({"run_on_emulator"} if path.parent.name == "run-on-emulator" else set(), set(used), path.name)
        steps = yaml.safe_load((ROOT / ".github/actions/run-on-emulator/action.yml").read_text(encoding="utf-8"))["runs"]["steps"]
        starts = [step for step in steps if "run_on_emulator.sh" in step.get("run", "")]
        # Both starts run the same command, with the inputs in the environment and not in the text of the command.
        self.assertEqual(2, len(starts))
        for step in starts:
            self.assertEqual('scripts/run_on_emulator.sh "$API" "$PROFILE"', step["run"])
            self.assertFalse(re.search(r"\${{", step["run"]))


if __name__ == "__main__":
    unittest.main()
