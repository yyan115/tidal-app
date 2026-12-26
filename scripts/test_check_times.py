import json
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

import yaml

FOLDER = pathlib.Path(__file__).resolve().parent
TESTS = FOLDER / "check_test_times.py"
JOBS = FOLDER / "check_job_times.py"

BUDGETS = {
    "check_minutes": 10,
    "job_minutes": {"Build and lint": 9, "Build for device tests": 5, "Android * device tests, part * of 4": 9, "Android * device tests": 2},
    "waits_for": {"Android * device tests, part * of 4": "Build for device tests"},
    "test_seconds": 40,
    "tests": {"a.Long#slow": {"seconds": 120, "reason": "test"}, "a.Matrix#rows": {"seconds": 60, "reason": "test"}},
}


def result_file(folder: pathlib.Path, cases: dict[str, float], name: str = "TEST-a.xml") -> None:
    rows = "".join(f'<testcase name="{n.split("#")[1]}" classname="{n.split("#")[0]}" time="{t}"/>' for n, t in cases.items())
    folder.mkdir(parents=True, exist_ok=True)
    (folder / name).write_text(f'<?xml version="1.0"?><testsuite>{rows}</testsuite>')


def job(name: str, start: str, end: str | None, conclusion: str | None = "success", steps: list | None = None, created: str | None = None,
        waited: tuple[str, int] | None = None) -> dict:
    """A job as GitHub lists it. waited is the wait for the build that the job told in its notice: its start and its seconds."""
    listed = {"name": name, "created_at": f"2026-12-14T10:{created or start}Z", "started_at": f"2026-12-14T10:{start}Z",
              "completed_at": f"2026-12-14T10:{end}Z" if end else None, "status": "completed" if end else "in_progress", "conclusion": conclusion,
              "steps": steps or []}
    if waited:
        listed["build_wait"] = {"from": f"2026-12-14T10:{waited[0]}Z", "seconds": waited[1]}
    return listed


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

    def run_attempt(self, attempts: list[list[dict]], notices: dict[int, str] | None = None):
        """Runs the check as the last attempt of a run on GitHub. The gh tool is a script that answers from files."""
        answers = self.folder / "answers"
        answers.mkdir()
        for number, jobs in enumerate(attempts, 1):
            (answers / f"attempts-{number}").write_text("\n".join(json.dumps(item) for item in jobs))
        for number, message in (notices or {}).items():
            (answers / f"notices-{number}").write_text(json.dumps([{"message": message}]))
        tool = self.folder / "gh"
        tool.write_text(f'''#!/bin/sh
case "$2" in
  */attempts/*) cat "{answers}/attempts-$(echo "$2" | sed 's#.*attempts/\\([0-9]*\\)/.*#\\1#')" ;;
  */annotations*) file="{answers}/notices-$(echo "$2" | sed 's#.*check-runs/\\([0-9]*\\)/.*#\\1#')"; if [ -f "$file" ]; then cat "$file"; else echo '[]'; fi ;;
esac
''')
        tool.chmod(0o755)
        summary = self.folder / "summary.md"
        root = self.folder / "repository"
        shutil.copytree(FOLDER, root / "scripts", ignore=shutil.ignore_patterns("__pycache__"))
        (root / ".github").mkdir()
        (root / ".github" / "time-budgets.json").write_text(json.dumps(BUDGETS))
        done = subprocess.run([sys.executable, str(root / "scripts" / "check_job_times.py")], capture_output=True, text=True,
                              env={"PATH": f"{self.folder}:/usr/bin:/bin", "GITHUB_REPOSITORY": "o/r", "GITHUB_RUN_ID": "1", "GITHUB_RUN_ATTEMPT": str(len(attempts)),
                                   "GITHUB_STEP_SUMMARY": str(summary)})
        return done, summary.read_text() if summary.exists() else ""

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
        done, summary = self.run_attempt([first, again], {2: "Waited 420 seconds for the build, from 2026-12-14T10:00:40Z."})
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

    def test_the_wait_for_the_runner_of_the_build_job_is_not_counted(self):
        # The device job got its runner at once and the build job after 6 min. The device job waited for the build from 00:40 to 07:40, and
        # until 06:00 the build job had no runner.
        done = self.check_jobs([job("Build for device tests", "06:00", "09:00", created="00:00"),
                                job("Android 29 device tests, part 4 of 4", "00:30", "11:30", created="00:00", waited=("00:40", 420))])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("| **Android 29 device tests, part 4 of 4** | 5.7 min | 9 min |", done.stdout)
        self.assertIn("not counted | 320 s |", done.stdout)
        self.assertIn("The check took 5.7 min without its waits for runners", done.stdout)

    def test_a_job_that_stopped_waiting_and_built_the_app_itself_keeps_that_time(self):
        # The build job got its runner after 20 min. The device job waited 7 min, built the app itself and ended before that. Only the 7 min
        # that it waited are taken off, and the rest of its time counts.
        late = job("Build for device tests", "20:00", "23:00", created="00:00")
        done = self.check_jobs([late, job("Android 29 device tests, part 4 of 4", "00:30", "16:00", created="00:00", waited=("00:40", 420))])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("| **Android 29 device tests, part 4 of 4** | 8.5 min | 9 min |", done.stdout)
        slow = self.check_jobs([late, job("Android 29 device tests, part 4 of 4", "00:30", "17:00", created="00:00", waited=("00:40", 420))])
        self.assertEqual(slow.returncode, 0, slow.stdout)
        self.assertIn("::notice title=Over the budget in this run::Android 29 device tests, part 4 of 4 took 9.5 min, over its budget of 9 min", slow.stdout)

    def test_a_job_that_tells_no_wait_keeps_its_whole_time(self):
        done = self.check_jobs([job("Build for device tests", "06:00", "09:00", created="00:00"),
                                job("Android 29 device tests, part 4 of 4", "00:30", "11:30", created="00:00")])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("::notice title=Over the budget in this run::Android 29 device tests, part 4 of 4 took 11.0 min, over its budget of 9 min", done.stdout)

    def test_a_slow_job_is_over_its_budget_when_the_build_job_had_its_runner(self):
        done = self.check_jobs([job("Build for device tests", "00:10", "03:00", created="00:00"),
                                job("Android 29 device tests, part 4 of 4", "00:30", "11:30", created="00:00", waited=("00:40", 240))])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("::notice title=Over the budget in this run::Android 29 device tests, part 4 of 4 took 11.0 min, over its budget of 9 min", done.stdout)

    def test_only_the_time_before_the_build_job_got_its_runner_is_taken_off(self):
        # The wait lasted from 00:30 to 05:30, and the build job had no runner until 02:30.
        done = self.check_jobs([job("Build for device tests", "02:30", "05:00", created="00:00"),
                                job("Android 29 device tests, part 4 of 4", "00:30", "12:00", created="00:00", waited=("00:30", 300))])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("::notice title=Over the budget in this run::Android 29 device tests, part 4 of 4 took 9.5 min, over its budget of 9 min", done.stdout)

    def test_a_job_that_takes_no_build_keeps_its_whole_time(self):
        done = self.check_jobs([job("Build for device tests", "06:00", "09:00", created="00:00"), job("Build and lint", "00:30", "10:00", created="00:00")])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("::notice title=Over the budget in this run::Build and lint took 9.5 min, over its budget of 9 min", done.stdout)

    def test_the_wait_is_not_taken_off_when_the_creation_of_the_build_job_is_not_known(self):
        # GitHub lists the build job of the first attempt with a new creation. Without the list of that attempt the time that it waited is not known.
        done = self.check_jobs([job("Build for device tests", "06:00", "09:00", created="40:00"),
                                job("Android 29 device tests, part 4 of 4", "40:05", "51:00", created="40:01", waited=("40:10", 300))])
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("::notice title=Over the budget in this run::Android 29 device tests, part 4 of 4 took 10.9 min, over its budget of 9 min", done.stdout)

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
        # With the wait that the device job told, the run of only the failed jobs takes off what the first attempt took off.
        second[1]["build_wait"] = {"from": "2026-12-14T10:00:40Z", "seconds": 420}
        done = self.check_jobs(second)
        self.assertEqual(done.returncode, 0, done.stdout)
        self.assertIn("| **Android 29 device tests, part 4 of 4** | 5.7 min | 9 min |", done.stdout)
        self.assertIn("Only some jobs of this run were started again", done.stdout)

    def test_the_wait_is_read_from_the_notice_of_the_job(self):
        sys.path.insert(0, str(FOLDER))
        import check_job_times
        told = [{"annotation_level": "failure", "message": "a.Test#one: expected 1"},
                {"annotation_level": "notice", "title": "Wait for the build",
                 "message": "Waited 420 seconds for the build, from 2026-12-14T10:00:40Z."}]
        self.assertEqual({"from": "2026-12-14T10:00:40Z", "seconds": 420.0}, check_job_times.wait_in(told))
        self.assertIsNone(check_job_times.wait_in(told[:1]))
        self.assertIsNone(check_job_times.wait_in([]))

    def test_the_jobs_that_wait_for_a_build_have_budgets_in_the_repository(self):
        budgets = json.loads((FOLDER.parent / ".github" / "time-budgets.json").read_text())
        self.assertTrue(budgets["waits_for"])
        for pattern, source in budgets["waits_for"].items():
            self.assertIn(pattern, budgets["job_minutes"])
            self.assertIn(source, budgets["job_minutes"])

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
        self.assertEqual({"contents": "read", "actions": "read", "checks": "read"}, last["permissions"])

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
