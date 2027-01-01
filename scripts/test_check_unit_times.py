import contextlib
import io
import json
import os
import pathlib
import shutil
import sys
import tempfile
import unittest
from unittest import mock

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
import check_unit_times  # noqa: E402

PREFIX = "io.github.yyan115.opentune."


def report(folder: pathlib.Path, times: dict[str, float], tests: dict[str, dict[str, float]] | None = None) -> None:
    """The reports of Gradle for the unit tests of the app, with the seconds of each class and of the tests of some of them."""
    rows = "".join(f'<tr><td><a href="x">{name}</a></td><td class="path">{PREFIX}{name}</td>\n<td>1</td> <td>0</td> <td>0</td>\n'
                   f'<td data-sort-value="{int(seconds * 1000)}">x</td></tr>' for name, seconds in times.items())
    target = folder / "app/build/reports/tests/testDebugUnitTest"
    target.mkdir(parents=True, exist_ok=True)
    (target / "index.html").write_text(f"<table>{rows}</table>", encoding="utf-8")
    for name, of in (tests or {}).items():
        page = "".join(f'<tr><td>{test}</td><td class="path" hidden="">{test}</td>\n<td>1</td> <td>0</td> <td>0</td> <td data-sort-value="{int(seconds * 1000)}">x</td></tr>'
                       for test, seconds in of.items())
        (target / f"{PREFIX}{name}").mkdir()
        (target / f"{PREFIX}{name}" / "index.html").write_text(f"<table>{page}</table>", encoding="utf-8")


# Forty classes of a second in each of the three jobs, so that the speed of each runner can be told.
USUAL = {f"Usual{number:03d}Test": 1.0 for number in range(120)}


class Judge(unittest.TestCase):
    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        self.job_of = {f"{PREFIX}Usual{number:03d}Test": 2 + number // 40 for number in range(80)}
        self.record = self.folder / "record.tsv"
        self.record.write_text(check_unit_times.written({PREFIX + name: seconds for name, seconds in USUAL.items()}), encoding="utf-8")
        lines = ["# a comment", *(f"{job} {name}" for name, job in self.job_of.items())]
        (self.folder / "parts.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")
        (self.folder / "budgets.json").write_text(json.dumps({"unit_tests": {"part_seconds": 60}}), encoding="utf-8")
        for name, path in (("RECORD", self.record), ("PARTS_OF_THE_TESTS", self.folder / "parts.txt"), ("BUDGETS", self.folder / "budgets.json")):
            patcher = mock.patch.object(check_unit_times, name, path)
            patcher.start()
            self.addCleanup(patcher.stop)

    def judge(self, times: dict[str, float], tests: dict[str, dict[str, float]] | None = None) -> tuple[int, str, str]:
        reports = self.folder / "reports"
        shutil.rmtree(reports, ignore_errors=True)
        report(reports, times, tests)
        page = self.folder / "summary"
        page.write_text("", encoding="utf-8")
        with mock.patch.dict(os.environ, {"GITHUB_STEP_SUMMARY": str(page)}), contextlib.redirect_stdout(io.StringIO()) as printed:
            code = check_unit_times.main([str(reports)])
        return code, printed.getvalue(), page.read_text(encoding="utf-8")

    def test_tests_within_the_limit_of_their_job_pass(self):
        code, printed, page = self.judge(USUAL)
        self.assertEqual(0, code, printed)
        self.assertIn("| part 1 of 4 | 1.00 | 40 | 60 |", page)
        self.assertNotIn("::", printed)

    def test_a_slow_runner_is_no_fault_of_the_tests(self):
        # Each job got a runner of another speed.
        speeds = {1: 0.8, 2: 1.4, 3: 1.1}
        code, printed, page = self.judge({name: seconds * speeds[self.job_of.get(PREFIX + name, 1)] for name, seconds in USUAL.items()})
        self.assertEqual(0, code, printed)
        for job, speed in speeds.items():
            self.assertIn(f"| part {job} of 4 | {speed:.2f} | 40 | 60 |", page)

    def test_a_job_over_its_limit_fails_and_names_the_class_that_grew_with_its_slowest_test(self):
        times = {**USUAL, "NewSlowTest": 25.0}
        code, printed, page = self.judge(times, {"NewSlowTest": {"quick": 1.0, "waitsOnTheClock": 24.0}})
        self.assertEqual(1, code)
        self.assertIn("::error title=Time of the unit tests::NewSlowTest took 25.0 s and 0.0 s in the record. Slowest test: waitsOnTheClock 24.0 s.", printed)
        self.assertIn("in part 1 of 4 take more than the 60 s", printed)
        self.assertIn("| NewSlowTest | 25.0 | 0.0 | 1 | waitsOnTheClock 24.0 s |", page)
        # A class that did not grow is no cause and is not named.
        self.assertNotIn("Usual", printed)

    def test_many_small_new_classes_are_over_the_limit_together(self):
        times = {**USUAL, **{f"Small{number:02d}Test": 3.0 for number in range(8)}}
        code, printed, _ = self.judge(times)
        self.assertEqual(1, code)
        self.assertIn("Small00Test", printed)

    def test_a_slow_new_class_within_the_limit_is_named_at_once_and_fails_nothing(self):
        code, printed, _ = self.judge({**USUAL, "NewTest": 9.0})
        self.assertEqual(0, code)
        self.assertIn("::warning title=Time of the unit tests::NewTest took 9.0 s", printed)

    def test_a_class_that_became_much_slower_is_named(self):
        code, printed, _ = self.judge({**USUAL, "Usual000Test": 10.0})
        self.assertEqual(0, code)
        self.assertIn("Usual000Test took 10.0 s and 1.0 s in the record", printed)

    def test_when_every_test_of_the_app_became_slower_by_more_than_a_slow_runner_would_the_limit_holds(self):
        code, printed, _ = self.judge({name: seconds * 2.5 for name, seconds in USUAL.items()})
        self.assertEqual(1, code)
        self.assertIn("take more than the 60 s", printed)

    def test_a_record_that_names_too_few_of_the_classes_is_refused(self):
        with self.assertRaises(SystemExit) as raised:
            self.judge({"NewTest": 1.0})
        self.assertIn("written again", str(raised.exception))

    def test_no_report_fails_and_a_call_without_a_folder_is_refused(self):
        with contextlib.redirect_stdout(io.StringIO()) as printed, contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(1, check_unit_times.main([str(self.folder / "none")]))
            self.assertEqual(2, check_unit_times.main([]))
        self.assertIn("No report", printed.getvalue())

    def test_the_record_is_written_from_the_reports(self):
        report(self.folder / "one", {"ATest": 1.25})
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(0, check_unit_times.main(["--write", str(self.folder / "one")]))
        self.assertEqual({PREFIX + "ATest": 1.2}, check_unit_times.read_record(self.record))


class Wiring(unittest.TestCase):
    def test_the_job_of_the_budgets_judges_the_reports_of_the_parts_of_this_run(self):
        steps = yaml.safe_load((ROOT / ".github" / "workflows" / "check.yml").read_text(encoding="utf-8"))["jobs"]["budgets"]["steps"]
        taken = next(step for step in steps if "unit-test-results-part-" in step.get("run", ""))
        judged = next(step for step in steps if "check_unit_times.py" in step.get("run", ""))
        self.assertIn("gh run download \"$GITHUB_RUN_ID\"", taken["run"])
        self.assertEqual("python3 scripts/check_unit_times.py unit-reports", judged["run"])
        self.assertIn("--dir unit-reports", taken["run"])
        self.assertLess(steps.index(taken), steps.index(judged))
        for step in (taken, judged):
            self.assertEqual("always() && needs.unit-test-parts.result == 'success'", step["if"])

    def test_the_record_of_the_repository_tells_the_speed_of_a_runner_and_the_limit_only_goes_down(self):
        record = check_unit_times.read_record(check_unit_times.RECORD)
        self.assertGreaterEqual(sum(seconds >= check_unit_times.TELLS_SPEED for seconds in record.values()), 2 * check_unit_times.CLASSES_FOR_SPEED)
        limits = json.loads((ROOT / ".github" / "limits.json").read_text(encoding="utf-8"))["limits"]
        self.assertEqual(["down"], [entry["direction"] for entry in limits if entry.get("path") == ["unit_tests", "part_seconds"]])


if __name__ == "__main__":
    unittest.main()
