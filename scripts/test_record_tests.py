import json
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).with_name("record_tests.py")


def suite(*cases: str) -> str:
    return "<testsuite>" + "".join(cases) + "</testsuite>"


def case(name: str, inside: str = "", time: str = "1.5", classname: str = "io.github.A") -> str:
    return f'<testcase name="{name}" classname="{classname}" time="{time}">{inside}</testcase>'


class RecordTests(unittest.TestCase):
    """The record of a job holds the result of every test, the job, the Android version, the screen and the commit."""

    def run_script(self, files: dict[str, str], *options: str, environment: dict | None = None):
        folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, folder, True)
        for name, text in files.items():
            (folder / "results" / name).parent.mkdir(parents=True, exist_ok=True)
            (folder / "results" / name).write_text(text, encoding="utf-8")
        done = subprocess.run([sys.executable, str(SCRIPT), str(folder / "out" / "record.json"), str(folder / "results"), *options], capture_output=True,
                              text=True, env={**os.environ, "GITHUB_RUN_ID": "77", "GITHUB_RUN_ATTEMPT": "2", "GITHUB_SHA": "abc", "SEED": "", **(environment or {})})
        output = folder / "out" / "record.json"
        return done, json.loads(output.read_text(encoding="utf-8")) if output.exists() else None

    def test_every_result_is_written_with_its_seconds_and_the_start_of_a_failure(self):
        xml = suite(case("passes"), case("breaks", '<failure message="java.lang.AssertionError: 3 rows">trace\nmore</failure>', "0.25"),
                    case("crashes", "<error/>"), case("waits", "<skipped/>", "0"))
        done, record = self.run_script({"a/TEST-1.xml": xml}, "--android", "29", "--screen", "1080x2400@420", "--job", "Android 29, phone")
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertEqual({"io.github.A#passes": ["passed", 1.5], "io.github.A#breaks": ["failed", 0.25, "java.lang.AssertionError: 3 rows"],
                          "io.github.A#crashes": ["failed", 1.5, "no failure text, the app may have crashed"], "io.github.A#waits": ["skipped", 0]},
                         record["tests"])
        self.assertEqual(("77", 2, "abc", "Android 29, phone", "device", "29", "1080x2400@420"),
                         (record["run"], record["attempt"], record["sha"], record["job"], record["kind"], record["android"], record["screen"]))
        self.assertNotIn("error", record)
        self.assertIn("4 tests to", done.stdout)
        self.assertIn("1 passed, 2 failed, 1 skipped", done.stdout)

    def test_the_text_of_a_failure_without_a_message_gives_its_first_line_and_a_long_one_is_cut(self):
        _, record = self.run_script({"TEST-1.xml": suite(case("a", "<failure>first line\nsecond</failure>"), case("b", f'<failure message="{"x" * 500}"/>'))})
        self.assertEqual("first line", record["tests"]["io.github.A#a"][2])
        self.assertEqual(200, len(record["tests"]["io.github.A#b"][2]))

    def test_a_test_that_ran_twice_keeps_its_worst_result_and_its_longest_time(self):
        files = {"0/TEST-1.xml": suite(case("a", "", "2")), "1/TEST-1.xml": suite(case("a", "<failure message=\"m\"/>", "1"))}
        _, record = self.run_script(files)
        self.assertEqual(["failed", 2, "m"], record["tests"]["io.github.A#a"])
        _, record = self.run_script({"0/TEST-1.xml": suite(case("a", "<skipped/>", "1")), "1/TEST-1.xml": suite(case("a", "", "3"))})
        self.assertEqual(["passed", 3], record["tests"]["io.github.A#a"])

    def test_a_job_without_results_gives_a_record_that_says_so_and_does_not_fail(self):
        done, record = self.run_script({"TEST-1.xml": "not xml"}, "--kind", "unit")
        self.assertEqual(0, done.returncode)
        self.assertEqual({}, record["tests"])
        self.assertIn("No result file of a test was found", record["error"])
        self.assertIn("::warning::", done.stdout)
        self.assertEqual(("unit", None, None), (record["kind"], record["android"], record["screen"]))

    def test_the_seed_of_the_run_is_part_of_the_record(self):
        _, record = self.run_script({"TEST-1.xml": suite(case("a"))}, environment={"SEED": "4242"})
        self.assertEqual("4242", record["seed"])

    def test_the_record_of_a_whole_job_is_small(self):
        xml = suite(*(case(f"aTestWithALongNameThatTellsWhatItChecks{number}", classname="io.github.yyan115.opentune.SomeClassTest") for number in range(700)))
        _, record = self.run_script({"TEST-1.xml": xml})
        self.assertEqual(700, len(record["tests"]))
        self.assertLess(len(json.dumps(record, separators=(",", ":"))), 100_000)


if __name__ == "__main__":
    unittest.main()
