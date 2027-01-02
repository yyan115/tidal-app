import contextlib
import datetime
import io
import json
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

import yaml

FOLDER = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(FOLDER))
import check_job_times  # noqa: E402
TESTS = FOLDER / "check_test_times.py"
JOBS = FOLDER / "check_job_times.py"

BUDGETS = {
    "check_minutes": 10,
    "job_minutes": {"Build and lint": 9, "Build for device tests": 5, "Android * device tests, part * of 4": 9, "Android * device tests": 2},
    "waits_for": {"Android * device tests, part * of 4": "Build for device tests"},
    "service_steps": {"Restore the cache": {"counted_seconds": 60, "limit_seconds": 300},
                      "Install of the emulator and its system image": {"counted_seconds": 90, "limit_seconds": 300}},
    "test_seconds": 40,
    "tests": {"a.Long#slow": {"seconds": 120, "reason": "test"}, "a.Matrix#rows": {"seconds": 60, "reason": "test"}},
}


def result_file(folder: pathlib.Path, cases: dict[str, float], name: str = "TEST-a.xml") -> None:
    rows = "".join(f'<testcase name="{n.split("#")[1]}" classname="{n.split("#")[0]}" time="{t}"/>' for n, t in cases.items())
    folder.mkdir(parents=True, exist_ok=True)
    (folder / name).write_text(f'<?xml version="1.0"?><testsuite>{rows}</testsuite>')


def job(name: str, start: str, end: str | None, conclusion: str | None = "success", steps: list | None = None, created: str | None = None,
        **moments: str) -> dict:
    """A job as GitHub lists it, with the moments that it wrote into its log."""
    listed = {"name": name, "created_at": f"2026-12-14T10:{created or start}Z", "started_at": f"2026-12-14T10:{start}Z",
              "completed_at": f"2026-12-14T10:{end}Z" if end else None, "status": "completed" if end else "in_progress", "conclusion": conclusion,
              "steps": steps or []}
    if moments:
        listed["moments"] = {key: f"2026-12-14T10:{at}Z" for key, at in moments.items()}
    return listed


def step(name: str, start: str, end: str) -> dict:
    return {"name": name, "started_at": f"2026-12-14T10:{start}Z", "completed_at": f"2026-12-14T10:{end}Z"}


BUILD = "Build for device tests"
PART = "Android 29 device tests, part 4 of 4"
# A job that asked for the build cache at 00:40, had its emulator ready at 02:40, and got the cache of a build job that had no runner until 06:00. Its
# tests started at 09:30. With the cache at once the build would have ended at 01:10, so the tests lost the time from 02:40 to 09:30.
LATE_BUILD = {"apps_asked": "00:40", "apps_came": "09:00", "build_ended": "09:30", "tests_ready": "02:40"}
# The answers of a gh that does not know the option for the colours of a log. It has the lists of the jobs and the logs in the folder of FAKE_GH.
FAKE_GH = """#!/usr/bin/env python3
import os, pathlib, sys
if "--allow-escape-sequences" in sys.argv:
    sys.exit("unknown flag: --allow-escape-sequences")
address = next(word for word in sys.argv if word.startswith("repos/"))
file = pathlib.Path(os.environ["FAKE_GH"]) / address.split("?")[0].replace("/", "_")
if not file.exists():
    sys.exit("HTTP 404: Not Found")
print(file.read_text())
"""


class Times(unittest.TestCase):
    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        self.budgets = self.folder / "budgets.json"
        self.budgets.write_text(json.dumps(BUDGETS))

    def check_tests(self, cases: dict[str, float]):
        result_file(self.folder / "results" / "0", cases)
        return subprocess.run([sys.executable, str(TESTS), str(self.folder / "results"), str(self.budgets)], capture_output=True, text=True)

    def check_jobs(self, jobs: list[dict], environment: dict | None = None):
        path = self.folder / "jobs.txt"
        path.write_text("\n".join(json.dumps(item) for item in jobs))
        return subprocess.run([sys.executable, str(JOBS), str(path), str(self.budgets)], capture_output=True, text=True,
                              env={"PATH": "/usr/bin:/bin", **(environment or {})})

    def test_tests_within_their_budgets_pass(self):
        done = self.check_tests({"a.Short#one": 39.0, "a.Long#slow": 119.0, "a.Matrix#rows[Search]": 59.0})
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("a.Long#slow", done.stdout)

    def test_a_test_over_the_budget_of_every_test_fails_by_name(self):
        done = self.check_tests({"a.Short#one": 41.0, "a.Short#two": 3.0})
        self.assertEqual(done.returncode, 1)
        self.assertIn("::error::a.Short#one took 41.0 s, over its budget of 40 s", done.stdout)
        self.assertNotIn("a.Short#two took", done.stdout)

    def test_a_named_test_and_each_of_its_parameters_keep_their_own_budget(self):
        done = self.check_tests({"a.Long#slow": 121.0, "a.Matrix#rows[Search]": 61.0})
        self.assertEqual(done.returncode, 1)
        self.assertIn("a.Long#slow took 121.0 s, over its budget of 120 s", done.stdout)
        self.assertIn("a.Matrix#rows[Search] took 61.0 s, over its budget of 60 s", done.stdout)

    def test_a_budget_for_one_parameter_does_not_give_it_more_than_the_budget_of_its_test(self):
        self.budgets.write_text(json.dumps({**BUDGETS, "tests": {**BUDGETS["tests"], "a.Matrix#rows[Search]": {"seconds": 100, "reason": "test"},
                                                                "a.Matrix#rows[Home]": {"seconds": 20, "reason": "test"}}}))
        done = self.check_tests({"a.Matrix#rows[Search]": 61.0, "a.Matrix#rows[Home]": 21.0})
        self.assertEqual(done.returncode, 1)
        self.assertIn("a.Matrix#rows[Search] took 61.0 s, over its budget of 60 s", done.stdout)
        self.assertIn("a.Matrix#rows[Home] took 21.0 s, over its budget of 20 s", done.stdout)

    def test_a_run_without_results_fails(self):
        (self.folder / "results").mkdir()
        done = subprocess.run([sys.executable, str(TESTS), str(self.folder / "results"), str(self.budgets)], capture_output=True, text=True)
        self.assertEqual(done.returncode, 1)
        self.assertIn("No test results", done.stderr)

    def test_jobs_within_their_budgets_pass_and_every_step_is_listed(self):
        done = self.check_jobs([job("Build and lint", "00:00", "08:00", steps=[{"name": "Build", "started_at": "2026-12-14T10:01:00Z", "completed_at": "2026-12-14T10:06:00Z"}]),
                          job("Android 36 device tests, part 2 of 4", "00:10", "09:00"), job("Android 36 device tests", "09:05", "09:20"),
                          job("Time budgets", "09:21", None)])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("The check took 9.2 min without its waits for runners", done.stdout)
        self.assertIn("| &nbsp;&nbsp;Build | 300 s |", done.stdout)

    def test_a_job_over_its_budget_is_named_and_fails_nothing(self):
        done = self.check_jobs([job("Android 29 device tests, part 4 of 4", "00:00", "09:30")])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("::notice title=Over the budget in this run::Android 29 device tests, part 4 of 4 took 9.5 min, over its budget of 9 min", done.stdout)

    def test_a_budget_that_fits_the_names_of_several_jobs_gives_none_of_them_more_time(self):
        for order in ({"Build*": 10, **BUDGETS["job_minutes"]}, {**BUDGETS["job_minutes"], "Build*": 10}):
            self.budgets.write_text(json.dumps({**BUDGETS, "job_minutes": order}))
            done = self.check_jobs([job("Build and lint", "00:00", "09:30"), job("Build of another kind", "00:00", "09:30")])
            self.assertEqual(done.returncode, 0, done.stdout)
            self.assertIn("::notice title=Over the budget in this run::Build and lint took 9.5 min, over its budget of 9 min", done.stdout)
            self.assertNotIn("::Build of another kind", done.stdout)

    def run_attempt(self, attempts: list[list[dict]], logs: dict[int, str] | None = None, first: list[list[dict]] | None = None):
        """Runs the check as the last attempt of a run on GitHub. The gh tool is a script that answers from files. It answers the first listings of the
        jobs from first, one after the other, as GitHub does while it has yet to list a job as ended."""
        answers = self.folder / "answers"
        answers.mkdir()
        for number, jobs in enumerate(attempts, 1):
            (answers / f"attempts-{number}").write_text("\n".join(json.dumps(item) for item in jobs))
        for number, log in (logs or {}).items():
            (answers / f"log-{number}").write_text(log)
        for number, jobs in enumerate(first or [], 1):
            (answers / f"first-{number}").write_text("\n".join(json.dumps(item) for item in jobs))
        tool = self.folder / "gh"
        tool.write_text(f'''#!/bin/sh
for word; do case "$word" in
  */attempts/*) echo . >> "{answers}/listings"; late="{answers}/first-$(wc -l < "{answers}/listings" | tr -d ' ')"
    if [ -f "$late" ]; then cat "$late"; else cat "{answers}/attempts-$(echo "$word" | sed 's#.*attempts/\\([0-9]*\\)/.*#\\1#')" || exit 1; fi ;;
  */logs) cat "{answers}/log-$(echo "$word" | sed 's#.*jobs/\\([0-9]*\\)/.*#\\1#')" 2> /dev/null || echo "No moments." ;;
esac; done
''')
        tool.chmod(0o755)
        summary = self.folder / "summary.md"
        root = self.folder / "repository"
        shutil.copytree(FOLDER, root / "scripts", ignore=shutil.ignore_patterns("__pycache__"))
        (root / ".github").mkdir()
        (root / ".github" / "time-budgets.json").write_text(json.dumps(BUDGETS))
        done = subprocess.run([sys.executable, str(root / "scripts" / "check_job_times.py")], capture_output=True, text=True,
                              env={"PATH": f"{self.folder}:/usr/bin:/bin", "GITHUB_REPOSITORY": "o/r", "GITHUB_RUN_ID": "1", "GITHUB_RUN_ATTEMPT": str(len(attempts)),
                                   "GITHUB_STEP_SUMMARY": str(summary), "ASK_AGAIN_PAUSE": "0"})
        return done, summary.read_text() if summary.exists() else ""

    # GitHub answered with 502 and listed a job that had ended as running, and the night was red for it.
    def test_jobs_that_github_refuses_by_the_hundred_are_listed_by_fifty(self):
        tool = self.folder / "gh"
        calls = self.folder / "calls"
        tool.write_text(f'''#!/bin/sh
for word; do case "$word" in
  *per_page=100) echo "$word" >> "{calls}"; echo "HTTP 502: Server Error" >&2; exit 1 ;;
  *per_page=50) echo "$word" >> "{calls}"; echo '{{"name": "Build and lint"}}' ;;
esac; done
''')
        tool.chmod(0o755)
        with mock.patch.dict(os.environ, {"PATH": f"{self.folder}:/usr/bin:/bin"}):
            found = check_job_times.listed("o/r", "1", 2)
        self.assertEqual([{"name": "Build and lint"}], found)
        self.assertEqual(["per_page=100", "per_page=50"], [line.split("?")[1] for line in calls.read_text().split()])

    def test_a_job_that_github_still_lists_as_running_is_listed_again(self):
        ended = {**job("Build and lint", "00:00", "05:00"), "id": 1}
        running = {**ended, "status": "in_progress", "conclusion": None, "completed_at": None}
        done, summary = self.run_attempt([[ended]], first=[[running], [running]])
        self.assertEqual(done.returncode, 0, done.stdout + done.stderr)
        self.assertNotIn("has not ended", done.stdout)
        self.assertIn("**Build and lint**", summary)

    def test_a_job_that_github_keeps_listing_as_running_fails_the_check(self):
        running = {**job("Build and lint", "00:00", "05:00"), "id": 1, "status": "in_progress", "conclusion": None, "completed_at": None}
        other = {**job("Release scripts", "00:00", "01:00"), "id": 2}
        done, _ = self.run_attempt([[running, other]])
        self.assertEqual(done.returncode, 1, done.stdout + done.stderr)
        self.assertIn("::error::Build and lint has not ended", done.stdout)

    def test_a_job_that_was_over_its_budget_in_an_earlier_attempt_is_named_after_it_passed(self):
        first = [{**job("Build and lint", "00:00", "09:48"), "id": 1}, {**job("Android 36 device tests", "09:50", "10:00"), "id": 2}]
        second = [{**job("Build and lint", "20:00", "26:00"), "id": 3}, {**job("Android 36 device tests", "26:05", "26:15"), "id": 4}]
        done, summary = self.run_attempt([first, second])
        self.assertEqual(done.returncode, 0, done.stdout + done.stderr)
        text = "Build and lint took 9.8 min in attempt 1, over its budget of 9 min"
        self.assertIn(f"::warning title=Over the budget before::{text}", done.stdout)
        self.assertIn(f"Over the budget in an earlier attempt of this run:\n\n- {text}\n", summary)

    def test_an_earlier_attempt_within_the_budgets_is_not_named(self):
        # The device job of the first attempt waited for a build job that had no runner, which is no time of its own.
        first = [{**job("Build for device tests", "06:00", "09:00", created="00:00"), "id": 1},
                 {**job("Android 29 device tests, part 4 of 4", "00:30", "11:30", created="00:00", conclusion="failure"), "id": 2}]
        again = [{**job("Build for device tests", "06:00", "09:00", created="20:00"), "id": 3},
                 {**job("Android 29 device tests, part 4 of 4", "20:10", "26:00", created="20:00"), "id": 4}]
        told = "".join(f"2026-12-14T10:09:31.0Z Moment of the job: {name} 2026-12-14T10:{at}Z\n" for name, at in LATE_BUILD.items())
        done, summary = self.run_attempt([first, again], {2: told})
        self.assertEqual(done.returncode, 0, done.stdout + done.stderr)
        self.assertNotIn("earlier attempt", summary)
        self.assertNotIn("::warning", done.stdout)

    def test_a_whole_check_over_its_budget_is_named_when_each_job_is_within_its_own(self):
        done = self.check_jobs([job("Build and lint", "00:00", "05:00"), job("Android 33 device tests, part 1 of 4", "02:00", "10:30")])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("The check took 10.5 min without its waits for runners, over its budget of 10 min", done.stdout)

    def test_the_waits_for_runners_are_not_counted(self):
        # The device jobs wait 20 min for runners that other runs hold, and the result job comes when they end.
        done = self.check_jobs([job("Build and lint", "01:00", "07:00", created="00:00"),
                                job("Android 36 device tests, part 1 of 4", "20:00", "29:00", created="00:00"),
                                job("Android 36 device tests", "29:10", "29:20", created="29:05")])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("The check took 9.2 min without its waits for runners, and 29.3 min from its start to its end", done.stdout)

    def test_the_time_from_the_start_to_the_end_and_the_waits_for_runners_have_lines_of_their_own(self):
        done = self.check_jobs([job("Build and lint", "01:00", "07:00", created="00:00"),
                                job("Android 36 device tests, part 1 of 4", "20:00", "29:00", created="00:00"),
                                job("Fix tests on the code of main", "00:00", "00:00", "skipped"),
                                job("Android 36 device tests", "29:10", "29:20", created="29:05"),
                                job("Time budgets", "30:00", None, None, created="29:21")])
        self.assertEqual(done.returncode, 0, done.stdout)
        # The job that reads the times waited for a runner as well, and the run is not over before it has one.
        self.assertIn("| Start to end | 30.0 min |", done.stdout)
        self.assertIn("| Longest wait for a runner | 20.0 min, Android 36 device tests, part 1 of 4 |", done.stdout)
        self.assertIn("| Waits for runners, all jobs | 21.7 min, 4 jobs |", done.stdout)

    def test_a_long_wait_for_runners_fails_nothing(self):
        done = self.check_jobs([job("Build and lint", "50:00", "55:00", created="00:00")])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("| Start to end | 55.0 min |", done.stdout)

    def test_the_wait_of_a_run_of_only_the_failed_jobs_is_that_of_the_new_jobs(self):
        old = job("Android 33 device tests, part 1 of 4", "00:00", "08:00", created="40:00")
        done = self.check_jobs([old, job("Android 33 device tests, part 4 of 4", "42:00", "49:00", created="40:00"), job("Time budgets", "49:30", None, None, created="49:01")])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("| Start to end | 9.5 min |", done.stdout)
        self.assertIn("| Longest wait for a runner | 2.0 min, Android 33 device tests, part 4 of 4 |", done.stdout)

    def test_the_time_that_the_wait_for_the_build_cache_took_from_the_tests_is_not_counted(self):
        done = self.check_jobs([job(BUILD, "06:00", "09:00", created="00:00"), job(PART, "00:30", "11:30", created="00:00", **LATE_BUILD)])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn(f"| **{PART}** | 4.2 min | 9 min |", done.stdout)
        self.assertIn("Not counted: Wait for the build | 410 s |", done.stdout)
        # The tests follow the build job, so the whole check holds its 3 minutes and the 2.5 minutes from the cache to the end of the job.
        self.assertIn("The check took 5.5 min without its waits for runners", done.stdout)

    def test_the_wait_of_the_last_job_of_the_unit_tests_for_the_coverage_of_the_others_is_not_counted(self):
        first, second, third = (f"Unit tests, part {part} of 4" for part in (1, 2, 4))
        parts = {"Unit tests, part * of 4": 7}
        self.budgets.write_text(json.dumps({**BUDGETS, "job_minutes": parts, "waits_for": {"Unit tests, part * of 4": "Unit tests, part [123] of 4"}}))
        # The second part ends last, so the last job waited for it.
        jobs = [job(first, "00:10", "06:10", created="00:00"), job(second, "00:10", "07:10", created="00:00"),
                job(third, "00:10", "07:40", created="00:00", coverage_asked="03:10", coverage_came="07:20")]
        done = self.check_jobs(jobs)
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn(f"| **{third}** | 3.3 min | 7 min |", done.stdout)
        self.assertIn("Not counted: Wait for the coverage of the other job | 250 s |", done.stdout)
        # The last job ends after the later part by what it did once the coverage was there.
        self.assertIn("The check took 7.3 min without its waits for runners", done.stdout)
        # Without the entry the job keeps its whole time.
        self.budgets.write_text(json.dumps({**BUDGETS, "job_minutes": parts}))
        done = self.check_jobs(jobs)
        self.assertIn(f"| **{third}** | 7.5 min | 7 min |", done.stdout)

    def test_a_job_that_is_slow_by_itself_is_named_although_it_waited_for_the_build(self):
        done = self.check_jobs([job(BUILD, "06:00", "09:00", created="00:00"), job(PART, "00:30", "16:30", created="00:00", **LATE_BUILD)])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn(f"::notice title=Over the budget in this run::{PART} took 9.2 min, over its budget of 9 min", done.stdout)

    def test_the_times_of_a_run_whose_build_job_got_its_runner_last(self):
        """Run 50977858241: the build job was created at 05:06:15 and got its runner at 05:27:36. The part had its runner at 05:21:37, waited 422 seconds
        for the cache, stopped waiting 75 seconds before the build job was done and built the app itself. It was judged with 10.6 minutes of 10, and
        the check with 10.8, although the wait had been the only thing that was slow."""
        def run(end: str, result: tuple[str, str, str]) -> list[dict]:
            at = lambda text: f"2026-12-22T{text}Z"  # noqa: E731
            listed = lambda name, created, start, end, **more: {  # noqa: E731
                "name": name, "created_at": at(created), "started_at": at(start), "completed_at": at(end), "status": "completed", "conclusion": "success", **more}
            return [
                listed(BUILD, "05:06:15", "05:27:36", "05:30:34"),
                listed("Android 36 device tests, part 1 of 8", "05:06:15", "05:21:37", end, moments={
                    "apps_asked": at("05:22:17"), "apps_missed": at("05:29:19"), "build_ended": at("05:31:46"), "tests_ready": at("05:24:35"),
                    "emulator_install_began": at("05:22:18"), "emulator_installed": at("05:23:03")}),
                listed("Android 36 device tests", *result),
            ]
        # The budget of a device job was 10 minutes on that day.
        budgets = json.loads((FOLDER.parent / ".github" / "time-budgets.json").read_text())
        budgets["job_minutes"]["Android * device tests, part * of 8"] = 10
        self.budgets.write_text(json.dumps(budgets))
        done = self.check_jobs(run("05:37:32", ("05:37:32", "05:37:34", "05:37:40")))
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("| **Android 36 device tests, part 1 of 8** | 8.9 min | 10 min |", done.stdout)
        self.assertIn("Not counted: Wait for the build | 422 s |", done.stdout)
        self.assertIn("The check took 9.0 min without its waits for runners, and 31.4 min from its start to its end", done.stdout)
        # Tests that take 70 seconds longer are over the budget, with the same wait.
        slow = self.check_jobs(run("05:38:42", ("05:38:42", "05:38:44", "05:38:50")))
        self.assertEqual(slow.returncode, 0, slow.stdout)
        self.assertIn("::notice title=Over the budget in this run::Android 36 device tests, part 1 of 8 took 10.1 min, over its budget of 10 min", slow.stdout)

    def test_a_job_that_stopped_waiting_and_built_the_app_itself_keeps_the_time_of_its_build(self):
        # The job waited from 00:40 to 07:40 and built the app until 13:00. The build job got its runner after 20 min. Without the wait the build would
        # have ended at 06:00, and the tests would have waited for it, so only the 7 min of the wait are taken off.
        def run(end: str) -> list[dict]:
            return [job(BUILD, "20:00", "23:00", created="00:00"),
                    job(PART, "00:30", end, created="00:00", apps_asked="00:40", apps_missed="07:40", build_ended="13:00", tests_ready="02:40")]
        done = self.check_jobs(run("16:00"))
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn(f"| **{PART}** | 8.5 min | 9 min |", done.stdout)
        slow = self.check_jobs(run("17:00"))
        self.assertEqual(slow.returncode, 0, slow.stdout)
        self.assertIn(f"::notice title=Over the budget in this run::{PART} took 9.5 min, over its budget of 9 min", slow.stdout)

    def test_a_wait_that_did_not_delay_the_tests_is_counted(self):
        # The cache came and the build ended before the emulator was ready, so the tests lost nothing.
        done = self.check_jobs([job(BUILD, "00:10", "02:00", created="00:00"),
                                job(PART, "00:30", "10:00", created="00:00", apps_asked="00:40", apps_came="02:00", build_ended="02:20", tests_ready="02:40")])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn(f"::notice title=Over the budget in this run::{PART} took 9.5 min, over its budget of 9 min", done.stdout)
        self.assertNotIn("Not counted", done.stdout)

    def test_the_whole_check_holds_the_build_job_before_the_tests_that_waited_for_it(self):
        # Both jobs got their runners at once. The part took 8.3 min without its wait, and the check still took the 5 min of the build job and the 6.3 min
        # that the part went on after it.
        done = self.check_jobs([job(BUILD, "00:10", "05:10", created="00:00"),
                                job(PART, "00:10", "11:30", created="00:00", apps_asked="00:40", apps_came="05:10", build_ended="05:40", tests_ready="02:40")])
        self.assertIn(f"| **{PART}** | 8.3 min | 9 min |", done.stdout)
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("::notice title=Over the budget in this run::The check took 11.3 min without its waits for runners, over its budget of 10 min", done.stdout)
        # A job that got its runner in the middle of the build cannot have made the check longer than its own 8 min.
        done = self.check_jobs([job(BUILD, "00:10", "05:10", created="00:00"),
                                job(PART, "03:00", "11:00", created="00:00", apps_asked="03:10", apps_came="05:10", build_ended="05:40", tests_ready="05:00")])
        self.assertIn("The check took 8.0 min without its waits for runners", done.stdout)
        self.assertEqual(done.returncode, 0, done.stdout)
        # GitHub can create the job before the one that it takes the build from.
        done = self.check_jobs([job(PART, "00:10", "11:30", created="00:00", apps_asked="00:40", apps_came="05:10", build_ended="05:40", tests_ready="02:40"),
                                job(BUILD, "00:10", "05:10", created="00:01")])
        self.assertIn("::notice title=Over the budget in this run::The check took 11.3 min without its waits for runners, over its budget of 10 min", done.stdout)

    def test_a_job_that_tells_no_moments_keeps_its_whole_time(self):
        done = self.check_jobs([job(BUILD, "06:00", "09:00", created="00:00"), job(PART, "00:30", "11:30", created="00:00")])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn(f"::notice title=Over the budget in this run::{PART} took 11.0 min, over its budget of 9 min", done.stdout)

    def test_a_job_that_takes_no_build_keeps_its_whole_time(self):
        done = self.check_jobs([job(BUILD, "06:00", "09:00", created="00:00"), job("Build and lint", "00:30", "10:00", created="00:00", **LATE_BUILD)])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("::notice title=Over the budget in this run::Build and lint took 9.5 min, over its budget of 9 min", done.stdout)

    def test_the_time_of_a_step_of_a_service_above_its_usual_time_is_not_counted(self):
        # A restore took 158 seconds in pull request 208, where it takes up to a minute.
        done = self.check_jobs([job("Build and lint", "00:00", "10:00", steps=[step("Restore the cache", "00:05", "02:43"), step("Build", "02:43", "10:00")])])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("| **Build and lint** | 8.4 min | 9 min |", done.stdout)
        self.assertIn("Not counted: Restore the cache | 98 s |", done.stdout)
        self.assertIn("The check took 8.4 min", done.stdout)
        self.assertIn("| Restore the cache | 1 | 158 s | 158 s | 60 s | 300 s |", done.stdout)
        # A step that was skipped has no time.
        skipped = {**step("Restore the cache", "00:05", "00:05"), "conclusion": "skipped"}
        self.assertNotIn("| Restore the cache |", self.check_jobs([job("Build and lint", "00:00", "08:00", steps=[skipped])]).stdout)
        # A step that was faster than usual adds nothing to the time of its job.
        fast = self.check_jobs([job("Build and lint", "00:00", "08:55", steps=[step("Restore the cache", "00:05", "00:15")])])
        self.assertEqual(fast.returncode, 0, fast.stdout)
        self.assertIn("| **Build and lint** | 8.9 min | 9 min |", fast.stdout)
        # A step of the job itself is counted, and so is a restore of the usual length.
        slow = self.check_jobs([job("Build and lint", "00:00", "10:00", steps=[step("Restore the cache", "00:05", "01:05"), step("Build", "01:05", "10:00")])])
        self.assertEqual(slow.returncode, 0, slow.stdout)
        self.assertIn("::notice title=Over the budget in this run::Build and lint took 10.0 min, over its budget of 9 min", slow.stdout)

    def test_a_step_of_a_service_over_its_own_limit_is_named(self):
        done = self.check_jobs([job("Build and lint", "00:00", "07:00", steps=[step("Restore the cache", "00:05", "05:06")])])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("::notice title=Over the budget in this run::Restore the cache took 301 s in Build and lint, over its limit of 300 s", done.stdout)

    def test_a_step_of_a_service_that_is_slow_in_most_jobs_is_named(self):
        def run(*ends: str) -> list[dict]:
            return [job(f"Android 33 device tests, part {part} of 4", "00:00", "05:00", steps=[step("Restore the cache", "00:00", end)]) for part, end in enumerate(ends, 1)]
        self.assertEqual(self.check_jobs(run("00:40", "00:50", "03:00")).returncode, 0, "One slow restore is a bad moment of the service")
        done = self.check_jobs(run("00:40", "01:10", "03:00"))
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("::notice title=Over the budget in this run::Restore the cache took 70 s in the median of 3 jobs, over the 60 s that it may take from a job", done.stdout)
        # The median of two jobs is no sign.
        self.assertEqual(self.check_jobs(run("01:10", "03:00")).returncode, 0)

    def test_a_slow_install_of_the_emulator_is_not_counted_as_far_as_it_delayed_the_tests(self):
        # The install took 200 seconds, 110 above the usual time, and the emulator was ready at 05:00. The build had ended at 04:30, so the tests lost 30 seconds.
        part = {"apps_asked": "00:40", "apps_came": "00:40", "tests_ready": "05:00", "emulator_install_began": "00:42", "emulator_installed": "04:02"}
        done = self.check_jobs([job(PART, "00:30", "09:50", created="00:00", build_ended="04:30", **part)])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("Not counted: Install of the emulator and its system image | 30 s |", done.stdout)
        self.assertIn(f"| **{PART}** | 8.8 min | 9 min |", done.stdout)
        # The tests cannot start before the build job is done either. With an install of the usual length the emulator is ready at 03:10. The build job takes 4 min
        # and the job another 50 seconds for its own build, so the 4.8 min from the start of the tests to the end follow after 4.8 min.
        done = self.check_jobs([job(BUILD, "00:00", "04:00", created="00:00"), job(PART, "00:00", "09:50", created="00:00", **{**part, "apps_came": "04:00", "build_ended": "04:50"})])
        self.assertIn(f"| **{PART}** | 8.0 min | 9 min |", done.stdout)
        self.assertIn("The check took 9.7 min without its waits for runners", done.stdout)
        # A build that was done before that leaves the whole 110 seconds, and a wait at the same time adds only what it delayed on top.
        done = self.check_jobs([job(PART, "00:30", "11:00", created="00:00", build_ended="01:10", **part)])
        self.assertIn("Not counted: Install of the emulator and its system image | 110 s |", done.stdout)
        both = {**part, "apps_came": "05:40", "build_ended": "06:10"}
        done = self.check_jobs([job(PART, "00:30", "11:00", created="00:00", **both)])
        self.assertIn("Not counted: Wait for the build | 70 s |", done.stdout)
        self.assertIn("Not counted: Install of the emulator and its system image | 110 s |", done.stdout)

    def test_the_moments_are_read_from_the_log_of_the_job(self):
        sys.path.insert(0, str(FOLDER))
        import check_job_times
        log = "\n".join([
            '2026-12-22T05:22:18.5Z ##[group]Run echo "Moment of the job: emulator_install_began $(date -u +%FT%TZ)"',
            "2026-12-22T05:22:18.6Z Moment of the job: emulator_install_began 2026-12-22T05:22:18Z",
            '2026-12-22T05:23:03.4Z [command]/usr/bin/sh -c echo "Moment of the job: emulator_installed $(date -u +%FT%TZ)"',
            "2026-12-22T05:23:03.4Z Moment of the job: emulator_installed 2026-12-22T05:23:03Z",
            # The second start of an emulator that did not come up.
            "2026-12-22T05:28:03.4Z Moment of the job: emulator_installed 2026-12-22T05:28:03Z", ""])
        self.assertEqual({"emulator_install_began": "2026-12-22T05:22:18Z", "emulator_installed": "2026-12-22T05:23:03Z"}, check_job_times.moments_in(log))
        self.assertEqual({}, check_job_times.moments_in(""))

    def test_only_the_log_of_a_job_that_has_just_ended_is_asked_for_again(self):
        sys.path.insert(0, str(FOLDER))
        import check_job_times
        now = datetime.datetime.now(datetime.timezone.utc)
        hour_ago = now - datetime.timedelta(hours=1)
        # A log that is not there is asked for once in each try. After another refusal, such as that of an older gh, the try asks without the option too.
        for ended, error, asks in ((now, "HTTP 404: Not Found", 3), (hour_ago, "HTTP 404: Not Found", 1), (hour_ago, "unknown flag: --allow-escape-sequences", 2)):
            job = {"id": 1, "name": "Build for device tests", "completed_at": ended.strftime("%Y-%m-%dT%H:%M:%SZ")}
            refused = subprocess.CompletedProcess([], 1, "", error)
            with mock.patch.object(check_job_times.subprocess, "run", return_value=refused) as asked, \
                    mock.patch.object(check_job_times.time, "sleep"), contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual("", check_job_times.log_of("owner/repository", job))
            self.assertEqual(asks, asked.call_count, error)

    def fake_github(self, jobs: list[dict], logs: dict[int, str]) -> subprocess.CompletedProcess:
        """Runs the script without a file of jobs, with a gh that has these jobs and logs."""
        answers = self.folder / "answers"
        answers.mkdir()
        (answers / "repos_owner_repository_actions_runs_7_attempts_1_jobs").write_text("\n".join(json.dumps(item) for item in jobs))
        for number, log in logs.items():
            (answers / f"repos_owner_repository_actions_jobs_{number}_logs").write_text(log)
        gh = self.folder / "bin" / "gh"
        gh.parent.mkdir()
        gh.write_text(FAKE_GH)
        gh.chmod(0o755)
        code = f"import sys, time; time.sleep = lambda seconds: None; sys.path.insert(0, {str(FOLDER)!r}); import check_job_times; sys.exit(check_job_times.main([]))"
        return subprocess.run([sys.executable, "-c", code], capture_output=True, text=True, env={
            "PATH": f"{gh.parent}:/usr/bin:/bin", "FAKE_GH": str(answers), "GITHUB_REPOSITORY": "owner/repository", "GITHUB_RUN_ID": "7", "GITHUB_RUN_ATTEMPT": "1", "ASK_AGAIN_PAUSE": "0"})

    def test_the_logs_of_the_device_jobs_are_read_from_github(self):
        names = ["Android 36 device tests, part 1 of 8", "Android 36 device tests, part 2 of 8"]
        jobs = [{**job(BUILD, "06:00", "09:00", created="00:00"), "id": 1}, *({**job(name, "00:30", "13:30", created="00:00"), "id": number} for number, name in enumerate(names, 2))]
        told = "".join(f"2026-12-14T10:09:31.0Z Moment of the job: {name} 2026-12-14T10:{at}Z\n" for name, at in LATE_BUILD.items())
        done = self.fake_github(jobs, {2: f"\x1b[36;1mcolours\x1b[0m\n{told}"})
        self.assertIn(f"| **{names[0]}** | 6.2 min | 8 min |", done.stdout)
        # A log that cannot be read leaves the job its whole time, and the check says so.
        self.assertIn(f"The log of {names[1]} could not be read, so all of its time is counted: HTTP 404: Not Found", done.stdout)
        self.assertIn(f"::notice title=Over the budget in this run::{names[1]} took 13.0 min, over its budget of 8 min", done.stdout)
        self.assertEqual(0, done.returncode, done.stdout)

    def test_a_job_of_an_earlier_attempt_gets_its_creation_and_its_number_back(self):
        sys.path.insert(0, str(FOLDER))
        import check_job_times
        # The first attempt: the build job got its runner after 6 min, and the device job waited for it. The second attempt ran another job only,
        # and GitHub lists the two jobs of the first attempt with a new creation and a new number.
        first = [{**job("Build for device tests", "06:00", "09:00", created="00:00"), "id": 11},
                 {**job("Android 29 device tests, part 4 of 4", "00:30", "11:30", created="00:00"), "id": 12}]
        second = [{**job("Build for device tests", "06:00", "09:00", created="40:00"), "id": 21},
                  {**job("Android 29 device tests, part 4 of 4", "00:30", "11:30", created="40:00"), "id": 22},
                  {**job("Android 33 device tests, part 4 of 4", "40:05", "48:00", created="40:01"), "id": 23}]
        check_job_times.first_runs(second, first)
        self.assertEqual([(11, "2026-12-14T10:00:00Z", True), (12, "2026-12-14T10:00:00Z", True), (23, "2026-12-14T10:40:01Z", None)],
                         [(item["id"], item["created_at"], item.get("earlier_attempt")) for item in second])
        # With the moments of its log, the run of only the failed jobs takes off what the first attempt took off.
        second[1]["moments"] = {key: f"2026-12-14T10:{at}Z" for key, at in LATE_BUILD.items()}
        done = self.check_jobs(second)
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("| **Android 29 device tests, part 4 of 4** | 4.2 min | 9 min |", done.stdout)
        self.assertIn("Only some jobs of this run were started again", done.stdout)

    def test_the_jobs_that_wait_for_a_build_have_budgets_in_the_repository(self):
        budgets = json.loads((FOLDER.parent / ".github" / "time-budgets.json").read_text())
        self.assertTrue(budgets["waits_for"])
        for pattern, source in budgets["waits_for"].items():
            # A budget may stand for all parts of a job, and the wait for one of them alone.
            self.assertIsNotNone(check_job_times.budget_of(pattern, budgets), pattern)
            self.assertIsNotNone(check_job_times.budget_of(source, budgets), source)

    def test_only_steps_that_are_the_work_of_a_service_are_taken_off(self):
        """A step that restores or saves a cache and does nothing else is the work of the cache service. The time of any other step is the time of the
        checks, and a name that is added to service_steps would take it off."""
        budgets = json.loads((FOLDER.parent / ".github" / "time-budgets.json").read_text())
        jobs = yaml.safe_load((FOLDER.parent / ".github" / "workflows" / "check.yml").read_text())["jobs"]
        services = {"Install of the emulator and its system image"}
        for item in (step for listed in jobs.values() for step in listed["steps"]):
            uses = item.get("uses", "")
            if uses.startswith("actions/cache/"):
                services.add(item["name"])
            elif uses.startswith("./.github/actions/"):
                parts = yaml.safe_load((FOLDER.parent / uses / "action.yml").read_text())["runs"]["steps"]
                if parts[0].get("uses", "").startswith("actions/cache/restore@") and not re.search(r"gradlew|gradle_with_retry", str(parts)) \
                        and all("uses" not in part for part in parts[1:]):
                    services.add(item.get("name", f"Run {uses}"))
        self.assertEqual(services, set(budgets["service_steps"]))
        for name, limits in budgets["service_steps"].items():
            self.assertLess(limits["counted_seconds"], limits["limit_seconds"], name)

    def test_a_run_of_only_the_failed_jobs_is_not_measured_as_a_whole(self):
        # GitHub lists the jobs of the first attempt again, with their old times and a new creation.
        done = [job(f"Android 33 device tests, part {part} of 4", "00:00", "08:00", created="40:00") for part in (1, 2, 3)]
        again = self.check_jobs([*done, job("Android 33 device tests, part 4 of 4", "40:05", "48:00", created="40:01")])
        self.assertEqual(again.returncode, 0, again.stdout)
        self.assertIn("Only some jobs of this run were started again", again.stdout)
        slow = self.check_jobs([*done, job("Android 33 device tests, part 4 of 4", "40:05", "59:00", created="40:01")])
        self.assertIn("::notice title=Over the budget in this run::Android 33 device tests, part 4 of 4 took 18.9 min", slow.stdout, "The budget of each job still counts")

    def test_a_chain_of_jobs_counts_each_of_them(self):
        done = self.check_jobs([job("Android 33 device tests, part 1 of 4", "00:00", "08:00"), job("Android 33 device tests", "08:00", "10:30", created="08:00")])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("The check took 10.5 min without its waits for runners", done.stdout)

    def night(self, *jobs: dict, **budgets):
        """Runs the check as the last job of a nightly run, whose budgets are a section of the file."""
        section = {"check_minutes": 30, "machine_minutes": 40, "job_minutes": {"Android *, *": 25, "Damaged answers": 5}, **budgets}
        self.budgets.write_text(json.dumps({**BUDGETS, "nightly": section}))
        return self.check_jobs([*jobs, job("Times of the night", "50:00", None)], {"TIMES_JOB": "Times of the night", "TIMES_SECTION": "nightly"})

    def test_a_workflow_with_budgets_of_its_own_is_held_to_them_and_not_to_those_of_the_checks(self):
        done = self.night(job("Android 36, phone", "00:00", "20:00"), job("Damaged answers", "00:00", "04:00"))
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("Its budget is 30 min", done.stdout)
        slow = self.night(job("Android 36, phone", "00:00", "26:00"), job("Damaged answers", "00:00", "04:00"))
        self.assertEqual(slow.returncode, 0, slow.stdout)
        self.assertIn("::notice title=Over the budget in this run::Android 36, phone took 26.0 min, over its budget of 25 min", slow.stdout)
        # A job of the checks has no budget there, and the job that runs the script is left out by its name.
        other = self.night(job("Build and lint", "00:00", "05:00"))
        self.assertIn("::error::Build and lint has no time budget", other.stdout)
        self.assertNotIn("Times of the night has not ended", other.stdout)

    def test_the_jobs_of_a_run_together_have_a_budget_of_their_own(self):
        # Each job and the longest one are within their budgets. With more jobs than runners the sum says how long the run takes.
        done = self.night(*[job(f"Android {api}, phone", "00:00", "20:00") for api in (34, 35)])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("| **All jobs together** | 40 min | 40 min |", done.stdout)
        more = self.night(*[job(f"Android {api}, phone", "00:00", "20:00") for api in (34, 35)], job("Damaged answers", "00:00", "01:00"))
        self.assertEqual(more.returncode, 0, more.stdout)
        self.assertIn("::notice title=Over the budget in this run::All jobs together took 41 min, over their budget of 40 min", more.stdout)

    def test_the_last_job_of_the_night_checks_the_times_of_every_job_before_it(self):
        budgets = json.loads((FOLDER.parent / ".github" / "time-budgets.json").read_text())["nightly"]
        jobs = yaml.safe_load((FOLDER.parent / ".github" / "workflows" / "nightly.yml").read_text())["jobs"]
        last = jobs["budgets"]
        self.assertEqual("always()", last["if"], "The times are checked also when a job failed")
        for key, item in jobs.items():
            # A job that runs after the times were read waits for them, so that nobody takes it for a measured one.
            if key != "budgets" and key not in last["needs"]:
                self.assertIn("budgets", item.get("needs", []), f"The job {key} of the nightly run is not measured")
        names = {re.sub(r"\$\{\{.*?\}\}", "*", jobs[key]["name"]) for key in (*last["needs"], "budgets")}
        self.assertEqual(names, set(budgets["job_minutes"]))
        step = next(step for step in last["steps"] if "check_job_times" in step.get("run", ""))
        self.assertEqual("python3 scripts/check_job_times.py", step["run"])
        self.assertEqual({"GH_TOKEN": "${{ github.token }}", "TIMES_JOB": last["name"], "TIMES_SECTION": "nightly"}, step["env"])
        self.assertNotIn("continue-on-error", str(last))
        self.assertEqual({"contents": "read", "actions": "read"}, last["permissions"])

    def test_a_job_of_the_night_has_no_more_time_than_the_workflow_gives_it(self):
        budgets = json.loads((FOLDER.parent / ".github" / "time-budgets.json").read_text())["nightly"]
        for item in yaml.safe_load((FOLDER.parent / ".github" / "workflows" / "nightly.yml").read_text())["jobs"].values():
            name = re.sub(r"\$\{\{.*?\}\}", "*", item["name"])
            if name in budgets["job_minutes"]:
                self.assertLess(budgets["job_minutes"][name], item["timeout-minutes"], name)

    def test_a_run_whose_jobs_github_does_not_give_fails_nothing(self):
        done, summary = self.run_attempt([])
        self.assertEqual(done.returncode, 0, done.stdout + done.stderr)
        self.assertIn("::warning title=Job times::GitHub did not give the jobs of this run, so their times are not shown", done.stdout)
        self.assertEqual("", summary)

    def test_another_workflow_names_its_own_job_and_has_the_budget_of_its_own_run(self):
        budgets = {**BUDGETS, "job_minutes": {**BUDGETS["job_minutes"], "New tests, many runs": 2, "New tests, list": 2},
                   "workflows": {"New tests": {"check_minutes": 3}}}
        self.budgets.write_text(json.dumps(budgets))
        jobs = [job("New tests, list", "00:00", "01:00"), job("New tests, many runs", "01:00", None)]
        # The job that runs the script has not ended, and it is left out by its name.
        self.assertEqual(0, self.check_jobs(jobs, {"TIMES_JOB": "New tests, many runs", "GITHUB_WORKFLOW": "New tests"}).returncode)
        self.assertIn("has not ended", self.check_jobs(jobs).stdout)
        within = [job("New tests, list", "00:00", "01:30"), job("New tests, many runs", "01:30", "02:30", created="01:30")]
        done = self.check_jobs(within, {"GITHUB_WORKFLOW": "New tests"})
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("Its budget is 3 min", done.stdout)
        over = [job("New tests, list", "00:00", "01:30"), job("New tests, many runs", "01:30", "03:30", created="01:30")]
        done = self.check_jobs(over, {"GITHUB_WORKFLOW": "New tests"})
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("over its budget of 3 min", done.stdout)
        # The checks keep their budget of ten minutes when the workflow has none of its own.
        self.assertNotIn("over its budget", self.check_jobs(over, {"GITHUB_WORKFLOW": "Check"}).stdout)

    def test_a_job_without_a_budget_fails(self):
        done = self.check_jobs([job("New job", "00:00", "01:00")])
        self.assertEqual(done.returncode, 1)
        self.assertIn("New job has no time budget", done.stdout)

    def test_skipped_jobs_and_the_name_of_a_calling_workflow_are_handled(self):
        done = self.check_jobs([job("Release / Build and lint", "00:00", "05:00"), job("Fix tests on the code of main", "00:00", "00:00", "skipped")])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertNotIn("Fix tests", done.stdout)

    def test_a_run_of_main_without_its_device_jobs_is_measured_by_the_jobs_that_ran(self):
        # GitHub lists a skipped job of a matrix once, with the name that the workflow writes.
        done = self.check_jobs([job("Build and lint", "00:00", "05:00"), job("Build for device tests", "00:00", "03:00"),
                                job("Android ${{ matrix.api }} device tests, part ${{ matrix.part }} of 4", "00:20", "00:20", "skipped"),
                                job("Android ${{ matrix.api }} device tests", "00:21", "00:21", "skipped")])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("The check took 5.0 min without its waits for runners", done.stdout)
        self.assertNotIn("matrix.api", done.stdout)
        slow = self.check_jobs([job("Build and lint", "00:00", "09:30"), job("Android ${{ matrix.api }} device tests", "00:21", "00:21", "skipped")])
        self.assertIn("::notice title=Over the budget in this run::Build and lint took 9.5 min, over its budget of 9 min", slow.stdout)

    def test_a_job_that_has_not_ended_fails(self):
        done = self.check_jobs([job("Build and lint", "00:00", "05:00"), job("Android 36 device tests", "05:00", None)])
        self.assertEqual(done.returncode, 1)
        self.assertIn("Android 36 device tests has not ended", done.stdout)

    def test_the_budgets_of_the_repository_cover_every_job_of_the_checks(self):
        budgets = json.loads((FOLDER.parent / ".github" / "time-budgets.json").read_text())
        names = ["Release scripts", "Build and lint", "Mutation tests", "Fix tests on the code of main", "Android 36 device tests, part 4 of 8",
                 "Android 37.0 device tests", "Time budgets"]
        sys.path.insert(0, str(FOLDER))
        import check_job_times
        for name in names:
            self.assertIsNotNone(check_job_times.budget_of(name, budgets), name)
        workflow = (FOLDER.parent / ".github" / "workflows" / "check.yml").read_text()
        for line in workflow.splitlines():
            if line.strip().startswith("name:") and line.startswith("    name:"):
                name = line.split("name:", 1)[1].strip().replace("${{ matrix.api }}", "36").replace("${{ matrix.part }}", "1")
                self.assertIsNotNone(check_job_times.budget_of(name, budgets), f"The job '{name}' of check.yml has no time budget")

    def test_the_job_that_checks_the_times_waits_for_every_other_job(self):
        """The check of the times fails for a job that has not ended, so it must start after all of them. A job that it does not wait for can still
        run when it reads the times, and the check then fails on a slow day and passes on a fast one."""
        jobs = yaml.safe_load((FOLDER.parent / ".github" / "workflows" / "check.yml").read_text())["jobs"]
        times = [key for key, job in jobs.items() if job.get("name") == "Time budgets"]
        self.assertEqual(1, len(times))
        self.assertEqual(sorted(key for key in jobs if key != times[0]), sorted(jobs[times[0]]["needs"]))
        # Below the top of a stack there are no slow jobs to measure.
        self.assertEqual("${{ always() && github.workflow == 'Check' && needs.stack.outputs.full_run != 'skip' }}", jobs[times[0]]["if"], "The times are checked also when a job failed")


if __name__ == "__main__":
    unittest.main()
