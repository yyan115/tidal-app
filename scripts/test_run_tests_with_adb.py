import os
import pathlib
import re
import shutil
import signal
import stat
import subprocess
import sys
import tempfile
import time
import unittest
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "run_tests_with_adb.py"
sys.path.insert(0, str(SCRIPT.parent))
import check_test_times  # noqa: E402
import failed_tests  # noqa: E402
import lost_emulators  # noqa: E402
import run_tests_with_adb  # noqa: E402

APP = "io.github.yyan115.opentune"
STARTED, PASSED, FAILED, IGNORED, ASSUMPTION = 1, 0, -2, -3, -4
STACK = "java.lang.AssertionError: expected:<1> but was:<2>\n\tat org.junit.Assert.fail(Assert.java:89)\n\tat io.github.yyan115.opentune.HomeTest.two(HomeTest.kt:7)"
THE_END = "INSTRUMENTATION_RESULT: stream=\n\nTime: 1.5\n\nOK (3 tests)\n\n\nINSTRUMENTATION_CODE: -1\n"
# What Android prints when the process of the app ends in the middle of the tests.
CRASHED = "INSTRUMENTATION_RESULT: shortMsg=java.lang.IllegalStateException\nINSTRUMENTATION_RESULT: longMsg=java.lang.IllegalStateException: planted\nINSTRUMENTATION_CODE: 0\n"


def state(name: str, code: int, number: int, of: int, stack: str = "") -> str:
    """The lines that the test runner prints for the start or the end of a test, in the form of Android."""
    test, method = name.split("#")
    lines = [f"class={APP}.{test}", f"current={number}", "id=AndroidJUnitRunner", f"numtests={of}"]
    lines += [f"stack={stack}"] if stack else []
    lines += [f"stream=\n{APP}.{test}:" if code == STARTED else "stream=.", f"test={method}"]
    return "".join(f"INSTRUMENTATION_STATUS: {line}\n" for line in lines) + f"INSTRUMENTATION_STATUS_CODE: {code}\n"


def tests(*results: tuple[str, int, str], of: int | None = None) -> str:
    """The output for tests that each start and end."""
    return "".join(state(name, STARTED, number, of or len(results)) + state(name, code, number, of or len(results), stack)
                   for number, (name, code, stack) in enumerate(results, 1))


THREE = tests(("HomeTest#one", PASSED, ""), ("HomeTest#two", PASSED, ""), ("QueueTest#three[8 songs]", PASSED, ""))

# A stand-in for adb. It writes down each call, answers what the script asks, and prints the prepared output for "am instrument". The file "loss" makes the connection
# break at the end of that output: with "gone" the device never answers again, and with "back" it answers at once. With the file "still" the tests say nothing more and
# the device does not answer. With the file "crashing" every look at the system interface finds another process, and the tests
# say nothing more. With the file "slow" the run takes a moment longer. Each line of the file "storage" holds the seconds that one write to the storage takes.
ADB = """#!/usr/bin/env bash
folder="$(cd "$(dirname "$0")/.." && pwd)"
echo "$*" >> "$folder/calls"
gone() { [ -f "$folder/ended" ] && [ "$(cat "$folder/loss" 2> /dev/null)" = gone ]; }
case "$*" in
  "shell cat") if [ -f "$folder/loss" ]; then until [ -f "$folder/ended" ]; do sleep 0.02; done; else cat > /dev/null; fi ;;
  "shell pidof com.android.systemui") if [ -f "$folder/crashing" ]; then date +%s%N; else echo 712; fi ;;
  "shell echo alive") if [ -f "$folder/still" ]; then sleep 30; fi; if gone; then echo "error: device offline"; exit 1; fi; echo alive ;;
  "shell cat /proc/stat") looks=$(($(cat "$folder/looks" 2> /dev/null || echo 0) + 1)); echo "$looks" > "$folder/looks"; sed -n "${looks}p" "$folder/stat" 2> /dev/null ;;
  "shell dd if=/dev/zero of=/data/local/tmp/written "*"conv=fsync") writes=$(($(cat "$folder/writes" 2> /dev/null || echo 0) + 1)); echo "$writes" > "$folder/writes"
    exec sleep "$(sed -n "${writes}p" "$folder/storage" 2> /dev/null | grep . || echo 0)" ;;
  "shell am wait-for-broadcast-idle") [ ! -f "$folder/busy" ] || exec sleep "$(cat "$folder/busy")" ;;
  "shell cat /proc/uptime") if gone || [ -f "$folder/still" ]; then echo "error: device offline"; exit 1; fi; echo "215.31 400.02" ;;
  get-state) if gone; then echo "error: device offline"; exit 1; fi; echo device ;;
  push*) cp "$2" "$folder/pushed" ;;
  get-serialno) if [ -f "$folder/gone" ]; then echo "error: no devices/emulators found" >&2; exit 1; fi; echo emulator-5554 ;;
  "shell getprop ro.build.version.sdk") cat "$folder/version" ;;
  "shell pm list packages") cat "$folder/packages" 2> /dev/null ;;
  "shell pm list instrumentation")
    echo "instrumentation:com.android.other.tests/androidx.test.runner.AndroidJUnitRunner (target=com.android.other)"
    echo "instrumentation:io.github.yyan115.opentune.debug.test/androidx.test.runner.AndroidJUnitRunner (target=io.github.yyan115.opentune.debug)" ;;
  install*) if [ -f "$folder/refused" ]; then cat "$folder/refused" >&2; exit 1; fi; echo Success ;;
  "shell am instrument"*) cat "$folder/output"; touch "$folder/ended"; [ ! -f "$folder/slow" ] || sleep 1.5; [ ! -f "$folder/still" ] && [ ! -f "$folder/crashing" ] || exec sleep 30; [ ! -f "$folder/hang" ] || { touch "$folder/hanging"; sleep 30; } ;;
  "shell ls "*) cat "$folder/pictures" 2> /dev/null ;;
  "shell wm size") echo "Physical size: 1080x2400" ;;
  "shell wm density") echo "Physical density: 420" ;;
  pull*) if [ -f "$folder/nopull" ]; then echo "adb: device offline"; exit 1; fi
    if [ -f "$folder/nopull-once" ]; then rm "$folder/nopull-once"; echo "adb: device offline"; exit 1; fi
    echo picture > "${@: -1}/home.png"; echo "1 file pulled" ;;
esac
"""


class WithAdb(unittest.TestCase):
    """A folder with the scripts, the two apps and the stand-in for adb."""

    def setUp(self):
        self.root = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root, True)
        for folder in ("scripts", "bin", "app/build/outputs/apk/debug", "app/build/outputs/apk/androidTest/debug", "logcat"):
            (self.root / folder).mkdir(parents=True)
        for name in (SCRIPT.name, "lost_emulators.py", "ask_again.py", "failed_tests.py", "run_device_tests.sh", "emulator_alive.sh"):
            shutil.copy(SCRIPT.with_name(name), self.root / "scripts")
        shutil.copy(ROOT / "app" / "device-tests.properties", self.root / "app")
        (self.root / "app/build/outputs/apk/debug/app-debug.apk").touch()
        (self.root / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk").touch()
        adb = self.root / "bin" / "adb"
        adb.write_text(ADB, encoding="utf-8")
        adb.chmod(adb.stat().st_mode | stat.S_IEXEC)
        (self.root / "version").write_text("36\n")
        self.env = {**os.environ, "PATH": f"{self.root / 'bin'}{os.pathsep}{os.environ['PATH']}", "LOSS_SECONDS": "0.5"}
        for name in ("EMULATOR_ATTEMPT", "GITHUB_STEP_SUMMARY", "EARLIER_FAILURE"):
            self.env.pop(name, None)
        self.results = self.root / "app/build/outputs/androidTest-results"

    def run_script(self, output: str = THREE + THE_END, *arguments: str) -> subprocess.CompletedProcess:
        (self.root / "output").write_text(output, encoding="utf-8")
        return subprocess.run([sys.executable, "scripts/run_tests_with_adb.py", *arguments], cwd=self.root, capture_output=True, text=True, env=self.env, timeout=60)

    def until(self, there):
        for _ in range(600):
            if there():
                return
            time.sleep(0.05)
        self.fail("What the test waits for did not come in 30 seconds.")

    def calls(self) -> list[str]:
        return (self.root / "calls").read_text(encoding="utf-8").splitlines() if (self.root / "calls").exists() else []

    def losses(self) -> list[dict]:
        return lost_emulators.read(self.root / lost_emulators.LOG)

    def cases(self) -> dict[str, ET.Element]:
        return {f"{case.get('classname')}#{case.get('name')}".removeprefix(f"{APP}."): case
                for path in self.results.rglob("*.xml") for case in ET.parse(path).getroot().iter("testcase")}


class RunTestsWithAdb(WithAdb):
    def test_a_run_that_passes_writes_each_test_with_its_time(self):
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertEqual(["HomeTest#one", "HomeTest#two", "QueueTest#three[8 songs]"], sorted(self.cases()))
        for case in self.cases().values():
            self.assertRegex(case.get("time"), r"^\d+\.\d{3}$")
            self.assertEqual([], list(case))
        self.assertIn("3 tests, 0 failed, 0 skipped", done.stdout)

    def test_a_run_ends_when_the_system_interface_crashes_again_and_again_and_names_the_reason(self):
        (self.root / "crashing").touch()
        self.env["INTERFACE_SECONDS"] = "0.05"
        began = time.monotonic()
        done = self.run_script(tests(("HomeTest#one", PASSED, ""), of=2) + state("HomeTest#two", STARTED, 2, 2))
        self.assertLess(time.monotonic() - began, 20)
        self.assertEqual(1, done.returncode)
        reason = "The system interface of Android crashes again and again, and 6 looks in a row found no process of it that stays."
        self.assertRegex(done.stdout, f"::error::.*{reason}")
        self.assertIn(reason, self.cases()["HomeTest#two"].find("failure").text)
        self.assertEqual([], list(self.cases()["HomeTest#one"]))

    def test_a_system_interface_that_stays_ends_no_run(self):
        (self.root / "slow").touch()
        self.env["INTERFACE_SECONDS"] = "0.05"
        self.assertEqual(0, self.run_script().returncode)
        self.assertGreater(sum("pidof com.android.systemui" in call for call in self.calls()), 6)

    def test_the_scripts_that_judge_the_results_read_them(self):
        self.run_script(tests(("HomeTest#one", PASSED, ""), ("HomeTest#two", FAILED, STACK)) + THE_END)
        self.assertEqual({f"{APP}.HomeTest#one", f"{APP}.HomeTest#two"}, set(check_test_times.read(self.results)))
        self.assertEqual({f"{APP}.HomeTest#two": STACK}, failed_tests.failures(self.results))

    def test_a_failed_test_fails_the_run_and_keeps_its_stack(self):
        done = self.run_script(tests(("HomeTest#one", PASSED, ""), ("HomeTest#two", FAILED, STACK), ("QueueTest#three", PASSED, "")) + THE_END)
        self.assertEqual(1, done.returncode)
        self.assertEqual(STACK, self.cases()["HomeTest#two"].find("failure").text)
        self.assertRegex(done.stdout, r"failed +\d+\.\d s  HomeTest#two")
        self.assertIn("3 tests, 1 failed, 0 skipped", done.stdout)
        self.assertIn("::error title=Failed device test::HomeTest#two: java.lang.AssertionError: expected:<1> but was:<2>\n", done.stdout)
        # The run itself came to its end, so nothing else is wrong.
        self.assertNotIn("::error::", done.stdout)

    def test_a_test_that_is_ignored_or_does_not_fit_the_device_is_skipped(self):
        done = self.run_script(tests(("HomeTest#one", IGNORED, ""), ("HomeTest#two", ASSUMPTION, "org.junit.AssumptionViolatedException: got: <false>")) + THE_END)
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertTrue(all(case.find("skipped") is not None and case.find("failure") is None for case in self.cases().values()))
        self.assertIn("2 tests, 0 failed, 2 skipped", done.stdout)

    def test_a_crash_fails_the_run_and_the_test_that_ran(self):
        done = self.run_script(tests(("HomeTest#one", PASSED, ""), of=3) + state("HomeTest#two", STARTED, 2, 3) + CRASHED)
        self.assertEqual(1, done.returncode)
        self.assertEqual({"HomeTest#one", "HomeTest#two"}, set(self.cases()))
        self.assertIn("The run of the tests ended during this test. Android says: java.lang.IllegalStateException", self.cases()["HomeTest#two"].find("failure").text)
        self.assertIn("::error::The run of the tests did not come to its end, and 2 of 3 tests have a result. Android says: java.lang.IllegalStateException", done.stdout)

    def test_a_crash_between_two_tests_fails_the_run(self):
        done = self.run_script(tests(("HomeTest#one", PASSED, ""), of=3) + CRASHED)
        self.assertEqual(1, done.returncode)
        self.assertEqual({"HomeTest#one"}, set(self.cases()))
        self.assertIn("1 of 3 tests have a result", done.stdout)

    def test_a_run_that_leaves_tests_out_or_has_none_fails(self):
        for output, words in ((tests(("HomeTest#one", PASSED, ""), of=2) + THE_END, "only 1 of 2 tests have a result"), (THE_END, "without a single test")):
            done = self.run_script(output)
            self.assertEqual(1, done.returncode, output)
            self.assertIn(words, done.stdout)

    def test_a_run_that_ends_without_a_word_of_android_on_a_device_that_is_there_fails_with_the_test_that_ran(self):
        self.env["EMULATOR_ATTEMPT"] = "1"
        done = self.run_script(tests(("HomeTest#one", PASSED, ""), of=3) + state("HomeTest#two", STARTED, 2, 3) + "Killed\n")
        self.assertEqual(1, done.returncode)
        self.assertIn("did not come to its end, and 2 of 3 tests have a result. Android says: Killed", done.stdout)
        self.assertIsNotNone(self.cases()["HomeTest#two"].find("failure"))
        self.assertEqual([], self.losses())

    def test_a_test_app_that_does_not_start_fails_the_run(self):
        done = self.run_script("INSTRUMENTATION_FAILED: io.github.yyan115.opentune.debug.test/androidx.test.runner.AndroidJUnitRunner\n")
        self.assertEqual(1, done.returncode)
        self.assertIn("INSTRUMENTATION_FAILED", done.stdout)
        self.assertEqual({}, self.cases())

    def test_the_arguments_of_every_run_and_those_of_the_call_reach_android(self):
        self.run_script(THREE + THE_END, "class=a.B,a.C", "words=it's one", "timeout_msec=9000000")
        call = next(call for call in self.calls() if call.startswith("shell am instrument"))
        self.assertTrue(call.startswith("shell am instrument -r -w "), call)
        self.assertTrue(call.endswith(" io.github.yyan115.opentune.debug.test/androidx.test.runner.AndroidJUnitRunner"), call)
        self.assertIn("-e listener io.github.yyan115.opentune.DebugLogOnFailure ", call)
        self.assertIn("-e class a.B,a.C ", call)
        self.assertIn("""-e words 'it'"'"'s one' """, call)
        self.assertEqual(["9000000"], re.findall(r"-e timeout_msec (\S+)", call))
        self.assertIn("-e additionalTestOutputDir /sdcard/Android/media/io.github.yyan115.opentune.debug/additional_test_output ", call)

    def test_the_apps_are_installed_before_the_tests_and_removed_before_and_after_them(self):
        (self.root / "packages").write_text("package:android\npackage:io.github.yyan115.opentune\npackage:io.github.yyan115.opentune.debug\npackage:io.github.yyan115.opentune.debug.test\n")
        self.run_script()
        order = [call.split(" -e ")[0] for call in self.calls() if call.startswith(("install", "uninstall", "shell am"))]
        removed = ["uninstall io.github.yyan115.opentune.debug", "uninstall io.github.yyan115.opentune.debug.test", "shell am clear-debug-app"]
        self.assertEqual([*removed, "install -t app/build/outputs/apk/debug/app-debug.apk", "install -t -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk",
                          "shell am set-debug-app io.github.yyan115.opentune.debug", "shell am wait-for-broadcast-idle", "shell am instrument -r -w", *removed], order)

    def test_the_app_is_marked_as_debugged_from_android_15_on(self):
        for version, marked in (("29", False), ("34", False), ("35", True), ("37", True)):
            (self.root / "calls").unlink(missing_ok=True)
            (self.root / "version").write_text(version)
            self.run_script()
            self.assertEqual(marked, any("set-debug-app" in call for call in self.calls()), version)

    def test_an_app_that_is_not_installed_stops_the_run_with_the_words_of_adb_and_no_result(self):
        # An earlier run in the same folder left its results, which are no results of this one.
        self.run_script()
        (self.root / "calls").unlink()
        (self.root / "refused").write_text("adb: device offline\n")
        done = self.run_script()
        self.assertEqual(1, done.returncode)
        self.assertIn("adb: device offline", done.stderr)
        self.assertEqual({}, self.cases())
        self.assertFalse([call for call in self.calls() if "am instrument" in call])

    def test_a_device_that_is_gone_stops_the_run(self):
        (self.root / "gone").touch()
        done = self.run_script()
        self.assertEqual(1, done.returncode)
        self.assertIn("no devices/emulators found", done.stderr)

    def test_apps_that_were_not_built_are_named(self):
        (self.root / "app/build/outputs/apk/debug/app-debug.apk").unlink()
        done = self.run_script()
        self.assertEqual(2, done.returncode)
        self.assertIn("app/build/outputs/apk/debug/app-debug.apk", done.stderr)
        self.assertEqual([], self.calls())

    def test_wrong_arguments_are_refused_before_anything_happens(self):
        for argument in ("--help", "HomeTest"):
            self.assertEqual(2, self.run_script(THREE, argument).returncode)
        self.assertEqual([], self.calls())

    def test_the_files_that_the_tests_wrote_are_fetched(self):
        (self.root / "pictures").write_text("home.png\n")
        self.run_script()
        self.assertTrue((self.root / "app/build/outputs/connected_android_test_additional_output/debugAndroidTest/connected/emulator-5554/home.png").exists())

    def test_the_tests_wait_until_android_has_read_its_storage(self):
        # What the media provider of each version writes, from the logs of the emulators.
        moment = "12-26 04:21:46.590  1820  2476 I MediaProvider: "
        for version, line in (("29", "End Intent { act=android.intent.action.MEDIA_MOUNTED dat=file:///storage/emulated/0 flg=0x5000010 cmp=com.android.providers.media/.MediaService }"),
                              ("34", "Scanned external_primary due to REASON_MOUNTED, found 19 items in 116ms, 5 inserts 0 updates 1 deletes"),
                              ("37.0", "Scanned external_primary due to REASON_MOUNTED, found 16 items in 66ms, 2 inserts 0 updates 0 deletes")):
            with self.subTest(version):
                (self.root / "calls").unlink(missing_ok=True)
                (self.root / "output").write_text(THREE + THE_END, encoding="utf-8")
                # The emulator before this one had read its storage. The job started another one, whose log is the newest.
                earlier, log = self.root / "logcat" / f"android-{version}-start-1.txt", self.root / "logcat" / f"android-{version}-start-2.txt"
                earlier.write_text(f"{moment}{line}\n")
                os.utime(earlier, (1, 1))
                log.write_text(f"{moment}Begin Intent {{ act=android.intent.action.MEDIA_MOUNTED }}\n{moment}Scanned internal due to REASON_MOUNTED, found 0 items in 4ms\n")
                started = subprocess.Popen([sys.executable, "scripts/run_tests_with_adb.py"], cwd=self.root, stdout=subprocess.PIPE, text=True, env=self.env)
                self.addCleanup(started.kill)
                self.until(lambda: any("pm list instrumentation" in call for call in self.calls()))
                time.sleep(1)
                self.assertFalse([call for call in self.calls() if "am instrument" in call])
                # The log grows while it is read, also in the middle of a line.
                with log.open("a") as more:
                    more.write(f"{moment}{line[:30]}")
                    more.flush()
                    time.sleep(0.5)
                    more.write(f"{line[30:]}\n")
                said = started.communicate(timeout=60)[0]
                self.assertEqual(0, started.returncode, said)
                self.assertIn("until Android had read its storage", said)
                self.assertTrue([call for call in self.calls() if "am instrument" in call])

    def test_the_wait_for_the_storage_has_a_limit_and_says_so(self):
        (self.root / "logcat" / "android-36-start-1.txt").write_text("12-26 04:21:46.590  1820  2476 I MediaProvider: Attached volume\n")
        self.env["STORAGE_SECONDS"] = "1"
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn("::warning::The log of the device does not say within 1 seconds that Android has read its storage.", done.stdout)

    def readings(self, *busy: int) -> None:
        """What /proc/stat says at each look, with the percent of the processors that the device used in the second before it."""
        used = rest = 1000
        lines = []
        for percent in (0, *busy):
            used, rest = used + 2 * percent, rest + 2 * (100 - percent)
            lines.append(f"cpu  {used} 0 40 {rest} 0 0 0 0 0 0\n")
        (self.root / "stat").write_text("".join(lines))

    def test_the_tests_wait_until_android_has_delivered_its_broadcasts(self):
        (self.root / "busy").write_text("2")
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertRegex(done.stdout, r"Waited \d+ seconds until Android had delivered its broadcasts\.")
        calls = self.calls()
        waited = next(number for number, call in enumerate(calls) if "wait-for-broadcast-idle" in call)
        self.assertLess(waited, next(number for number, call in enumerate(calls) if "am instrument" in call))

    def test_the_wait_for_the_broadcasts_has_a_limit_and_the_tests_run_then(self):
        (self.root / "busy").write_text("30")
        self.env["BROADCAST_SECONDS"] = "1"
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn("::warning::Android did not deliver its broadcasts within 1 seconds.", done.stdout)
        self.assertIn("3 tests, 0 failed, 0 skipped", done.stdout)

    def test_the_tests_wait_until_the_device_is_at_rest(self):
        self.readings(95, 20, 20, 60, 30, 10, 25, 90)
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        # Three looks in a row have to find rest, and the seventh is the third. The seconds hold what a slow computer adds.
        waited = re.search(r"The device came to rest after (\d+) seconds\.", done.stdout)
        self.assertIsNotNone(waited, done.stdout)
        self.assertGreaterEqual(int(waited.group(1)), 7)
        calls = self.calls()
        looks = [number for number, call in enumerate(calls) if "/proc/stat" in call]
        self.assertEqual(8, len(looks))
        self.assertLess(looks[-1], next(number for number, call in enumerate(calls) if "am instrument" in call))

    def test_the_wait_for_rest_has_a_limit_and_the_tests_run_then(self):
        self.readings(*[90] * 20)
        self.env["REST_SECONDS"] = "2"
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn("The device did not come to rest within 2 seconds after its start.", done.stdout)
        self.assertIn("3 tests, 0 failed, 0 skipped", done.stdout)

    def test_the_tests_wait_until_the_storage_takes_what_is_written(self):
        # The work of the device waits for its storage, so the processors have nothing to do.
        self.readings(*[2] * 8)
        (self.root / "storage").write_text("0\n3\n")
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        waited = re.search(r"Waited (\d+) seconds for the storage of the device, which took no write\.", done.stdout)
        self.assertIsNotNone(waited, done.stdout)
        self.assertGreaterEqual(int(waited.group(1)), 3)
        calls = self.calls()
        writes = [number for number, call in enumerate(calls) if "conv=fsync" in call]
        # The second look finds the storage that stands still, and three more in a row have to find one that takes a write at once.
        self.assertEqual(5, len(writes))
        self.assertLess(writes[-1], next(number for number, call in enumerate(calls) if "am instrument" in call))

    def test_the_wait_for_a_storage_that_takes_nothing_has_a_limit_and_the_tests_run_then(self):
        self.readings(*[2] * 8)
        (self.root / "storage").write_text("30\n")
        self.env["STORAGE_SECONDS"] = "1"
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn("::warning::The storage of the device took no write within 1 seconds.", done.stdout)
        self.assertIn("3 tests, 0 failed, 0 skipped", done.stdout)

    def test_the_time_of_a_storage_that_stands_still_is_none_of_the_time_for_rest(self):
        self.readings(*[2] * 8)
        (self.root / "storage").write_text("6\n")
        self.env["REST_SECONDS"] = "5"
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn("The device came to rest after", done.stdout)
        self.assertNotIn("did not come to rest", done.stdout)

    def test_a_device_that_gives_no_numbers_does_not_wait(self):
        done = self.run_script()
        self.assertNotIn("rest", done.stdout)
        self.assertEqual(1, len([call for call in self.calls() if "/proc/stat" in call]))

    def test_a_failed_test_gets_its_part_of_the_log_of_the_device(self):
        line = "12-22 19:08:43.542  3968  3983 I TestRunner: {}: {}(io.github.yyan115.opentune.HomeTest)\n"
        (self.root / "logcat" / "android-36-start-1.txt").write_text(
            "12-22 19:08:40.542  1820  2476 I MediaProvider: Scanned external_primary due to REASON_MOUNTED, found 17 items\n" + line.format("started", "one") + "of one\n" + line.format("finished", "one") + line.format("started", "two") + "of two\n" + line.format("finished", "two") + "after\n")
        self.run_script(tests(("HomeTest#one", PASSED, ""), ("HomeTest#two", FAILED, STACK)) + THE_END)
        logs = list(self.results.rglob("logcat-*.txt"))
        self.assertEqual(["logcat-io.github.yyan115.opentune.HomeTest-two.txt"], [path.name for path in logs])
        self.assertEqual(line.format("started", "two") + "of two\n" + line.format("finished", "two"), logs[0].read_text())

    def test_a_run_that_is_stopped_at_its_time_limit_keeps_its_results_and_names_the_test_that_ran(self):
        (self.root / "output").write_text(tests(("HomeTest#one", PASSED, ""), of=2) + state("HomeTest#two", STARTED, 2, 2), encoding="utf-8")
        (self.root / "hang").touch()
        process = subprocess.Popen([sys.executable, "scripts/run_tests_with_adb.py"], cwd=self.root, env=self.env, stdout=subprocess.PIPE, text=True, start_new_session=True)
        for _ in range(200):
            if (self.root / "hanging").exists():
                break
            time.sleep(0.05)
        time.sleep(0.5)
        os.killpg(process.pid, signal.SIGTERM)
        output, _ = process.communicate(timeout=20)
        self.assertNotEqual(0, process.returncode)
        self.assertIn("It was stopped at its time limit.", self.cases()["HomeTest#two"].find("failure").text)
        self.assertIsNone(self.cases()["HomeTest#one"].find("failure"))
        self.assertRegex(output, r"failed +\d+\.\d s  HomeTest#two")

    def test_a_message_with_characters_that_xml_does_not_know_is_written(self):
        note = chr(0x1F3B5)
        # A zero byte cannot be in the output of a program that a shell prints, so the text starts with another control character.
        self.run_script(tests(("HomeTest#two", FAILED, f"java.lang.AssertionError: {chr(1)} {chr(27)} <b> & {note}")) + THE_END)
        self.assertEqual(f"java.lang.AssertionError: ? ? <b> & {note}", self.cases()["HomeTest#two"].find("failure").text)


class LostEmulator(WithAdb):
    """A job whose emulator is lost in the middle of the tests starts it again once and runs the tests that have no result yet."""

    # The output of a run whose connection breaks while HomeTest#two runs.
    CUT = tests(("HomeTest#one", PASSED, ""), of=3) + state("HomeTest#two", STARTED, 2, 3)
    LEFT = tests(("HomeTest#two", PASSED, ""), ("QueueTest#three[8 songs]", PASSED, "")) + THE_END
    ALL = {"HomeTest#one", "HomeTest#two", "QueueTest#three[8 songs]"}

    def setUp(self):
        super().setUp()
        self.marker = self.root / "build-log" / "emulator-ready"
        self.marker.parent.mkdir()
        self.summary = self.root / "summary.md"
        self.env.update(GITHUB_STEP_SUMMARY=str(self.summary), API="36", GITHUB_RUN_ID="7")

    def start(self, attempt: int | str, output: str, *arguments: str, loss: str = "", script: tuple[str, ...] = (), **env: str) -> subprocess.CompletedProcess:
        """A start of the emulator with a run of the tests on it, as the action run-on-emulator does it. The script is the one of a part when it is given."""
        for name in ("ended", "loss"):
            (self.root / name).unlink(missing_ok=True)
        if loss:
            (self.root / "loss").write_text(loss)
        self.marker.touch()
        self.env.update(EMULATOR_ATTEMPT=str(attempt), **env)
        if not script:
            return self.run_script(output, *arguments)
        (self.root / "output").write_text(output, encoding="utf-8")
        return subprocess.run(["bash", *script], cwd=self.root, capture_output=True, text=True, env=self.env, timeout=60)

    def test_a_lost_emulator_is_no_failure_of_a_test_and_asks_for_a_new_start(self):
        for loss, words in (("gone", "adb says: error: device offline. The device did not answer again."), ("back", "and Android had been running for 215 s.")):
            with self.subTest(loss):
                self.summary.unlink(missing_ok=True)
                done = self.start(1, self.CUT, loss=loss)
                self.assertEqual(3, done.returncode, done.stdout + done.stderr)
                self.assertFalse(self.marker.exists())
                line = "The emulator was lost while HomeTest#two ran. 1 of 3 tests had a result. It is started again once and runs the other 2 tests."
                self.assertIn(f"::warning title=Lost emulator::{line}\n", done.stdout)
                self.assertEqual(f"### Lost emulator\n\n{line}\n\n", self.summary.read_text())
                self.assertIn(words, done.stdout)
                # The test that ran has no result, and it has not failed.
                self.assertEqual({"HomeTest#one"}, set(self.cases()))
                self.assertEqual([(f"{APP}.HomeTest#two", 3, "36", "7", loss == "back")],
                                 [(one["test"], one["announced"], one["android"], one["run"], one["back_after"] is not None) for one in self.losses()])

    def test_the_new_emulator_runs_the_tests_without_a_result_and_one_file_holds_every_test(self):
        self.start(1, self.CUT, "filter=a.Parts", loss="gone")
        done = self.start(2, self.LEFT, "filter=a.Parts")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        call = [call for call in self.calls() if call.startswith("shell am instrument")][-1]
        self.assertIn(f"-e filter a.Parts,{APP}.FinishedTests ", call)
        self.assertIn("-e finishedTests /data/local/tmp/finished-tests.txt ", call)
        self.assertEqual(f"{APP}.HomeTest#one\n", (self.root / "pushed").read_text())
        self.assertEqual(self.ALL, set(self.cases()))
        self.assertEqual(1, len(list(self.results.rglob("*.xml"))))
        self.assertTrue(all(case.find("failure") is None for case in self.cases().values()))
        self.assertIn("3 tests, 0 failed, 0 skipped", done.stdout)
        line = "The emulator was lost while HomeTest#two ran. 1 test had a result, and the others ran on a new one."
        self.assertIn(line, done.stdout)
        notes = [note.get("value") for note in ET.parse(next(self.results.rglob("*.xml"))).getroot().iter("property") if note.get("name") == "lost emulator"]
        self.assertEqual({line}, set(notes))
        self.assertTrue(self.marker.exists())

    def test_a_loss_between_two_tests_names_the_last_one_that_had_ended_on_this_emulator(self):
        done = self.start(1, tests(("HomeTest#one", PASSED, ""), of=3), loss="gone")
        self.assertIn("The emulator was lost after HomeTest#one had ended. 1 of 3 tests had a result.", done.stdout)
        done = self.start(2, "", loss="gone")
        self.assertEqual(3, done.returncode)
        self.assertIn("The emulator was lost again before the first test. 1 of 3 tests had a result.", done.stdout)
        self.assertEqual([None, None], [loss["test"] for loss in self.losses()])

    def test_a_line_that_the_loss_cuts_gives_no_test_a_result(self):
        end = state("HomeTest#two", PASSED, 2, 3)
        for cut in (end[:-1], end[:-2], end[:-2] + "error: device offline\n", end[:end.index("test=") + 7]):
            done = self.start(1, self.CUT + cut, loss="gone")
            self.assertEqual(3, done.returncode, done.stdout + done.stderr)
            self.assertEqual({"HomeTest#one"}, set(self.cases()), cut)

    def test_a_second_loss_fails_the_job(self):
        self.start(1, self.CUT, loss="gone")
        done = self.start(2, tests(("HomeTest#two", PASSED, ""), of=2) + state("QueueTest#three[8 songs]", STARTED, 2, 2), loss="gone")
        self.assertEqual(3, done.returncode)
        self.assertFalse(self.marker.exists())
        self.assertIn("::error title=Lost emulator::The emulator was lost again while QueueTest#three[8 songs] ran. 2 of 3 tests had a result. "
                      "The job starts an emulator again only once, so it fails.", done.stdout)
        self.assertEqual([f"{APP}.HomeTest#two", f"{APP}.QueueTest#three[8 songs]"], [loss["test"] for loss in self.losses()])
        self.assertEqual({"HomeTest#one", "HomeTest#two"}, set(self.cases()))

    def test_a_test_that_the_new_emulator_leaves_out_fails_the_job(self):
        self.start(1, self.CUT, loss="gone")
        done = self.start(2, tests(("HomeTest#two", PASSED, "")) + THE_END)
        self.assertEqual(1, done.returncode)
        self.assertIn("::error::2 tests had no result when the emulator was lost, and Android then announced 1.", done.stdout)

    def test_a_test_that_fails_on_the_new_emulator_fails_the_job(self):
        self.start(1, self.CUT, loss="gone")
        done = self.start(2, tests(("HomeTest#two", FAILED, STACK), ("QueueTest#three[8 songs]", PASSED, "")) + THE_END)
        self.assertEqual(1, done.returncode)
        self.assertEqual(self.ALL, set(self.cases()))
        self.assertTrue(self.marker.exists())

    def test_a_test_that_failed_before_the_loss_fails_the_job_without_a_new_start(self):
        output = tests(("HomeTest#one", FAILED, STACK), of=3) + state("HomeTest#two", STARTED, 2, 3)
        for output, env in ((output, {}), (self.CUT, {"EARLIER_FAILURE": "1"})):
            done = self.start(1, output, loss="gone", **env)
            self.assertEqual(1, done.returncode)
            self.assertTrue(self.marker.exists())
            self.assertIn("A test had failed before, so the job fails.", done.stdout)
            self.assertEqual(1, len(self.losses()))

    def test_a_crash_of_the_app_or_of_the_system_is_no_lost_emulator(self):
        for end in (CRASHED, "INSTRUMENTATION_ABORTED: System has crashed.\n"):
            # The connection breaks as well, but Android has said how the run ended.
            done = self.start(1, self.CUT + end, loss="back")
            self.assertEqual(1, done.returncode, end)
            self.assertTrue(self.marker.exists())
            self.assertIsNotNone(self.cases()["HomeTest#two"].find("failure"))
            self.assertEqual([], self.losses())

    def test_an_emulator_that_stands_still_is_lost(self):
        (self.root / "still").touch()
        began = time.monotonic()
        done = self.start(1, self.CUT, QUIET_SECONDS="0.2", ALIVE_SECONDS="0.2")
        self.assertLess(time.monotonic() - began, 20)
        self.assertEqual(3, done.returncode, done.stdout + done.stderr)
        self.assertIn("lost while HomeTest#two ran", done.stdout)

    def test_a_test_that_says_nothing_for_long_is_left_alone_while_the_device_answers(self):
        done = self.start(1, THREE + THE_END, QUIET_SECONDS="0.01")
        self.assertEqual(0, done.returncode, done.stdout)

    def test_an_emulator_that_is_lost_before_the_first_test_runs_all_tests_again(self):
        (self.root / "refused").write_text("adb: device offline\n")
        done = self.start(1, "")
        self.assertEqual(3, done.returncode)
        self.assertFalse(self.marker.exists())
        self.assertIn("The emulator was lost before the first test. No test had a result. It is started again once and runs all tests.", done.stdout)
        (self.root / "refused").unlink()
        done = self.start(2, THREE + THE_END)
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertFalse((self.root / "pushed").exists())

    def test_an_app_that_android_does_not_install_is_no_lost_emulator(self):
        (self.root / "refused").write_text("adb: failed to install app-debug.apk: Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE]\n")
        self.assertEqual(1, self.start(1, "").returncode)
        self.assertTrue(self.marker.exists())
        self.assertEqual([], self.losses())

    def test_a_device_that_is_lost_while_the_files_are_copied_fails_nothing(self):
        (self.root / "pictures").write_text("home.png\n")
        (self.root / "nopull").touch()
        done = self.start(1, THREE + THE_END)
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        line = "Every test has a result. Files that the tests wrote, such as pictures, are missing, because the emulator did not give them."
        self.assertIn(f"::warning title=Missing files::{line}\n", done.stdout)
        self.assertEqual(f"### Missing files\n\n{line}\n\n", self.summary.read_text())
        self.assertTrue(self.marker.exists())
        self.assertEqual(self.ALL, set(self.cases()))
        self.assertEqual([("the copy of the files", 3, 3)], [(one["test"], one["announced"], len(one["results"])) for one in self.losses()])

    def test_a_file_that_the_job_needs_and_that_is_lost_with_the_emulator_runs_all_tests_again(self):
        (self.root / "pictures").write_text("long-play.json\n")
        (self.root / "nopull").touch()
        done = self.start(1, THREE + THE_END, NEEDED_FILE="long-play.json")
        self.assertEqual(3, done.returncode, done.stdout + done.stderr)
        self.assertFalse(self.marker.exists())
        self.assertIn("::warning title=Lost emulator::The emulator was lost while the files of the tests were copied, and the job needs long-play.json.", done.stdout)
        self.assertEqual([("the copy of the files", None, [])], [(one["test"], one["announced"], one["results"]) for one in self.losses()])
        (self.root / "nopull").unlink()
        again = self.start(2, THREE + THE_END)
        self.assertEqual(0, again.returncode, again.stdout + again.stderr)
        self.assertEqual(2, sum(call.startswith("shell am instrument") for call in self.calls()))

    def test_a_needed_file_that_is_lost_with_the_second_emulator_fails_nothing_else(self):
        (self.root / "pictures").write_text("long-play.json\n")
        (self.root / "nopull").touch()
        done = self.start(2, THREE + THE_END, NEEDED_FILE="long-play.json")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertTrue(self.marker.exists())

    def test_a_failed_test_stays_failed_when_the_files_cannot_be_copied(self):
        (self.root / "pictures").write_text("home.png\n")
        (self.root / "nopull").touch()
        done = self.start(1, tests(("HomeTest#one", FAILED, STACK), ("HomeTest#two", PASSED, "")) + THE_END)
        self.assertEqual(1, done.returncode, done.stdout + done.stderr)
        self.assertTrue(self.marker.exists())

    def test_files_that_arrive_at_the_second_try_are_no_loss(self):
        (self.root / "pictures").write_text("home.png\n")
        (self.root / "nopull-once").touch()
        done = self.start(1, THREE + THE_END)
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertNotIn("Missing files", done.stdout)
        self.assertEqual([], self.losses())
        self.assertTrue((self.root / "app/build/outputs/connected_android_test_additional_output/debugAndroidTest/connected/emulator-5554/home.png").exists())

    def test_the_screen_after_the_last_test_is_written_down_before_the_files_are_copied(self):
        (self.root / "pictures").write_text("home.png\n")
        self.start(1, THREE + THE_END, SCREEN_AFTER="screen")
        self.assertEqual("1080x2400@420", (self.root / "screen").read_text())
        calls = self.calls()
        self.assertLess(calls.index("shell wm density"), next(number for number, call in enumerate(calls) if call.startswith("pull")))

    def test_a_loss_after_the_last_test_runs_no_test_again(self):
        self.start(1, THREE, loss="gone")
        done = self.start(2, "")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertEqual(1, sum(call.startswith("shell am instrument") for call in self.calls()))
        self.assertEqual(self.ALL, set(self.cases()))

    def test_repeated_tests_begin_again_from_their_first_run(self):
        twice = tests(("HomeTest#one", PASSED, ""), ("HomeTest#one", PASSED, ""), of=1)
        done = self.start(1, twice + state("HomeTest#one", STARTED, 1, 1), "repeatTests=a.A#one", loss="gone")
        self.assertIn("2 tests had a result. It is started again once and runs all tests.", done.stdout)
        self.assertEqual(0, self.start(2, twice + THE_END, "repeatTests=a.A#one").returncode)
        self.assertFalse((self.root / "pushed").exists())

    def test_another_run_of_the_tests_never_takes_the_results_of_the_lost_one(self):
        self.start(1, self.CUT, "class=a.A", loss="gone")
        self.assertEqual(0, self.start(2, THREE + THE_END, "class=a.B").returncode)
        self.assertFalse((self.root / "pushed").exists())
        # A first start begins without the record of an earlier job on the same computer.
        self.assertEqual(0, self.start(1, THREE + THE_END, "class=a.A").returncode)
        self.assertEqual([], self.losses())

    def test_outside_of_the_jobs_a_loss_fails_the_run(self):
        done = self.start("", self.CUT, loss="gone")
        self.assertEqual(1, done.returncode)
        self.assertTrue(self.marker.exists())
        self.assertIn("The emulator was lost while HomeTest#two ran. 1 of 3 tests had a result. The run fails.", done.stdout)

    def test_the_script_of_a_part_ends_with_every_test_of_the_part_after_a_loss(self):
        part, kept = ("scripts/run_device_tests.sh", "36", "8", "8"), self.root / "shard-results"
        done = self.start(1, self.CUT, loss="gone", script=part)
        self.assertEqual(3, done.returncode, done.stdout + done.stderr)
        self.assertEqual({f"{APP}.HomeTest#one"}, set(check_test_times.read(kept)))
        done = self.start(2, self.LEFT, script=part)
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertEqual({f"{APP}.{name}" for name in self.ALL}, set(check_test_times.read(kept)))


class Times(unittest.TestCase):
    def test_the_time_of_a_test_is_the_time_between_its_start_and_its_end(self):
        moments = iter([100.0, 107.5, 108.0, 108.25])
        run = run_tests_with_adb.Run(clock=lambda: next(moments))
        for line in (tests(("HomeTest#one", PASSED, ""), ("HomeTest#two", PASSED, "")) + THE_END).splitlines(keepends=True):
            run.read(line)
        self.assertEqual([7.5, 0.25], [case.seconds for case in run.cases])
        self.assertEqual("", run.fault())


class ArgumentsOfEveryRun(unittest.TestCase):
    """Every run of the device tests has the time limit of a test and the listener for the debug log, with Gradle and without it."""

    def test_the_file_holds_the_time_limit_and_the_listener(self):
        arguments = run_tests_with_adb.read_arguments(ROOT / run_tests_with_adb.ARGUMENTS)
        self.assertEqual({"timeout_msec": "240000", "listener": "io.github.yyan115.opentune.DebugLogOnFailure"}, arguments)
        listener = ROOT / "app/src/androidTest/kotlin" / (arguments["listener"].replace(".", "/") + ".kt")
        self.assertTrue(listener.exists())

    def test_gradle_reads_the_same_file_and_sets_no_other_argument(self):
        build = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('file("device-tests.properties")', build)
        self.assertEqual(1, build.count("testInstrumentationRunnerArguments"))


if __name__ == "__main__":
    unittest.main()
