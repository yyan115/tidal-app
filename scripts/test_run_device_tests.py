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
NOT_FOUND = "Plugin [id: 'info.solidsoft.pitest', version: '1.15.0', apply: false] was not found in any of the following sources:"
REFUSED = "Could not GET 'https://repo.maven.apache.org/maven2/x.pom'. Received status code 429 from server: Too Many Requests"


class DeviceTestRun(unittest.TestCase):
    """The script that runs the device tests starts Gradle once for each shard, and tries again when Maven Central refuses a download."""

    CLASSES = ["io.github.yyan115.opentune.ATest", "io.github.yyan115.opentune.BTest", "io.github.yyan115.opentune.CTest"]

    def expected_classes(self, seed: str) -> list[str]:
        """The classes of the made-up tests in the order that the seed gives."""
        sys.path.insert(0, str(SCRIPT.parent))
        import shuffled_classes
        return shuffled_classes.shuffled(self.CLASSES, seed)

    def run_script(self, behaviour: str, shards: int = 1, api: str = "29", env: dict | None = None, cut_to: str = "", part: str | None = None,
                   classes: bool = True):
        """Runs the script with a Gradle that behaves as [behaviour] says for each call, in turn: 'ok', 'refused', 'notfound', 'failed', or
        'resets' for a run whose tests leave the display without the screen of the run. The display takes each size, or [cut_to] when given."""
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            (root / "scripts").mkdir()
            shutil.copy(SCRIPT, root / "scripts" / "run_device_tests.sh")
            shutil.copy(SCRIPT.with_name("gradle_with_retry.sh"), root / "scripts" / "gradle_with_retry.sh")
            shutil.copy(SCRIPT.with_name("device_crashes.py"), root / "scripts" / "device_crashes.py")
            for name in ("shuffled_classes.py", "kotlin_tests.py", "changed_tests.py"):
                shutil.copy(SCRIPT.with_name(name), root / "scripts" / name)
            folder = root / "app" / "src" / "androidTest" / "kotlin" / "io" / "github" / "yyan115" / "opentune"
            folder.mkdir(parents=True)
            for name in ("ATest", "BTest", "CTest") if classes else ():
                (folder / f"{name}.kt").write_text(f"package io.github.yyan115.opentune\n\nclass {name} {{\n    @Test fun one() {{}}\n}}\n", encoding="utf-8")
            (root / "behaviour").write_text(behaviour, encoding="utf-8")
            (root / "build-log").mkdir()
            (root / "build-log" / "emulator-ready").touch()
            gradle = root / "gradlew"
            gradle.write_text(f"""#!/usr/bin/env bash
echo "$*" >> calls.log
echo "gradle" >> adb.log
n=$(wc -l < calls.log)
what=$(tr ' ' '\\n' < behaviour | sed -n "${{n}}p")
[ -z "$what" ] && what=$(tr ' ' '\\n' < behaviour | tail -1)
case "$what" in
  ok) exit 0 ;;
  resets) rm -f size density; exit 0 ;;
  refused) echo "{REFUSED}"; exit 1 ;;
  notfound) echo "{NOT_FOUND}"; exit 1 ;;
  failed) mkdir -p app/build/outputs/androidTest-results/connected
    echo '<testsuite><testcase name="aTest"><failure/></testcase></testsuite>' > app/build/outputs/androidTest-results/connected/TEST-device.xml
    echo "SomeTest > aTest FAILED"; exit 1 ;;
  offline) echo "java.lang.RuntimeException: Failed to install APK app-debug.apk:  adb: device offline"; exit 1 ;;
  dead) touch offline; echo "Execution failed for task ':app:connectedDebugAndroidTest'."; exit 1 ;;
  buildfailed) echo "e: file:///Some.kt:1:1 Unresolved reference"; exit 1 ;;
esac
""", encoding="utf-8")
            gradle.chmod(gradle.stat().st_mode | stat.S_IEXEC)
            # A stand-in for adb is a display that keeps the size and the density it was given, and records what the script asks of it.
            (root / "bin").mkdir()
            adb = root / "bin" / "adb"
            adb.write_text(f"""#!/usr/bin/env bash
root="$(dirname "$0")/.."
echo "$*" >> "$root/adb.log"
case "$*" in
  "shell wm size") echo "Physical size: 1080x2400"; [ -f "$root/size" ] && echo "Override size: $(cat "$root/size")" ;;
  "shell wm density") echo "Physical density: 420"; [ -f "$root/density" ] && echo "Override density: $(cat "$root/density")" ;;
  "shell wm size "*) echo "{cut_to}" > "$root/size"; [ -n "{cut_to}" ] || echo "$4" > "$root/size" ;;
  "shell wm density "*) echo "$4" > "$root/density" ;;
  "shell echo alive") [ -f "$root/offline" ] || echo alive ;;
  "logcat -b crash -d -v threadtime")
    echo "12-22 03:42:06.436  6461  6461 E AndroidRuntime: FATAL EXCEPTION: main"
    echo "12-22 03:42:06.436  6461  6461 E AndroidRuntime: Process: io.github.yyan115.opentune.debug, PID: 6461" ;;
esac
exit 0
""", encoding="utf-8")
            adb.chmod(adb.stat().st_mode | stat.S_IEXEC)
            arguments = [api, str(shards)] + ([part] if part is not None else [])
            done = subprocess.run(["bash", "scripts/run_device_tests.sh", *arguments], cwd=root, capture_output=True, text=True,
                                  env={**os.environ, "RETRY_SECONDS": "0", "PATH": f"{root / 'bin'}:{os.environ['PATH']}", **(env or {})})
            calls = (root / "calls.log").read_text(encoding="utf-8").splitlines() if (root / "calls.log").exists() else []
            self.adb_calls = (root / "adb.log").read_text(encoding="utf-8").splitlines() if (root / "adb.log").exists() else []
            self.output = done.stdout
            self.marker_left = (root / "build-log" / "emulator-ready").exists()
            return done.returncode, calls, sorted(p.name for p in (root / "shard-results").glob("*"))

    def test_runs_gradle_once_for_each_shard(self):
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
        self.assertIn("filter=io.github.yyan115.opentune.DeviceTestParts", calls[0])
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

    def test_the_gradle_daemon_is_used_only_when_asked(self):
        _, calls, _ = self.run_script("ok", shards=2, part="1")
        self.assertIn("--no-daemon", calls[0])
        _, calls, _ = self.run_script("ok", shards=2, part="1", env={"GRADLE_DAEMON": "1"})
        self.assertIn("--daemon", calls[0].split()); self.assertNotIn("--no-daemon", calls[0])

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

    def test_a_refused_download_is_tried_again(self):
        code, calls, _ = self.run_script("refused refused ok")
        self.assertEqual(0, code)
        self.assertEqual(3, len(calls))

    def test_a_plugin_that_was_not_found_is_tried_again(self):
        code, calls, _ = self.run_script("notfound ok")
        self.assertEqual(0, code)
        self.assertEqual(2, len(calls))

    def test_a_download_that_stays_refused_stops_after_four_attempts(self):
        code, calls, _ = self.run_script("refused")
        self.assertNotEqual(0, code)
        self.assertEqual(4, len(calls))

    def test_a_failed_test_is_not_tried_again(self):
        code, calls, _ = self.run_script("failed")
        self.assertNotEqual(0, code)
        self.assertEqual(1, len(calls))

    def test_an_emulator_that_goes_offline_before_the_first_test_takes_the_marker_back(self):
        code, calls, _ = self.run_script("offline", shards=2, part="1")
        self.assertEqual(1, code)
        self.assertEqual(1, len(calls))
        self.assertFalse(self.marker_left)
        self.assertIn("The emulator went offline before the first device test", self.output)

    def test_an_emulator_that_no_longer_answers_after_a_run_without_results_takes_the_marker_back(self):
        code, _, _ = self.run_script("dead", shards=2, part="1")
        self.assertEqual(1, code)
        self.assertFalse(self.marker_left)

    def test_a_failed_test_keeps_the_marker_also_when_the_device_is_lost_after_it(self):
        # The second shard loses the device before its first test, but a test of the first shard has a result.
        code, calls, _ = self.run_script("failed offline", shards=2)
        self.assertEqual(1, code)
        self.assertEqual(2, len(calls))
        self.assertTrue(self.marker_left)
        self.assertNotIn("The emulator went offline", self.output)

    def test_a_build_that_fails_keeps_the_marker(self):
        code, _, _ = self.run_script("buildfailed", shards=2, part="1")
        self.assertEqual(1, code)
        self.assertTrue(self.marker_left)

    def test_a_run_that_passes_keeps_the_marker(self):
        code, _, _ = self.run_script("ok", shards=2, part="1")
        self.assertEqual(0, code)
        self.assertTrue(self.marker_left)

    def test_one_failed_shard_fails_the_run_and_the_next_shard_still_runs(self):
        code, calls, results = self.run_script("failed ok", shards=2)
        self.assertNotEqual(0, code)
        self.assertEqual(2, len(calls))
        self.assertEqual(["0", "1"], results)

    def test_every_shard_gets_its_own_attempts(self):
        code, calls, _ = self.run_script("refused ok refused ok", shards=2)
        self.assertEqual(0, code)
        self.assertEqual(4, len(calls))

    def test_the_arguments_of_each_android_version_are_kept_on_a_retry(self):
        _, calls, _ = self.run_script("refused ok", api="33")
        self.assertEqual(2, len(calls))
        self.assertEqual(calls[0], calls[1])
        self.assertIn("crawl=true", calls[0]); self.assertIn("matrixOffset=1", calls[0])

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
            asked = set(re.findall(r"testInstrumentationRunnerArguments\.(\w+)=", call))
            self.assertEqual({"class", "screenTour", "crawl", "GENERATED_SEED", "GENERATED_FACTOR", "matrixStride", "matrixOffset", "numShards", "shardIndex"}, asked)

    def test_the_size_and_density_of_the_display_are_set_before_the_tests_start(self):
        code, _, _ = self.run_script("ok", env={"SCREEN": "1600x2560@320"})
        self.assertEqual(0, code)
        gradle = self.adb_calls.index("gradle")
        self.assertLess(self.adb_calls.index("shell wm size 1600x2560"), gradle)
        self.assertLess(self.adb_calls.index("shell wm density 320"), gradle)

    def test_the_screen_is_set_again_before_each_shard(self):
        code, _, _ = self.run_script("ok", shards=2, env={"SCREEN": "1600x2560@320"})
        self.assertEqual(0, code)
        order = [call for call in self.adb_calls if call in ("gradle", "shell wm size 1600x2560", "shell wm density 320")]
        self.assertEqual(["shell wm size 1600x2560", "shell wm density 320", "gradle"] * 2, order)

    def test_a_screen_that_the_emulator_cuts_down_stops_the_run_before_any_test(self):
        code, calls, _ = self.run_script("ok", env={"SCREEN": "1600x2560@320"}, cut_to="640x1280")
        self.assertNotEqual(0, code)
        self.assertEqual([], calls)

    def test_a_shard_that_leaves_another_screen_fails_the_run_and_the_next_shard_gets_the_screen_of_the_run(self):
        code, calls, _ = self.run_script("resets ok", shards=2, env={"SCREEN": "1600x2560@320"})
        self.assertNotEqual(0, code)
        self.assertEqual(2, len(calls))
        self.assertIn("A test of shard 0 left the screen at 1080x2400@420. The run asked for 1600x2560@320.", self.output)
        order = [call for call in self.adb_calls if call in ("gradle", "shell wm size 1600x2560")]
        self.assertEqual(["shell wm size 1600x2560", "gradle", "shell wm size 1600x2560", "gradle"], order)

    def test_the_last_shard_is_checked_too(self):
        code, _, _ = self.run_script("ok resets", shards=2, env={"SCREEN": "1600x2560@320"})
        self.assertNotEqual(0, code)
        self.assertIn("A test of shard 1 left the screen", self.output)

    def test_the_display_is_left_alone_without_a_screen(self):
        self.run_script("ok")
        self.assertEqual(["gradle"], self.adb_calls)


if __name__ == "__main__":
    unittest.main()
