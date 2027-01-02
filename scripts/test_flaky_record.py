import fnmatch
import json
import os
import pathlib
import shutil
import stat
import subprocess
import sys
import tempfile
import unittest

import yaml

FOLDER = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(FOLDER))
import flaky_record  # noqa: E402

SCRIPT = FOLDER / "flaky_record.py"
NIGHTLY = FOLDER.parent / ".github" / "workflows" / "nightly.yml"

# Stands in for the GitHub command line tool. A list of runs comes from the file GH_RUNS, and a download writes the file of GH_RECORDS for the run.
FAKE_GH = """#!/usr/bin/env bash
echo "$*" >> "$GH_CALLS"
if [ "$1 $2" = "run list" ]; then cat "$GH_RUNS"; exit 0; fi
if [ "$1 $2" = "run download" ]; then
  run="$3"; shift 3; from="$run"
  while [ "$#" -gt 0 ]; do
    if [ "$1" = "--dir" ]; then dir="$2"; fi
    if [ "$1" = "--name" ]; then from="$run.$2"; fi
    shift
  done
  if [ -d "$GH_RECORDS/$from" ]; then mkdir -p "$dir"; cp -r "$GH_RECORDS/$from/." "$dir/"; exit 0; fi
  if [ "$run" = "500" ]; then echo "HTTP 500" >&2; exit 1; fi
  if [ "$run" = "400" ]; then echo "no valid artifacts found to download" >&2; exit 1; fi
  echo "no artifact matches any of the names or patterns provided" >&2; exit 1
fi
exit 1
"""


def record(run: str, sha: str, android: str | None, tests: dict[str, list]) -> dict:
    return {"format": 1, "run": run, "attempt": 1, "sha": sha, "job": "job", "kind": "device" if android else "unit", "android": android, "screen": None,
            "seed": run, "tests": tests}


PASS = ["passed", 1.0]
FAIL = ["failed", 1.0, "java.lang.AssertionError: boom"]


class Analysis(unittest.TestCase):
    def rows(self, *records: dict) -> dict:
        return {row.name: row for row in flaky_record.analyze(list(records))}

    def test_a_test_that_failed_and_passed_on_the_same_commit_is_flaky(self):
        rows = self.rows(record("1", "aaa", "29", {"a.A#t": FAIL}), record("1", "aaa", "33", {"a.A#t": PASS}), record("1", "aaa", "36", {"a.A#t": PASS}))
        self.assertEqual(("flaky", 1, 3, 1, ["29"]), (rows["a.A#t"].kind, rows["a.A#t"].failed, rows["a.A#t"].total, rows["a.A#t"].runs, rows["a.A#t"].places))

    def test_a_test_that_failed_every_time_on_its_commits_is_broken(self):
        rows = self.rows(record("1", "aaa", "29", {"a.A#t": FAIL}), record("1", "aaa", "33", {"a.A#t": FAIL}), record("2", "bbb", "29", {"a.A#t": FAIL}))
        self.assertEqual(("broken", 3, ["29", "33"], 2), (rows["a.A#t"].kind, rows["a.A#t"].failed, rows["a.A#t"].places, rows["a.A#t"].runs))

    def test_a_test_that_passed_on_another_commit_only_is_broken_on_the_commit_that_it_failed_on(self):
        rows = self.rows(record("1", "aaa", "29", {"a.A#t": PASS}), record("2", "bbb", "29", {"a.A#t": FAIL}))
        self.assertEqual("broken", rows["a.A#t"].kind)

    def test_a_test_that_is_flaky_on_one_commit_and_broken_on_another_is_named_so(self):
        rows = self.rows(record("1", "aaa", "29", {"a.A#t": FAIL}), record("1", "aaa", "33", {"a.A#t": PASS}), record("2", "bbb", "29", {"a.A#t": FAIL}))
        self.assertEqual("flaky and broken", rows["a.A#t"].kind)

    def test_a_skipped_result_is_not_a_pass_and_a_test_that_never_failed_is_left_out(self):
        rows = self.rows(record("1", "aaa", "29", {"a.A#t": FAIL, "a.A#u": PASS}), record("1", "aaa", "33", {"a.A#t": ["skipped", 0]}))
        self.assertEqual(["a.A#t"], list(rows))
        self.assertEqual("broken", rows["a.A#t"].kind)

    def test_a_unit_test_is_named_unit_and_the_failures_that_come_most_often_come_first(self):
        rows = flaky_record.analyze([record("1", "aaa", None, {"a.A#one": FAIL, "a.A#two": FAIL}), record("2", "bbb", None, {"a.A#two": FAIL})])
        self.assertEqual(["a.A#two", "a.A#one"], [row.name for row in rows])
        self.assertEqual(["unit"], rows[0].places)

    def test_the_table_names_the_versions_the_runs_and_the_last_failure(self):
        records = [record("5", "aaa", "29", {"io.github.yyan115.opentune.A#t": ["failed", 1, "a | b"]}), record("5", "aaa", "33", {"io.github.yyan115.opentune.A#t": PASS})]
        text = flaky_record.render(flaky_record.analyze(records), ["5", "4"], records)
        self.assertIn("| A#t | flaky | 1 of 2 | 1 | 29 | run 5: a \\| b |", text)
        self.assertIn("1 run with 2 records of jobs: 5.", text)
        self.assertIn("No record of the runs 4.", text)

    def test_a_window_without_a_failure_says_so(self):
        text = flaky_record.render([], [], [record("1", "aaa", "29", {"a.A#t": PASS})])
        self.assertIn("No test failed in these runs.", text)


class Reader(unittest.TestCase):
    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        self.records = self.folder / "records"
        self.records.mkdir()

    def write_record(self, run: str, name: str, found: dict) -> None:
        (self.records / run / name).mkdir(parents=True, exist_ok=True)
        (self.records / run / name / "record.json").write_text(json.dumps(found), encoding="utf-8")

    def run_script(self, runs: list[dict], *options: str, offline: bool = False):
        gh = self.folder / "bin" / "gh"
        gh.parent.mkdir(exist_ok=True)
        gh.write_text(FAKE_GH, encoding="utf-8")
        gh.chmod(gh.stat().st_mode | stat.S_IEXEC)
        (self.folder / "runs.json").write_text(json.dumps(runs), encoding="utf-8")
        calls = self.folder / "calls.txt"
        calls.write_text("", encoding="utf-8")
        summary = self.folder / "summary.md"
        environment = {**os.environ, "PATH": f"{gh.parent}:{os.environ['PATH']}", "GH_RUNS": str(self.folder / "runs.json"), "GH_RECORDS": str(self.records),
                       "GH_CALLS": str(calls), "GITHUB_STEP_SUMMARY": str(summary), "GITHUB_REPOSITORY": "owner/app", "ASK_AGAIN_PAUSE": "0"}
        done = subprocess.run([sys.executable, str(SCRIPT), *options], capture_output=True, text=True, env=environment)
        return done, calls.read_text(encoding="utf-8").splitlines(), summary.read_text(encoding="utf-8") if summary.exists() else ""

    def test_the_last_runs_that_were_not_cancelled_are_read_and_the_table_goes_to_the_summary(self):
        runs = [{"databaseId": 40, "conclusion": "cancelled"}, {"databaseId": 30, "conclusion": "failure"}, {"databaseId": 20, "conclusion": "success"},
                {"databaseId": 10, "conclusion": "failure"}]
        self.write_record("30", "test-record-android-29", record("30", "aaa", "29", {"a.A#t": FAIL}))
        self.write_record("20", "test-record-android-29", record("20", "aaa", "29", {"a.A#t": PASS}))
        self.write_record("10", "test-record-android-29", record("10", "zzz", "29", {"a.A#t": PASS}))
        done, calls, summary = self.run_script(runs, "--runs", "2")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn("| a.A#t | flaky | 1 of 2 | 1 | 29 | run 30: java.lang.AssertionError: boom |", done.stdout)
        self.assertIn("### Failed and flaky tests of the last 2 nightly runs", summary)
        downloads = [call for call in calls if call.startswith("run download")]
        # A run without the one artifact of all records gives them one by one.
        self.assertEqual(["run download 30 --name", "run download 30 --pattern", "run download 20 --name", "run download 20 --pattern"],
                         [" ".join(call.split()[:4]) for call in downloads])
        self.assertIn("--name night-records ", downloads[0])
        self.assertIn("--pattern test-record-* ", downloads[1])
        self.assertIn("--workflow nightly.yml --branch main --status completed", calls[0])
        self.assertIn("--repo owner/app", calls[0])

    def test_the_run_that_has_not_ended_is_read_first_and_once(self):
        self.write_record("50", "test-record-unit", record("50", "aaa", None, {"a.A#t": FAIL}))
        self.write_record("30", "test-record-unit", record("30", "aaa", None, {"a.A#t": PASS}))
        done, calls, _ = self.run_script([{"databaseId": 30, "conclusion": "success"}, {"databaseId": 50, "conclusion": "success"}], "--runs", "5", "--current", "50")
        self.assertEqual(["run download 50", "run download 30", "run download 30"], [" ".join(call.split()[:3]) for call in calls if call.startswith("run download")])
        self.assertIn("2 runs with 2 records", done.stdout)

    def test_an_earlier_run_gives_all_of_its_records_with_one_download(self):
        for part in ("1", "2"):
            self.write_record("30.night-records", f"test-record-android-29-part-{part}", record("30", "aaa", "29", {f"a.A#t{part}": FAIL}))
        done, calls, _ = self.run_script([{"databaseId": 30, "conclusion": "failure"}], "--runs", "1")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertEqual(1, len([call for call in calls if call.startswith("run download")]))
        self.assertIn("1 run with 2 records", done.stdout)
        self.assertIn("| a.A#t2 | broken | 1 of 1 |", done.stdout)

    def test_the_run_that_calls_the_script_is_read_job_by_job_and_its_records_are_kept_for_the_one_artifact(self):
        self.write_record("50", "test-record-unit", record("50", "aaa", None, {"a.A#t": FAIL}))
        # An artifact of an earlier attempt of the run would lack what ran again.
        self.write_record("50.night-records", "test-record-unit", record("50", "aaa", None, {"a.A#old": FAIL}))
        keep = self.folder / "keep"
        done, calls, _ = self.run_script([], "--runs", "1", "--current", "50", "--keep", str(keep))
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertNotIn("--name", " ".join(calls))
        self.assertNotIn("a.A#old", done.stdout)
        self.assertEqual(["test-record-unit/record.json"], [path.relative_to(keep).as_posix() for path in sorted(keep.rglob("*.json"))])

    def test_a_run_without_records_is_named_and_does_not_fail_the_script(self):
        self.write_record("30", "test-record-unit", record("30", "aaa", None, {"a.A#t": PASS}))
        done, _, _ = self.run_script([{"databaseId": 30, "conclusion": "success"}, {"databaseId": 20, "conclusion": "success"}], "--runs", "2")
        self.assertEqual(0, done.returncode)
        self.assertIn("No record of the runs 20.", done.stdout)

    def test_a_run_whose_artifacts_have_expired_is_a_run_without_records(self):
        self.write_record("30", "test-record-unit", record("30", "aaa", None, {"a.A#t": PASS}))
        done, _, _ = self.run_script([{"databaseId": 30, "conclusion": "success"}, {"databaseId": 400, "conclusion": "success"}], "--runs", "2")
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("No record of the runs 400.", done.stdout)

    def test_a_download_of_an_earlier_run_that_fails_leaves_the_records_of_this_run_to_be_kept(self):
        self.write_record("50", "test-record-unit", record("50", "aaa", None, {"a.A#t": FAIL}))
        keep = self.folder / "keep"
        done, _, _ = self.run_script([{"databaseId": 500, "conclusion": "success"}], "--runs", "2", "--current", "50", "--keep", str(keep))
        self.assertEqual(1, done.returncode, done.stdout)
        self.assertEqual(["test-record-unit/record.json"], [path.relative_to(keep).as_posix() for path in sorted(keep.rglob("*.json"))])

    def test_an_answer_of_github_that_is_an_error_fails_the_script_with_a_message(self):
        done, calls, _ = self.run_script([{"databaseId": 500, "conclusion": "success"}], "--runs", "1")
        self.assertEqual(1, done.returncode)
        downloads = [call for call in calls if call.startswith("run download")]
        # The same download is asked again, and the records are not asked for one by one instead.
        self.assertEqual((3, 1), (len(downloads), len(set(downloads))), "An error is no run without the artifact")
        self.assertIn("::error::The records of run 500 could not be downloaded: HTTP 500", done.stdout + done.stderr)

    def test_the_records_of_a_folder_are_read_without_github_and_a_file_that_is_no_record_is_left_out(self):
        self.write_record("30", "unit", record("30", "aaa", None, {"a.A#t": FAIL}))
        (self.records / "other.json").write_text("not json", encoding="utf-8")
        (self.records / "list.json").write_text("[1]", encoding="utf-8")
        done, calls, summary = self.run_script([], "--records", str(self.records))
        self.assertEqual([], calls)
        self.assertIn("| a.A#t | broken | 1 of 1 | 1 | unit |", done.stdout)
        self.assertIn("other.json is no JSON", done.stdout)
        self.assertIn("### Failed and flaky tests\n", summary)


class Nightly(unittest.TestCase):
    def test_every_job_that_runs_tests_keeps_a_record_for_90_days_and_the_last_job_prints_the_table(self):
        jobs = yaml.safe_load(NIGHTLY.read_text(encoding="utf-8"))["jobs"]
        for key in ("device", "large-queues", "unit-tests", "long-runs"):
            steps = jobs[key]["steps"]
            writers = [step for step in steps if "scripts/record_tests.py" in step.get("run", "")]
            uploads = [step for step in steps if step.get("uses", "").startswith("actions/upload-artifact") and str(step["with"]["name"]).startswith("test-record-")]
            self.assertEqual(1, len(writers), key)
            self.assertEqual(1, len(uploads), key)
            self.assertEqual("always()", writers[0]["if"])
            self.assertEqual("always()", uploads[0]["if"])
            self.assertEqual(90, uploads[0]["with"]["retention-days"])
        last = jobs["flaky-tests"]
        self.assertEqual("always()", last["if"])
        # It waits for every job that runs tests, so that the table holds the records of this night.
        self.assertLessEqual({"device", "large-queues", "unit-tests", "long-runs", "generated-cases"}, set(last["needs"]))
        self.assertIn("scripts/flaky_record.py", str(last["steps"]))
        self.assertEqual("read", last["permissions"]["actions"])

    def test_the_records_of_the_night_are_kept_together_for_the_next_nights(self):
        steps = yaml.safe_load(NIGHTLY.read_text(encoding="utf-8"))["jobs"]["flaky-tests"]["steps"]
        keep = next(step for step in steps if str(step.get("uses", "")).startswith("actions/upload-artifact@"))
        self.assertEqual(flaky_record.TOGETHER, keep["with"]["name"])
        self.assertFalse(fnmatch.fnmatchcase(flaky_record.TOGETHER, flaky_record.PATTERN), "The records would be downloaded twice")
        self.assertEqual(("always()", 90), (keep["if"], keep["with"]["retention-days"]))
        self.assertIn(f"--keep {keep['with']['path'].rstrip('/')}", str(steps))


if __name__ == "__main__":
    unittest.main()
