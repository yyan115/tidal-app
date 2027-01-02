import os
import pathlib
import re
import stat
import subprocess
import tempfile
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
TESTS = ROOT / "app/src/androidTest/kotlin/io/github/yyan115/opentune"
CHECK = ROOT / "scripts/check_release_app.sh"
NETWORK = ROOT / "scripts/release_app_network.sh"
STANDIN = ROOT / "scripts/watch_standin"
PACKAGE = "io.github.yyan115.opentune"

# An adb that writes down what it is asked for, one call on a line, and answers as an emulator that gives root.
ADB = r"""#!/usr/bin/env bash
echo "$*" | tr '\n' ' ' >> "$CALLS"; echo >> "$CALLS"
case "$*" in
  "shell getprop ro.boot.qemu") echo "${QEMU-1}" ;;
  "shell id -u") echo "${ROOT_ID-0}" ;;
  "shell echo alive") [ -n "${LOST-}" ] || echo alive ;;
  "shell dumpsys package "*) echo "    pkgFlags=[ ${FLAGS-HAS_CODE} ]" ;;
esac
"""


def text(path: pathlib.Path) -> str:
    return path.read_text(encoding="utf-8")


class Run(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = pathlib.Path(folder.name)
        adb = self.folder / "adb"
        adb.write_text(ADB)
        adb.chmod(adb.stat().st_mode | stat.S_IXUSR)
        self.calls = self.folder / "calls"
        self.calls.touch()
        for name in ("new.apk", "previous.apk", "standin.apk"):
            (self.folder / name).touch()

    def run_script(self, script: pathlib.Path, *arguments: str, **settings: str) -> subprocess.CompletedProcess:
        environment = {**os.environ, "PATH": f"{self.folder}:{os.environ['PATH']}", "CALLS": str(self.calls), "STANDIN_APK": str(self.folder / "standin.apk"), **settings}
        return subprocess.run(["bash", str(script), *arguments], capture_output=True, text=True, env=environment, timeout=60)


class Network(Run):
    """scripts/release_app_network.sh prepares an emulator, and nothing else."""

    def test_it_changes_nothing_on_a_phone(self):
        done = self.run_script(NETWORK, str(self.folder / "keys"), QEMU="")
        self.assertEqual(1, done.returncode)
        self.assertIn("This is not an emulator.", done.stdout)
        self.assertEqual(["shell getprop ro.boot.qemu", "shell getprop ro.kernel.qemu"], [line.strip() for line in text(self.calls).splitlines()])

    def test_it_ends_without_root_before_it_changes_anything(self):
        done = self.run_script(NETWORK, str(self.folder / "keys"), ROOT_ID="2000")
        self.assertEqual(1, done.returncode)
        self.assertIn("gives no root", done.stdout)
        self.assertNotIn("iptables", text(self.calls))
        self.assertFalse((self.folder / "keys").exists())

    def test_the_certificate_is_for_the_names_of_tidal_and_comes_from_the_authority_of_the_run(self):
        keys = self.folder / "keys"
        done = self.run_script(NETWORK, str(keys))
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        shown = subprocess.run(["openssl", "x509", "-inform", "DER", "-in", str(keys / "server.der"), "-noout", "-ext", "subjectAltName"], capture_output=True, text=True).stdout
        self.assertIn("DNS:tidal.com, DNS:*.tidal.com", shown)
        pem = subprocess.run(["openssl", "x509", "-inform", "DER", "-in", str(keys / "server.der")], capture_output=True, check=True).stdout
        (self.folder / "server.pem").write_bytes(pem)
        proof = subprocess.run(["openssl", "verify", "-CAfile", str(keys / "authority.pem"), str(self.folder / "server.pem")], capture_output=True, text=True)
        self.assertEqual(0, proof.returncode, proof.stderr)
        # The device gets the certificate and the key of the server, and never the key of the authority.
        pushed = [line for line in text(self.calls).splitlines() if line.startswith("push ")]
        self.assertEqual(2, len(pushed))
        self.assertNotIn("authority-key", "".join(pushed))

    def test_the_ports_and_the_address_are_those_that_the_fake_listens_on(self):
        script, fake = text(NETWORK), text(TESTS / "TidalOnTheNetwork.kt")
        secure, names = (re.search(rf"const val {name} = ([\d_]+)", fake).group(1).replace("_", "") for name in ("SECURE", "NAMES"))
        nowhere = re.search(r'const val NOWHERE = "([^"]+)"', fake).group(1)
        self.assertIn(f"-p udp --dport 53 -j REDIRECT --to-ports {names}\n", script)
        self.assertIn(f"-p tcp -d {nowhere} --dport 443 -j REDIRECT --to-ports {secure}\n", script)


class Check(Run):
    """scripts/check_release_app.sh installs the apps and starts the tests."""

    def prepare(self, **settings: str) -> subprocess.CompletedProcess:
        return self.run_script(CHECK, str(self.folder / "new.apk"), str(self.folder / "previous.apk"), PREPARE_ONLY="1", **settings)

    def test_the_release_app_is_installed_as_it_is_after_the_network_is_ready(self):
        done = self.prepare()
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        calls = text(self.calls).splitlines()
        installed = next(index for index, line in enumerate(calls) if line.strip() == f"install {self.folder}/new.apk")
        turned = next(index for index, line in enumerate(calls) if "iptables -w -t nat" in line)
        self.assertLess(turned, installed)

    def test_an_app_with_the_parts_for_the_tests_is_refused(self):
        done = self.prepare(FLAGS="HAS_CODE DEBUGGABLE")
        self.assertEqual(1, done.returncode)
        self.assertIn("is a debug app", done.stdout)

    def test_an_emulator_that_is_lost_before_the_tests_loses_its_marker(self):
        marker = self.folder / "emulator-ready"
        for lost in ("1", ""):
            with self.subTest(lost=lost):
                marker.touch()
                done = self.prepare(LOST=lost, FLAGS="DEBUGGABLE", EMULATOR_READY_FILE=str(marker))
                self.assertEqual(1, done.returncode, done.stdout + done.stderr)
                self.assertEqual(not lost, marker.exists())

    def test_both_apps_are_needed(self):
        self.assertNotEqual(0, self.run_script(CHECK, str(self.folder / "new.apk")).returncode)
        self.assertEqual("", text(self.calls))

    def test_the_tests_find_what_the_script_puts_on_the_device(self):
        script, rule = text(CHECK), text(TESTS / "ReleaseApp.kt")
        folder = re.search(r'const val FOLDER = "([^"]+)"', rule).group(1)
        self.assertIn(f"there={folder}\n", script)
        self.assertIn(f"there={folder}\n", text(NETWORK))
        tests = text(TESTS / "ReleaseAppTest.kt")
        for name in ("new.apk", "previous.apk"):
            self.assertIn(f"$there/{name}", script)
            self.assertIn("${ReleaseApp.FOLDER}/" + name, tests)
        self.assertRegex(script, r"run_tests_with_adb\.py class=\$package\.ReleaseAppTest releaseApp=true\n")
        self.assertIn('getString("releaseApp") == "true"', rule)

    def test_the_stand_in_sees_the_release_app_and_has_what_the_tests_ask_it_for(self):
        manifest, listener, ears = text(STANDIN / "AndroidManifest.xml"), text(STANDIN / "Listener.java"), text(TESTS / "Ears.kt")
        self.assertIn(f'<package android:name="{PACKAGE}" />', manifest)
        asked = set(re.findall(r'standIn\("(\w+)"\)', ears + text(TESTS / "ReleaseAppTest.kt")))
        self.assertLessEqual({"listen", "heard", "state", "widget"}, asked)
        for command in asked - {"state"}:
            self.assertIn(f'"{command}".equals(command)', listener)

    def test_the_tones_of_the_songs_are_among_those_that_the_stand_in_knows(self):
        songs, sound = text(TESTS / "ToneSongs.kt"), text(STANDIN / "Sound.java")
        number = lambda name: int(re.search(rf"const val {name} = ([\d_]+)", songs).group(1).replace("_", ""))  # noqa: E731
        low, high = ([int(part.replace("_", "")) for part in found] for found in re.findall(r"tone\(samples, ([\d_]+), ([\d_]+), ([\d_]+)\)", sound))
        known = range(low[0], low[1] + 1, low[2])
        self.assertLessEqual({500 + 100 * song for song in range(1, number("SONGS") + 1)} | {number("VIDEO_TONE")}, set(known))
        parts = {number("FIRST_PART_TONE") + number("PART_TONE_STEP") * part for part in range(number("PARTS"))}
        self.assertLessEqual(parts, set(range(high[0], high[1] + 1, high[2])))


class Job(unittest.TestCase):
    """The job of the night that uses the release app."""

    def jobs(self) -> dict:
        return yaml.safe_load(text(ROOT / ".github/workflows/nightly.yml"))["jobs"]

    def test_it_runs_on_the_oldest_and_the_newest_version_and_on_two_between(self):
        self.assertEqual([29, 33, 36, "37.0"], self.jobs()["release-app"]["strategy"]["matrix"]["api"])

    def test_both_apps_have_the_signature_of_one_key(self):
        build = str(self.jobs()["monkey-build"]["steps"])
        self.assertEqual(2, build.count("scripts/sign_for_emulator.sh"))
        script = next(step for step in self.jobs()["release-app"]["steps"] if step.get("uses") == "./.github/actions/run-on-emulator")["with"]["script"]
        self.assertIn("scripts/check_release_app.sh monkey-app/app-release.apk monkey-app/previous-release.apk", script)
        # The switch to root cuts the connection of the log.
        self.assertLess(script.index("adb root"), script.index("adb logcat"))

    def test_the_app_of_the_last_release_is_found_although_every_release_is_a_prerelease(self):
        step = next(step for step in self.jobs()["monkey-build"]["steps"] if "gh release download" in step.get("run", ""))
        lines = step["run"][step["run"].index("# The app that the listeners have now"):]
        with tempfile.TemporaryDirectory() as directory:
            folder = pathlib.Path(directory)
            (folder / "scripts").mkdir()
            (folder / "monkey-app").mkdir()
            (folder / "scripts" / "sign_for_emulator.sh").write_text('#!/usr/bin/env bash\ncp "$1" "$2"\n', encoding="utf-8")
            # gh as it is: without a tag it asks for the newest release that is no prerelease, and there is none.
            (folder / "gh").write_text("""#!/usr/bin/env bash
case "$1 $2 $3" in
  "release list "*) [[ "$*" == *--exclude-drafts* ]] && echo v9.8.7 || echo draft ;;
  "release download v9.8.7") mkdir previous-app; echo "the last release" > previous-app/OpenTune.apk ;;
  *) echo "release not found" >&2; exit 1 ;;
esac
""", encoding="utf-8")
            for name in ("gh", "scripts/sign_for_emulator.sh"):
                (folder / name).chmod(0o755)
            environment = {**os.environ, "PATH": f"{folder}:{os.environ['PATH']}", "GITHUB_REPOSITORY": "a/b", "RUNNER_TEMP": directory}
            done = subprocess.run(["bash", "-e", "-c", lines], cwd=folder, capture_output=True, text=True, env=environment, timeout=60)
            self.assertEqual(0, done.returncode, done.stdout + done.stderr)
            self.assertEqual("the last release\n", text(folder / "monkey-app" / "previous-release.apk"))

    def test_a_result_reaches_the_record_of_the_night_and_every_job_that_judges_the_night_waits_for_it(self):
        jobs = self.jobs()
        for name in ("flaky-tests", "last-times", "budgets"):
            self.assertIn("release-app", jobs[name]["needs"])
        record = next(step for step in jobs["release-app"]["steps"] if "record_tests.py" in step.get("run", ""))
        self.assertEqual("always()", record["if"])


if __name__ == "__main__":
    unittest.main()
