import contextlib
import io
import json
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

FOLDER = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(FOLDER))
import tests_by_version  # noqa: E402

SCRIPT = FOLDER / "tests_by_version.py"
PACKAGE = tests_by_version.PACKAGE


def results(folder: pathlib.Path, *cases: tuple[str, str, str]) -> None:
    """A result file as scripts/run_tests_with_adb.py writes it, with a class, a method and passed, skipped or failed for each case."""
    inner = {"passed": "", "skipped": "<skipped>why</skipped>", "failed": "<failure>why</failure>"}
    lines = [f'<testcase classname="{PACKAGE}{name}" name="{method}" time="1.0">{inner[kind]}</testcase>' for name, method, kind in cases]
    target = folder / "shard-results/0/androidTest-results/connected/TEST-emulator.xml"
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(f"<testsuites><testsuite>{''.join(lines)}</testsuite></testsuites>", encoding="utf-8")


def plan(versions: list[str], tests: list[str], *jobs: tuple[str, list[str]]) -> dict:
    return {"versions": versions, "tests": [PACKAGE + test for test in tests],
            "jobs": [{"api": api, "tests": [PACKAGE + test for test in asked]} for api, asked in jobs]}


class Note(unittest.TestCase):
    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)

    def note(self, *asked: str) -> subprocess.CompletedProcess:
        return subprocess.run([sys.executable, str(SCRIPT), "note", "33", *(PACKAGE + test for test in asked)], cwd=self.folder, capture_output=True, text=True)

    def test_a_test_that_passed_or_failed_is_not_noted_and_no_file_is_written(self):
        results(self.folder, ("ATest", "a", "passed"), ("ATest", "b", "failed"))
        self.assertEqual(0, self.note("ATest#a", "ATest#b").returncode)
        self.assertFalse((self.folder / "ran").exists())

    def test_a_test_that_an_assumption_skipped_and_one_without_a_result_are_noted(self):
        results(self.folder, ("ATest", "a", "skipped"), ("ATest", "a", "skipped"), ("ATest", "c", "passed"))
        self.assertEqual(0, self.note("ATest#a", "ATest#b", "ATest#c").returncode)
        self.assertEqual(f"33\t{PACKAGE}ATest#a\tskipped by an assumption\n33\t{PACKAGE}ATest#b\tno result\n",
                         (self.folder / "ran/ran.tsv").read_text(encoding="utf-8"))

    def test_the_cases_of_the_parameters_and_the_shares_are_those_of_their_method(self):
        results(self.folder, ("ATest", "p[one]", "skipped"), ("ATest", "p[two]", "passed"))
        self.assertEqual(0, self.note("ATest#p@1of2").returncode)
        self.assertFalse((self.folder / "ran").exists())


class Judge(unittest.TestCase):
    def rows(self, *notes: tuple[str, str, str]) -> list[str]:
        return [f"{api}\t{PACKAGE}{test}\t{reason}" for api, test, reason in notes]

    def never(self, planned: dict, *notes: tuple[str, str, str]) -> dict:
        found = tests_by_version.never_ran(planned, self.rows(*notes))
        return {test.removeprefix(PACKAGE): reasons for test, reasons in found.items()}

    def test_a_test_that_ran_in_one_job_of_a_version_ran_on_it(self):
        planned = plan(["33", "34"], ["ATest#p"], ("33", ["ATest#p@1of2"]), ("33", ["ATest#p@2of2"]), ("34", ["ATest#p"]))
        self.assertEqual({}, self.never(planned, ("33", "ATest#p", "skipped by an assumption")))
        self.assertEqual({"ATest#p": {"33": "skipped by an assumption"}},
                         self.never(planned, ("33", "ATest#p", "skipped by an assumption"), ("33", "ATest#p", "skipped by an assumption")))

    def test_a_version_that_no_job_was_to_run_a_test_on_is_kept_off_by_sdk_suppress(self):
        planned = plan(["29", "34"], ["ATest#a", "ATest#usb"], ("29", ["ATest#a"]), ("34", ["ATest#a", "ATest#usb"]))
        self.assertEqual({"ATest#usb": {"29": "@SdkSuppress"}}, self.never(planned))

    def test_the_summary_names_every_version_on_which_a_test_never_ran(self):
        planned = plan(["29", "30", "34"], ["ATest#a", "ATest#usb"], ("29", ["ATest#a"]), ("30", ["ATest#a"]), ("34", ["ATest#a", "ATest#usb"]))
        text = tests_by_version.summary(planned, tests_by_version.never_ran(planned, self.rows(("30", "ATest#a", "skipped by an assumption"))))
        self.assertIn("The run covered Android 29, 30, 34. 2 of the 2 new or changed device tests never ran on some of these versions.", text)
        self.assertIn("| ATest#a | 30 | skipped by an assumption |", text)
        self.assertIn("| ATest#usb | 29, 30 | @SdkSuppress |", text)
        complete = plan(["29"], ["ATest#a"], ("29", ["ATest#a"]))
        self.assertEqual("The run was asked for Android 29 only.\nEvery one of the 1 new or changed device tests ran on Android 29.\n",
                         tests_by_version.summary(complete, {}))

    def judge(self, planned: dict, *notes: tuple[str, str, str]) -> tuple[int, str, str]:
        folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, folder, True)
        (folder / "new-tests-plan").mkdir()
        (folder / "new-tests-plan" / tests_by_version.PLAN).write_text(json.dumps(planned), encoding="utf-8")
        for number, row in enumerate(self.rows(*notes)):
            (folder / f"new-tests-ran-{number}").mkdir()
            (folder / f"new-tests-ran-{number}" / "ran.tsv").write_text(row + "\n", encoding="utf-8")
        page = folder / "summary"
        with mock.patch.dict(os.environ, {"GITHUB_STEP_SUMMARY": str(page)}), contextlib.redirect_stdout(io.StringIO()) as printed:
            code = tests_by_version.judge(folder)
        return code, printed.getvalue(), page.read_text(encoding="utf-8")

    def test_a_skip_and_a_suppressed_test_are_named_and_fail_nothing(self):
        planned = plan(["29", "34"], ["ATest#a", "ATest#usb"], ("29", ["ATest#a"]), ("34", ["ATest#a", "ATest#usb"]))
        code, printed, page = self.judge(planned, ("29", "ATest#a", "skipped by an assumption"))
        self.assertEqual(0, code)
        self.assertNotIn("::error", printed)
        self.assertIn("| ATest#a | 29 | skipped by an assumption |", page)
        self.assertIn("| ATest#usb | 29 | @SdkSuppress |", page)

    def test_a_test_without_a_result_on_a_version_fails(self):
        planned = plan(["29", "34"], ["ATest#a"], ("29", ["ATest#a"]), ("34", ["ATest#a"]))
        code, printed, _ = self.judge(planned, ("34", "ATest#a", "no result"))
        self.assertEqual(1, code)
        self.assertIn("::error::ATest#a has no result on Android 34", printed)

    def test_a_folder_without_the_plan_fails(self):
        folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, folder, True)
        with contextlib.redirect_stdout(io.StringIO()) as printed:
            self.assertEqual(1, tests_by_version.judge(folder))
        self.assertIn("::error::", printed.getvalue())

    def test_a_wrong_call_is_refused(self):
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(2, tests_by_version.main([]))
            self.assertEqual(2, tests_by_version.main(["note", "33"]))


if __name__ == "__main__":
    unittest.main()
