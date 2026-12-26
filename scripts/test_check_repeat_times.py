import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

FOLDER = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(FOLDER))
import changed_tests  # noqa: E402


class Part(unittest.TestCase):
    """The folder of a part after its runs, with the reports that the check reads."""

    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)

    def write(self, path: str, text: str) -> None:
        target = self.folder / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8")

    def report(self, cases: list[tuple[str, str, float]], module: str = "core") -> None:
        """A report of Gradle with a case for each run, with its class, name and seconds."""
        folder = {"core": "core/build/test-results/test", "app": "app/build/test-results/testDebugUnitTest"}[module]
        lines = "".join(f'<testcase classname="{name}" name="{method}" time="{seconds}"/>' for name, method, seconds in cases)
        self.write(f"{folder}/TEST-{module}.xml", f"<testsuite>{lines}</testsuite>")

    def check(self, *arguments: str) -> subprocess.CompletedProcess:
        return subprocess.run([sys.executable, str(FOLDER / "check_repeat_times.py"), *arguments], cwd=self.folder, capture_output=True, text=True)


class UnitTimes(Part):
    def test_tests_that_take_what_they_are_counted_pass(self):
        self.report([("a.A", "quick", 0.01)] * 50 + [("a.A", "slower", 0.6)] * 50)
        done = self.check("unit", "50", "core:a.A#quick", "core:a.A#slower")
        self.assertEqual((0, ""), (done.returncode, done.stdout), done.stderr)

    def test_a_test_that_takes_much_longer_than_it_is_counted_fails_and_the_row_to_write_is_printed(self):
        self.report([("a.A", "slow", 4.0)] * 50 + [("a.A", "quick", 0.01)] * 50)
        done = self.check("unit", "50", "core:a.A#slow", "core:a.A#quick")
        self.assertEqual(1, done.returncode, done.stdout + done.stderr)
        self.assertIn("core:a.A#slow took 200 s for 50 runs, and the plan counts 1 s. Its row for scripts/unit_test_seconds.tsv:%0A", done.stdout)
        self.assertIn("\ncore:a.A#slow\t200\n", done.stdout)
        self.assertNotIn("quick", done.stdout)

    def test_a_test_that_a_slow_runner_can_explain_gets_a_warning_and_passes(self):
        for seconds, level in ((0.62, ""), (0.63, "::warning"), (2.42, "::warning"), (2.43, "::error")):
            self.report([("a.A", "slow", seconds)] * 50)
            done = self.check("unit", "50", "core:a.A#slow")
            self.assertEqual((int(level == "::error"), level), (done.returncode, done.stdout.split(" ")[0]), seconds)

    def test_a_full_part_on_a_runner_that_is_four_times_slower_passes(self):
        name = "core:io.github.yyan115.opentune.core.BrokenAnswersTest#"
        rows = changed_tests.times_of(changed_tests.UNIT_TEST_TIMES)
        part = [name + "pages", name + "streamsOfDash"]
        self.assertGreater(sum(rows[test] for test in part), 140)
        self.report([(test.split(":")[1].split("#")[0], test.split("#")[1], rows[test] * 4 / 50) for test in part for _ in range(50)])
        done = self.check("unit", "50", *part)
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertEqual(2, done.stdout.count("::warning"), done.stdout)

    def test_a_row_of_the_file_is_what_the_test_is_counted(self):
        test = "core:io.github.yyan115.opentune.core.BrokenAnswersTest#pages"
        row = changed_tests.times_of(changed_tests.UNIT_TEST_TIMES)[test]
        self.report([(test.split(":")[1].split("#")[0], "pages", row / 50)] * 50)
        done = self.check("unit", "50", test)
        self.assertEqual((0, ""), (done.returncode, done.stdout), done.stderr)

    def test_a_test_with_robolectric_is_counted_as_one(self):
        source = "package a\n\nimport org.junit.Test\n\n@RunWith(RobolectricTestRunner::class)\nclass R {\n    @Test fun t() { x() }\n}\n"
        self.write("app/src/test/kotlin/a/R.kt", source)
        self.report([("a.R", "t", 1.0)] * 50, module="app")
        self.assertEqual(0, self.check("unit", "50", "app:a.R#t").returncode)

    def test_the_runs_that_stopped_early_tell_what_all_runs_take_with_each_parameter(self):
        self.report([("a.A", "slow[1 song]", 3.0), ("a.A", "slow[1000 songs]", 3.0)] * 2)
        done = self.check("unit", "50", "core:a.A#slow")
        self.assertIn("core:a.A#slow took 300 s for 50 runs", done.stdout)

    def test_a_share_tells_what_all_shares_take(self):
        self.report([("a.A", "slow", 8.0)] * 17)
        done = self.check("unit", "50", "core:a.A#slow@1of3")
        self.assertIn("core:a.A#slow took 408 s for 50 runs", done.stdout)

    def test_a_part_that_takes_longer_than_it_may_names_every_test_that_took_more_than_it_is_counted(self):
        cases = [("a.A", f"t{number}", 0.9) for number in range(16) for _ in range(50)]
        self.report(cases)
        done = self.check("unit", "50", *(f"core:a.A#t{number}" for number in range(16)))
        self.assertEqual(1, done.returncode)
        self.assertIn(f"The tests of this part took 720 s, and a part may take {changed_tests.UNIT_SECONDS_LIMIT} s.", done.stdout)
        self.assertEqual(16, len([line for line in done.stdout.splitlines() if line.startswith("core:") and line.endswith("\t45")]))

    def test_a_test_without_a_time_fails_the_check(self):
        self.report([("a.A", "quick", 0.01)] * 50)
        done = self.check("unit", "50", "core:a.A#quick", "core:a.A#gone", "core:a.B#gone")
        self.assertEqual(1, done.returncode)
        self.assertIn("There is no time of core:a.A#gone, core:a.B#gone.", done.stdout)


class Usage(Part):
    def test_a_call_without_a_kind_a_number_of_runs_or_a_test_is_refused(self):
        for arguments in ((), ("unit", "50"), ("phone", "50", "a.A#m"), ("unit", "many", "core:a.A#m")):
            self.assertEqual(2, self.check(*arguments).returncode, arguments)


if __name__ == "__main__":
    unittest.main()
