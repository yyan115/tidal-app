import os
import pathlib
import re
import shutil
import stat
import subprocess
import tempfile
import time
import unittest

import yaml

FOLDER = pathlib.Path(__file__).resolve().parent


class RepeatUnitTests(unittest.TestCase):
    """The script starts Gradle once for each module, and gives it the tests and the number of runs through the environment."""

    def run_script(self, tests: str, outcome: str = "ok", runs: str | None = None):
        folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, folder, True)
        (folder / "scripts").mkdir()
        for name in ("repeat_unit_tests.sh", "gradle_with_retry.sh", "failed_tests.py", "check_repeat_times.py", "changed_tests.py", "kotlin_tests.py",
                     "unit_test_seconds.tsv", "device_test_seconds.tsv"):
            shutil.copy(FOLDER / name, folder / "scripts" / name)
        gradle = folder / "gradlew"
        # The stand-in writes the report that the runs of each test leave, with the seconds that the outcome names.
        gradle.write_text(f"""#!/usr/bin/env bash
echo "$* | $REPEAT_TESTS | $REPEAT_RUNS" >> calls.log
env | grep -E '^(PLAYER|OUTPUT|CONNECTION)_' | sort > walks.log
echo "$REPEAT_UNTIL" > until.log
case " $* " in
  *" :core:test "*) results=core/build/test-results/test ;;
  *" :app:testDebugUnitTest "*) results=app/build/test-results/testDebugUnitTest ;;
  *) results=lint-rules/build/test-results/test ;;
esac
mkdir -p "$results"
if [ "{outcome}" = fail ]; then
  echo '<testsuite><testcase name="m" classname="io.github.yyan115.opentune.core.A"><failure>Run 3 of 50 failed: boom</failure></testcase></testsuite>' > "$results/TEST-A.xml"
  exit 1
fi
seconds=0.001
[ "{outcome}" != slow ] || seconds=20
{{
  echo '<testsuite>'
  for test in $REPEAT_TESTS; do
    name="${{test%%@*}}"
    echo "<testcase name=\\"${{name#*#}}\\" classname=\\"${{name%#*}}\\" time=\\"$seconds\\"/>"
  done
  echo '</testsuite>'
}} > "$results/TEST-stand-in.xml"
""", encoding="utf-8")
        gradle.chmod(gradle.stat().st_mode | stat.S_IEXEC)
        # On a runner of GitHub the script gives Gradle a setting of its own, and these tests compare the arguments of the call.
        environment = {**os.environ, "TESTS": tests, "RETRY_SECONDS": "0", **({"REPEAT_RUNS": runs} if runs else {})}
        environment.pop("GITHUB_ACTIONS", None)
        done = subprocess.run(["bash", "scripts/repeat_unit_tests.sh"], cwd=folder, env=environment, capture_output=True, text=True)
        calls = (folder / "calls.log").read_text(encoding="utf-8").splitlines() if (folder / "calls.log").exists() else []
        self.walks = dict(line.split("=", 1) for line in (folder / "walks.log").read_text(encoding="utf-8").splitlines()) if calls else {}
        self.until = (folder / "until.log").read_text(encoding="utf-8").strip() if calls else ""
        return done, calls

    def test_each_module_runs_once_with_its_tests_and_the_runs_that_were_asked_for(self):
        done, calls = self.run_script("core:a.A#one app:b.B#two core:a.C#three lint-rules:d.D#four", runs="7")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertEqual(3, len(calls))
        self.assertEqual(":core:test --rerun --tests io.github.yyan115.opentune.core.RepeatedUnitTests | a.A#one a.C#three | 7", calls[0].replace("--no-daemon ", ""))
        self.assertEqual(":app:testDebugUnitTest --rerun --tests io.github.yyan115.opentune.core.RepeatedUnitTests | b.B#two | 7", calls[1].replace("--no-daemon ", ""))
        self.assertIn(":lint-rules:test", calls[2])

    def test_the_runs_are_fifty_when_the_number_is_left_out(self):
        _, calls = self.run_script("core:a.A#one")
        self.assertTrue(calls[0].endswith("| a.A#one | 50"), calls)

    def test_a_walk_and_a_random_run_are_shorter_in_each_run_than_in_the_unit_tests(self):
        self.run_script("app:b.B#two")
        tests = FOLDER.parent / "app" / "src" / "test" / "kotlin" / "io" / "github" / "yyan115" / "opentune"
        for name, file, constant in (("PLAYER_SEEDS", "PlayerRandomRunsTest", "SEEDS"), ("PLAYER_WALK_LENGTH", "PlayerWalkTest", "LENGTH"),
                                     ("OUTPUT_WALK_LENGTH", "OutputWalkTest", "LENGTH"), ("OUTPUT_WALK_RUNS", "OutputWalkTest", "RUNS"),
                                     ("CONNECTION_WALK_LENGTH", "ConnectionWalkTest", "LENGTH"), ("CONNECTION_WALK_RUNS", "ConnectionWalkTest", "RUNS")):
            source = (tests / f"{file}.kt").read_text(encoding="utf-8")
            self.assertIn(f'"{name}"', source)
            whole = int(re.search(rf"const val {constant} = ([\d_]+)", source).group(1).replace("_", ""))
            self.assertLess(int(self.walks[name]), whole, name)

    def test_a_failure_fails_the_script_and_the_log_names_the_test_and_the_run(self):
        done, calls = self.run_script("core:a.A#m app:b.B#two", outcome="fail")
        self.assertEqual(1, done.returncode)
        # The next module still runs.
        self.assertEqual(2, len(calls))
        self.assertIn("::error title=Failed unit test::core.A#m: Run 3 of 50 failed: boom", done.stdout)

    def test_the_times_of_the_runs_are_compared_with_the_plan(self):
        done, calls = self.run_script("core:a.A#one app:b.B#two@2of3", outcome="slow")
        self.assertEqual(1, done.returncode, done.stdout + done.stderr)
        self.assertEqual(2, len(calls))
        self.assertIn("core:a.A#one took 1000 s for 50 runs, and the plan counts 1 s.", done.stdout)
        # A share of three holds a third of the runs, so the whole test takes three times as long.
        self.assertIn("app:b.B#two took 60 s for 50 runs", done.stdout)
        self.assertNotIn("no time", done.stdout)

    def test_a_share_of_a_test_is_passed_to_the_runner(self):
        done, calls = self.run_script("core:a.A#one@2of3")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn("| a.A#one@2of3 |", calls[0])

    def test_no_run_begins_after_a_time_that_leaves_the_job_time_to_report(self):
        started = time.time()
        self.run_script("core:a.A#one")
        job = yaml.safe_load((FOLDER.parent / ".github" / "workflows" / "new-tests.yml").read_text(encoding="utf-8"))["jobs"]["unit"]
        # The job needs up to 5 minutes around the runs, and they stop with that much of its limit left.
        self.assertLess(int(self.until) - started, 60 * job["timeout-minutes"] - 300)
        self.assertGreater(int(self.until) - started, 60 * 10)

    def test_a_name_that_is_no_test_is_refused_before_anything_runs(self):
        for text in ("core:a.A", "x:a.A#m", "core:a.A#m;touch", "core:a.A#m core:$(id)#x", "core:a.A#m@2", "core:a.A#m@1of2of3"):
            done, calls = self.run_script(text)
            self.assertEqual(2, done.returncode, text)
            self.assertEqual([], calls, text)

    def test_a_number_of_runs_that_is_no_number_is_refused(self):
        self.assertEqual(2, self.run_script("core:a.A#m", runs="0")[0].returncode)
        self.assertEqual(2, self.run_script("core:a.A#m", runs="x")[0].returncode)


if __name__ == "__main__":
    unittest.main()
