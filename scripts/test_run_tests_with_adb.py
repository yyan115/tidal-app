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

# A stand-in for adb. It writes down each call, answers what the script asks, and prints the prepared output for "am instrument".
ADB = """#!/usr/bin/env bash
folder="$(cd "$(dirname "$0")/.." && pwd)"
echo "$*" >> "$folder/calls"
case "$*" in
  get-serialno) if [ -f "$folder/gone" ]; then echo "error: no devices/emulators found" >&2; exit 1; fi; echo emulator-5554 ;;
  "shell getprop ro.build.version.sdk") cat "$folder/version" ;;
  "shell pm list packages") cat "$folder/packages" 2> /dev/null ;;
  "shell pm list instrumentation")
    echo "instrumentation:com.android.other.tests/androidx.test.runner.AndroidJUnitRunner (target=com.android.other)"
    echo "instrumentation:io.github.yyan115.opentune.debug.test/androidx.test.runner.AndroidJUnitRunner (target=io.github.yyan115.opentune.debug)" ;;
  install*) if [ -f "$folder/refused" ]; then cat "$folder/refused" >&2; exit 1; fi; echo Success ;;
  "shell am instrument"*) cat "$folder/output"; [ ! -f "$folder/hang" ] || { touch "$folder/hanging"; sleep 30; } ;;
  "shell ls "*) cat "$folder/pictures" 2> /dev/null ;;
  pull*) echo picture > "${@: -1}/home.png"; echo "1 file pulled" ;;
esac
"""


class RunTestsWithAdb(unittest.TestCase):
    def setUp(self):
        self.root = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root, True)
        for folder in ("scripts", "bin", "app/build/outputs/apk/debug", "app/build/outputs/apk/androidTest/debug", "logcat"):
            (self.root / folder).mkdir(parents=True)
        shutil.copy(SCRIPT, self.root / "scripts")
        shutil.copy(ROOT / "app" / "device-tests.properties", self.root / "app")
        (self.root / "app/build/outputs/apk/debug/app-debug.apk").touch()
        (self.root / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk").touch()
        adb = self.root / "bin" / "adb"
        adb.write_text(ADB, encoding="utf-8")
        adb.chmod(adb.stat().st_mode | stat.S_IEXEC)
        (self.root / "version").write_text("36\n")
        self.env = {**os.environ, "PATH": f"{self.root / 'bin'}{os.pathsep}{os.environ['PATH']}"}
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

    def cases(self) -> dict[str, ET.Element]:
        return {f"{case.get('classname')}#{case.get('name')}".removeprefix(f"{APP}."): case
                for path in self.results.rglob("*.xml") for case in ET.parse(path).getroot().iter("testcase")}

    def test_a_run_that_passes_writes_each_test_with_its_time(self):
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertEqual(["HomeTest#one", "HomeTest#two", "QueueTest#three[8 songs]"], sorted(self.cases()))
        for case in self.cases().values():
            self.assertRegex(case.get("time"), r"^\d+\.\d{3}$")
            self.assertEqual([], list(case))
        self.assertIn("3 tests, 0 failed, 0 skipped", done.stdout)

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

    def test_a_connection_that_breaks_fails_the_run_with_the_words_of_adb(self):
        done = self.run_script(tests(("HomeTest#one", PASSED, ""), of=3) + state("HomeTest#two", STARTED, 2, 3) + "error: device offline\n")
        self.assertEqual(1, done.returncode)
        self.assertIn("did not come to its end, and 2 of 3 tests have a result. Android says: error: device offline", done.stdout)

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
                          "shell am set-debug-app io.github.yyan115.opentune.debug", "shell am instrument -r -w", *removed], order)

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
