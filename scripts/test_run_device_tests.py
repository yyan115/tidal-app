import os
import pathlib
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).with_name("run_device_tests.sh")
ROOT = SCRIPT.parent.parent
PACKAGE = "io.github.yyan115.opentune"


class DeviceTestRun(unittest.TestCase):
    """The script that runs the device tests starts scripts/run_tests_with_adb.py once for each shard, with the arguments of its shard and its Android version."""

    CLASSES = ["io.github.yyan115.opentune.ATest", "io.github.yyan115.opentune.BTest", "io.github.yyan115.opentune.CTest"]

    def expected_classes(self, seed: str) -> list[str]:
        """The classes of the made-up tests in the order that the seed gives."""
        sys.path.insert(0, str(SCRIPT.parent))
        import shuffled_classes
        return shuffled_classes.shuffled(self.CLASSES, seed)

    def run_script(self, behaviour: str, shards: int = 1, api: str = "29", env: dict | None = None, cut_to: str = "", part: str | None = None,
                   classes: bool = True, passed: tuple[str, ...] = ()):
        """Runs the script with a stand-in for run_tests_with_adb.py that behaves as [behaviour] says for each call, in turn: 'ok', 'failed', 'lost' for an emulator
        that is lost, 'dies' for one that is lost after the last test, or 'resets' for a run whose tests leave the display without the screen of the run. The display
        takes each size, or [cut_to] when given. The shards of [passed] have passed on an emulator before."""
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            (root / "scripts").mkdir()
            shutil.copy(SCRIPT, root / "scripts" / "run_device_tests.sh")
            shutil.copy(SCRIPT.with_name("device_crashes.py"), root / "scripts" / "device_crashes.py")
            for name in ("shuffled_classes.py", "kotlin_tests.py", "changed_tests.py", "emulator_alive.sh", "upright_tests.py", "upright_tests.tsv"):
                shutil.copy(SCRIPT.with_name(name), root / "scripts" / name)
            folder = root / "app" / "src" / "androidTest" / "kotlin" / "io" / "github" / "yyan115" / "opentune"
            folder.mkdir(parents=True)
            for name in ("ATest", "BTest", "CTest") if classes else ():
                (folder / f"{name}.kt").write_text(f"package io.github.yyan115.opentune\n\nclass {name} {{\n    @Test fun one() {{}}\n}}\n", encoding="utf-8")
            (root / "behaviour").write_text(behaviour, encoding="utf-8")
            (root / "build-log").mkdir()
            (root / "build-log" / "emulator-ready").touch()
            for shard in passed:
                (root / "shard-results" / shard).mkdir(parents=True)
                (root / "shard-results" / shard / "passed").touch()
            (root / "scripts" / "run_tests_with_adb.py").write_text("""import os, pathlib, sys
with open("earlier.log", "a") as earlier:
    earlier.write(os.environ["EARLIER_FAILURE"] + "\\n")
with open("calls.log", "a") as calls:
    calls.write(" ".join(sys.argv[1:]) + "\\n")
with open("adb.log", "a") as log:
    log.write("tests\\n")
plan = pathlib.Path("behaviour").read_text().split()
what = plan[min(len(pathlib.Path("calls.log").read_text().splitlines()), len(plan)) - 1]
if what == "ok":
    sys.exit(0)
if what == "lost":
    sys.exit(3)
if what == "dies":
    pathlib.Path("offline").touch()
    sys.exit(0)
if what == "resets":
    for name in ("size", "density"):
        pathlib.Path(name).unlink(missing_ok=True)
    sys.exit(0)
if what == "failed":
    folder = pathlib.Path("app/build/outputs/androidTest-results/connected/debug")
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "TEST-device.xml").write_text('<testsuites><testsuite><testcase name="aTest"><failure/></testcase></testsuite></testsuites>')
    print("failed 1.0 s SomeTest#aTest")
sys.exit(1)
""", encoding="utf-8")
            # A stand-in for adb is a display that keeps the size and the density it was given, and records what the script asks of it.
            (root / "bin").mkdir()
            adb = root / "bin" / "adb"
            adb.write_text(f"""#!/usr/bin/env bash
root="$(dirname "$0")/.."
echo "$*" >> "$root/adb.log"
[ ! -f "$root/offline" ] || {{ echo "error: device offline" >&2; exit 1; }}
case "$*" in
  "shell wm size") echo "Physical size: 1080x2400"; [ -f "$root/size" ] && echo "Override size: $(cat "$root/size")" ;;
  "shell wm density") echo "Physical density: 420"; [ -f "$root/density" ] && echo "Override density: $(cat "$root/density")" ;;
  "shell wm size "*) echo "{cut_to}" > "$root/size"; [ -n "{cut_to}" ] || echo "$4" > "$root/size" ;;
  "shell wm density "*) echo "$4" > "$root/density" ;;
  "shell echo alive") echo alive ;;
  "logcat -b crash -d -v threadtime")
    echo "12-22 03:42:06.436  6461  6461 E AndroidRuntime: FATAL EXCEPTION: main"
    echo "12-22 03:42:06.436  6461  6461 E AndroidRuntime: Process: io.github.yyan115.opentune.debug, PID: 6461" ;;
esac
exit 0
""", encoding="utf-8")
            adb.chmod(adb.stat().st_mode | stat.S_IEXEC)
            arguments = [api, str(shards)] + ([part] if part is not None else [])
            done = subprocess.run(["bash", "scripts/run_device_tests.sh", *arguments], cwd=root, capture_output=True, text=True,
                                  env={**os.environ, "PATH": f"{root / 'bin'}:{os.environ['PATH']}", **(env or {})})
            calls = (root / "calls.log").read_text(encoding="utf-8").splitlines() if (root / "calls.log").exists() else []
            self.adb_calls = (root / "adb.log").read_text(encoding="utf-8").splitlines() if (root / "adb.log").exists() else []
            self.output = done.stdout
            self.earlier = (root / "earlier.log").read_text(encoding="utf-8").split() if (root / "earlier.log").exists() else []
            self.passed = sorted(path.parent.name for path in (root / "shard-results").glob("*/passed"))
            self.marker_left = (root / "build-log" / "emulator-ready").exists()
            return done.returncode, calls, sorted(p.name for p in (root / "shard-results").glob("*"))

    def test_the_tests_are_started_once_for_each_shard(self):
        code, calls, results = self.run_script("ok", shards=2)
        self.assertEqual(0, code)
        self.assertEqual(2, len(calls))
        self.assertIn("shardIndex=0", calls[0]); self.assertIn("shardIndex=1", calls[1])
        self.assertIn("numShards=2", calls[0])
        self.assertEqual(["0", "1"], results)

    def test_a_nightly_run_gives_the_runner_every_class_in_the_order_of_its_seed_and_the_seed_also_names_the_generated_cases(self):
        _, calls, _ = self.run_script("ok", shards=2, env={"FULL_MATRIX": "1", "SEED": "4242", "GITHUB_RUN_ID": "77"})
        self.assertEqual(2, len(calls))
        for call in calls:
            self.assertIn("class=" + ",".join(self.expected_classes("4242")), call)
            self.assertIn("GENERATED_SEED=4242", call)
            self.assertNotIn("filter=", call)
        self.assertIn("Seed of this run: 4242.", self.output)
        self.assertIn("The first classes: " + ",".join(self.expected_classes("4242")), self.output)

    def test_the_seed_is_the_number_of_the_run_when_none_is_given(self):
        _, calls, _ = self.run_script("ok", shards=1, env={"FULL_MATRIX": "1", "GITHUB_RUN_ID": "77", "SEED": ""})
        self.assertIn("class=" + ",".join(self.expected_classes("77")), calls[0])
        self.assertIn("GENERATED_SEED=77", calls[0])

    def test_the_checks_of_a_pull_request_keep_the_order_of_the_classes(self):
        _, calls, _ = self.run_script("ok", shards=2, part="2")
        self.assertNotIn("class=", calls[0])
        self.assertNotIn("Seed of this run", self.output)

    def test_a_part_of_a_nightly_run_keeps_its_filter_and_shuffles(self):
        _, calls, _ = self.run_script("ok", shards=2, part="2", env={"FULL_MATRIX": "1", "SEED": "5"})
        self.assertIn("filter=io.github.yyan115.opentune.DeviceTestParts", calls[0])
        self.assertIn("class=" + ",".join(self.expected_classes("5")), calls[0])

    def test_a_nightly_run_stops_when_the_classes_cannot_be_listed(self):
        code, calls, _ = self.run_script("ok", shards=1, env={"FULL_MATRIX": "1", "SEED": "5"}, classes=False)
        self.assertEqual(1, code)
        self.assertEqual([], calls)

    def test_tests_that_run_many_times_in_a_nightly_form_are_not_shuffled(self):
        _, calls, _ = self.run_script("ok", shards=1, env={"FULL_MATRIX": "1", "SEED": "4242", "REPEAT_TESTS": "a.A#one"})
        self.assertNotIn("class=io.github.yyan115.opentune.ATest", calls[0])
        self.assertIn("class=io.github.yyan115.opentune.RepeatedDeviceTests", calls[0])
        self.assertIn("GENERATED_SEED=4242", calls[0])
        self.assertNotIn("Seed of this run", self.output)

    def test_tests_to_repeat_run_once_through_the_class_of_the_many_runs(self):
        code, calls, results = self.run_script("ok", shards=1, env={"REPEAT_TESTS": "a.A#one b.B#two", "REPEAT_RUNS": "7"})
        self.assertEqual(0, code)
        self.assertEqual(1, len(calls))
        self.assertIn("class=io.github.yyan115.opentune.RepeatedDeviceTests", calls[0])
        # The tests are written with commas for the runner, which has no way to take a space in a value.
        self.assertIn("repeatTests=a.A#one,b.B#two", calls[0])
        self.assertIn("repeatRuns=7", calls[0])
        self.assertNotIn("shardIndex", calls[0])
        self.assertNotIn("DeviceTestParts", calls[0])

    def test_the_tests_to_repeat_run_ten_times_when_the_number_is_left_out(self):
        _, calls, _ = self.run_script("ok", shards=1, env={"REPEAT_TESTS": "a.A#one"})
        self.assertIn("repeatRuns=10", calls[0])

    def test_a_failure_of_the_runs_fails_the_script(self):
        code, calls, _ = self.run_script("failed", shards=1, env={"REPEAT_TESTS": "a.A#one"})
        self.assertEqual(1, code)
        self.assertEqual(1, len(calls))

    def test_a_part_runs_once_with_the_filter_of_its_part_and_its_version(self):
        code, calls, results = self.run_script("ok", shards=2, part="2")
        self.assertEqual(0, code)
        self.assertEqual(1, len(calls))
        self.assertIn(f"package={PACKAGE} filter={PACKAGE}.DeviceTestParts", calls[0])
        self.assertIn("testPart=2", calls[0]); self.assertIn("testParts=2", calls[0]); self.assertIn("testVersion=29", calls[0])
        # The shards of the runner would split the tests of the part once more.
        self.assertNotIn("shardIndex", calls[0]); self.assertNotIn("numShards", calls[0])
        self.assertEqual(["1"], results)

    def test_the_parts_together_ask_for_every_part_once(self):
        asked = []
        for part in ("1", "2", "3"):
            _, calls, _ = self.run_script("ok", shards=3, part=part)
            asked += [argument.split("=")[1] for call in calls for argument in call.split() if "testPart=" in argument]
        self.assertEqual(["1", "2", "3"], asked)

    def test_a_part_that_does_not_exist_stops_the_run_before_any_test(self):
        for part in ("0", "3", "x"):
            code, calls, _ = self.run_script("ok", shards=2, part=part, env={"SCREEN": "1600x2560@320"})
            self.assertNotEqual(0, code)
            self.assertEqual([], calls)
            self.assertEqual([], self.adb_calls)

    def test_a_failed_part_fails_the_run(self):
        code, calls, _ = self.run_script("failed", shards=2, part="1")
        self.assertNotEqual(0, code)
        self.assertEqual(1, len(calls))

    def test_a_failed_run_prints_the_crashes_of_the_app(self):
        code, _, _ = self.run_script("failed", shards=2, part="1")
        self.assertNotEqual(0, code)
        self.assertIn("Crash 1 of the app that Android wrote down", self.output)
        self.assertIn("FATAL EXCEPTION: main", self.output)

    def test_a_failed_test_is_not_tried_again(self):
        code, calls, _ = self.run_script("failed")
        self.assertNotEqual(0, code)
        self.assertEqual(1, len(calls))

    def test_a_lost_emulator_ends_the_script_with_its_own_code_before_the_next_shard(self):
        code, calls, results = self.run_script("ok lost ok", shards=3)
        self.assertEqual(3, code)
        self.assertEqual(2, len(calls))
        # What the shard of the loss gave so far is kept as well.
        self.assertEqual(["0", "1"], results)
        self.assertEqual(["0"], self.passed)
        self.assertNotIn("Crash 1 of the app", self.output)

    def test_after_a_new_start_of_the_emulator_the_shards_that_passed_do_not_run_again(self):
        code, calls, _ = self.run_script("ok", shards=3, passed=("0",), env={"EMULATOR_ATTEMPT": "2"})
        self.assertEqual(0, code)
        self.assertEqual(["shardIndex=1", "shardIndex=2"], [re.search(r"shardIndex=\d+", call).group() for call in calls])
        self.assertIn("Shard 0 passed before the emulator was lost, so it does not run again.", self.output)

    def test_a_shard_that_passed_before_the_emulator_was_lost_still_gets_the_screen_of_the_run(self):
        code, calls, _ = self.run_script("ok", part="2", shards=8, passed=("1",), env={"EMULATOR_ATTEMPT": "2", "SCREEN": "1600x2560@320"})
        self.assertEqual(0, code)
        self.assertEqual([], calls)
        self.assertIn("shell wm size 1600x2560", self.adb_calls)
        self.assertIn("shell wm density 320", self.adb_calls)

    def test_a_first_start_runs_every_shard_whatever_an_earlier_job_left(self):
        for env in ({}, {"EMULATOR_ATTEMPT": "1"}):
            _, calls, _ = self.run_script("ok", shards=2, passed=("0", "1"), env=env)
            self.assertEqual(2, len(calls))

    def test_the_run_of_a_shard_is_told_that_an_earlier_shard_failed(self):
        # The emulator is not started again then, because the job has failed anyway.
        self.run_script("ok failed ok", shards=3)
        self.assertEqual(["0", "0", "1"], self.earlier)
        self.assertEqual(["0", "2"], self.passed)

    def test_an_emulator_that_is_lost_between_two_shards_takes_the_marker_back(self):
        code, calls, _ = self.run_script("dies", shards=2, env={"SCREEN": "1600x2560@320"})
        self.assertEqual((1, 1), (code, len(calls)))
        self.assertFalse(self.marker_left)

    def test_a_shard_that_passed_stays_passed_when_the_emulator_is_lost_after_its_tests(self):
        code, calls, _ = self.run_script("dies", shards=2, part="1", env={"SCREEN": "1600x2560@320"})
        self.assertEqual((0, 1), (code, len(calls)))
        self.assertEqual(["0"], self.passed)
        self.assertTrue(self.marker_left)

    def test_a_failed_test_keeps_the_marker_also_when_the_emulator_is_lost_after_it(self):
        code, _, _ = self.run_script("failed dies ok", shards=3, env={"SCREEN": "1600x2560@320"})
        self.assertEqual(1, code)
        self.assertTrue(self.marker_left)

    def test_a_run_that_passes_or_fails_keeps_the_marker(self):
        for behaviour, wanted in (("ok", 0), ("failed", 1)):
            code, _, _ = self.run_script(behaviour, shards=2, part="1")
            self.assertEqual(wanted, code)
            self.assertTrue(self.marker_left)

    def test_one_failed_shard_fails_the_run_and_the_next_shard_still_runs(self):
        code, calls, results = self.run_script("failed ok", shards=2)
        self.assertNotEqual(0, code)
        self.assertEqual(2, len(calls))
        self.assertEqual(["0", "1"], results)

    def test_each_android_version_gets_its_own_arguments(self):
        for api, wanted in (("33", "crawl=true listSizes=8,500,1000 matrixStride=3 matrixOffset=1"), ("36", "screenTour=true listSizes=8,500,1000 matrixStride=3 matrixOffset=2"),
                            ("29", "listSizes=8,500,1000 matrixStride=3 matrixOffset=0")):
            _, calls, _ = self.run_script("ok", api=api)
            self.assertEqual([f"{wanted} package={PACKAGE} numShards=1 shardIndex=0"], calls)

    def test_a_pull_request_gives_each_android_version_a_third_of_the_matrix(self):
        for api, offset in (("29", "0"), ("33", "1"), ("36", "2")):
            _, calls, _ = self.run_script("ok", api=api)
            self.assertIn("matrixStride=3", calls[0]); self.assertIn(f"matrixOffset={offset}", calls[0])

    def test_a_nightly_run_gives_every_android_version_every_row_the_tour_and_the_crawler(self):
        for api in ("29", "31", "34", "36"):
            _, calls, _ = self.run_script("ok", api=api, env={"FULL_MATRIX": "1"})
            self.assertIn("matrixStride=1", calls[0]); self.assertIn("matrixOffset=0", calls[0])
            self.assertIn("screenTour=true", calls[0]); self.assertIn("crawl=true", calls[0])

    def test_a_nightly_run_leaves_no_test_and_no_size_of_a_list_out(self):
        _, calls, _ = self.run_script("ok", shards=2, env={"FULL_MATRIX": "1"})
        self.assertEqual(["shardIndex=0", "shardIndex=1"], [re.search(r"shardIndex=\d+", call).group() for call in calls])
        for call in calls:
            # No filter, no package, no part and no sizes of the lists stand in the way of a test. The classes are all classes in the order of the seed, which
            # scripts/test_shuffled_classes.py holds.
            asked = set(re.findall(r"(\w+)=", call))
            self.assertEqual({"class", "screenTour", "crawl", "GENERATED_SEED", "GENERATED_FACTOR", "matrixStride", "matrixOffset", "numShards", "shardIndex"}, asked)

    def test_the_size_and_density_of_the_display_are_set_before_the_tests_start(self):
        code, _, _ = self.run_script("ok", env={"SCREEN": "1600x2560@320"})
        self.assertEqual(0, code)
        tests = self.adb_calls.index("tests")
        self.assertLess(self.adb_calls.index("shell wm size 1600x2560"), tests)
        self.assertLess(self.adb_calls.index("shell wm density 320"), tests)

    def test_the_screen_is_set_again_before_each_shard(self):
        code, _, _ = self.run_script("ok", shards=2, env={"SCREEN": "1600x2560@320"})
        self.assertEqual(0, code)
        order = [call for call in self.adb_calls if call in ("tests", "shell wm size 1600x2560", "shell wm density 320")]
        self.assertEqual(["shell wm size 1600x2560", "shell wm density 320", "tests"] * 2, order)

    def test_a_screen_that_the_emulator_cuts_down_stops_the_run_before_any_test(self):
        code, calls, _ = self.run_script("ok", env={"SCREEN": "1600x2560@320"}, cut_to="640x1280")
        self.assertNotEqual(0, code)
        self.assertEqual([], calls)

    def test_a_shard_that_leaves_another_screen_fails_the_run_and_the_next_shard_gets_the_screen_of_the_run(self):
        code, calls, _ = self.run_script("resets ok", shards=2, env={"SCREEN": "1600x2560@320"})
        self.assertNotEqual(0, code)
        self.assertEqual(2, len(calls))
        self.assertIn("A test of shard 0 left the screen at 1080x2400@420. The run asked for 1600x2560@320.", self.output)
        order = [call for call in self.adb_calls if call in ("tests", "shell wm size 1600x2560")]
        self.assertEqual(["shell wm size 1600x2560", "tests", "shell wm size 1600x2560", "tests"], order)

    def test_the_last_shard_is_checked_too(self):
        code, _, _ = self.run_script("ok resets", shards=2, env={"SCREEN": "1600x2560@320"})
        self.assertNotEqual(0, code)
        self.assertIn("A test of shard 1 left the screen", self.output)

    def test_a_screen_that_is_wider_than_high_is_the_same_device_on_its_side(self):
        code, calls, _ = self.run_script("ok", env={"SCREEN": "2400x1080@420"})
        self.assertEqual(0, code)
        before = self.adb_calls[:self.adb_calls.index("tests")]
        for call in ("shell wm size 1080x2400", "shell wm density 420", "shell settings put system accelerometer_rotation 0",
                     "shell settings put system user_rotation 1"):
            self.assertIn(call, before)
        self.assertIn(" turned=1 ", f" {calls[0]} ")
        self.assertRegex(calls[0], r" notClass=io\.github\.yyan115\.opentune\.\w+#\w+,")

    def test_a_device_that_stands_upright_is_not_turned_and_leaves_no_test_out(self):
        _, calls, _ = self.run_script("ok", env={"SCREEN": "1600x2560@320"})
        self.assertNotIn("turned", calls[0])
        self.assertNotIn("notClass", calls[0])
        self.assertEqual([], [call for call in self.adb_calls if "rotation" in call])

    def test_the_display_is_left_alone_without_a_screen(self):
        self.run_script("ok")
        self.assertEqual(["tests"], self.adb_calls)


class PackageOfTheTests(unittest.TestCase):
    """The script lets the test runner look for tests in one package only, so a test in another package would never run."""

    def test_every_file_of_the_device_tests_is_in_the_package_that_the_runner_searches(self):
        build = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        folders = ["src/androidTest/kotlin", *re.findall(r'getByName\("androidTest"\)\.kotlin\.directories \+= "([^"]+)"', build)]
        self.assertGreaterEqual(len(folders), 3, folders)
        files = [path for folder in folders for path in (ROOT / "app" / folder).resolve().rglob("*.kt")] + [*(ROOT / "app/src/androidTest").rglob("*.java")]
        self.assertGreater(len(files), 100)
        for path in files:
            self.assertRegex(path.read_text(encoding="utf-8"), rf"(?m)^package {re.escape(PACKAGE)}(\.\w+)*;?$", path)


if __name__ == "__main__":
    unittest.main()
