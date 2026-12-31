import contextlib
import datetime
import io
import json
import os
import pathlib
import re
import tempfile
import unittest
from unittest import mock

import yaml

import check_middle_times as middle

ROOT = pathlib.Path(__file__).resolve().parent.parent
WORKFLOWS = ROOT / ".github" / "workflows"
# The budgets of the checks and of the new tests stand together, as in the file of the project.
BUDGETS = {
    "check_minutes": 10, "job_minutes": {"New tests, list": 2, "New tests, Android * part * of *": 6, "Unit tests": 7, "Android * device tests, part * of 2": 8, "Time budgets": 2},
    "waits_for": {"Android * device tests, part * of 2": "Build for device tests", "New tests, Android * part * of *": "New tests, build"},
    "workflows": {"New tests": {"check_minutes": 9}},
    "nightly": {"check_minutes": 30, "machine_minutes": 60, "job_minutes": {"Android *, *": 25, "Damaged answers": 20, "Times of the last runs": 4, "Time budgets of the night": 2}},
}
JOBS = {"check.yml": ["Unit tests", "Android ${{ matrix.api }} device tests, part ${{ matrix.part }} of 2", "Time budgets"],
        "new-tests.yml": ["New tests, list", "New tests, Android ${{ needs.list.outputs.api }} part ${{ matrix.part }} of ${{ strategy.job-total }}"]}
NOON = datetime.datetime(2026, 12, 20, 12, tzinfo=datetime.timezone.utc)


def job(name: str, minutes: float, conclusion: str = "success") -> dict:
    stamp = lambda moment: moment.strftime("%Y-%m-%dT%H:%M:%SZ")  # noqa: E731
    return {"id": 1, "name": name, "status": "completed", "conclusion": conclusion, "created_at": stamp(NOON), "started_at": stamp(NOON),
            "completed_at": stamp(NOON + datetime.timedelta(minutes=minutes)), "steps": []}


def check(unit: float, part: float = 5, other: float = 5, conclusion: str = "success") -> list[dict]:
    """The jobs of a full run of the checks."""
    return [job("Unit tests", unit, conclusion), job("Android 36 device tests, part 1 of 2", part), job("Android 36 device tests, part 2 of 2", other),
            job("Time budgets", 0.2)]


def night(damaged: float, conclusion: str = "success") -> list[dict]:
    """The jobs of a nightly run. The last one is not listed while the run goes on."""
    return [job("Android 36, phone", 20), job("Damaged answers", damaged, conclusion), job("Time budgets of the night", 1)]


def repeat(*parts: float) -> list[dict]:
    """The jobs of a run of the new tests with the minutes of each part, whose number follows the tests that changed."""
    return [job("New tests, list", 1), *(job(f"New tests, Android 33 part {number} of {len(parts)}", minutes) for number, minutes in enumerate(parts, 1))]


# The nightly run that the check is a part of, and the job that runs the check, which GitHub lists as one that goes on.
TONIGHT = 99
GOES_ON = {**job("Times of the last runs", 0), "status": "in_progress", "conclusion": None, "completed_at": None}


class MiddleTimes(unittest.TestCase):
    """A single run gets a fast or a slow machine, so one time decides nothing. Work that got slower shows in the middle of the last runs."""

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = pathlib.Path(folder.name)
        (self.root / ".github" / "workflows").mkdir(parents=True)
        for file, names in JOBS.items():
            (self.root / ".github" / "workflows" / file).write_text(yaml.safe_dump({"jobs": {f"job-{index}": {"name": name} for index, name in enumerate(names)}}))
        (self.root / ".github" / "time-budgets.json").write_text(json.dumps(BUDGETS))
        self.read: list[int] = []

    def judge(self, pulls: list[list[dict]], main: list[list[dict]] | None = None, nights: list[list[dict]] | None = None, branch: str = "main",
              tonight: list[dict] | None = None, refused: dict[str, int] | None = None, sources: list[str] | None = None,
              repeated: list[list[dict]] | None = None) -> tuple[int, str, str]:
        """Runs the check on runs that are given with the newest one first. The runs on main are older than those of the pull requests. tonight holds the jobs of the
        nightly run that the check is a part of. refused says how often GitHub gives no answer to a question before it does. sources holds the branch of each run of a
        pull request, and without it each run has a branch of its own. A branch of a fork has the name of the fork and a colon in front. repeated holds the runs of
        the new tests."""
        answers = {"event=pull_request": pulls, "new tests": [repeat(3)] * 5 if repeated is None else repeated, "branch=main&event=push": main or [], "branch=main&event=workflow_dispatch": [], "branch=main": nights or [night(10)] * 5}
        jobs: dict[int | str, list[dict]] = {str(TONIGHT): [*(night(10)[:-1] if tonight is None else tonight), GOES_ON]}
        refused, self.slept = dict(refused or {}), []

        def answers_now(question: str) -> bool:
            refused[question] = refused.get(question, 0) - 1
            return refused[question] < 0

        def finished(repository: str, workflow: str, which: str, count: int) -> list[dict]:
            runs, which = [], "new tests" if workflow == "new-tests.yml" else which
            if not answers_now(which):
                return runs
            for index, listed in enumerate(answers[which][:count]):
                number = 1000 * (1 + list(answers).index(which)) + index
                jobs[number] = listed
                pull = which in ("event=pull_request", "new tests")
                owner, _, head = (sources[index] if which == "event=pull_request" and sources else f"o:branch-{index}" if pull else "o:main").rpartition(":")
                runs.append({"id": number, "event": "pull_request" if pull else "push", "head_branch": head,
                             "head_repository": None if owner == "deleted" else {"full_name": f"{owner or 'o'}/r"}, "created_at": f"{'2026-12-20' if which == 'event=pull_request' else '2026-12-10'}T{23 - index // 60:02d}:{59 - index % 60:02d}:00Z"})
            return runs

        def jobs_of(repository: str, run: int | str) -> list[dict]:
            if run == str(TONIGHT) and not answers_now("tonight"):
                return []
            self.read.append(run)
            return jobs[run]
        summary, output = self.root / "summary.md", io.StringIO()
        with (mock.patch.object(middle, "ROOT", self.root), mock.patch.object(middle.limit_slack, "finished", finished), mock.patch.object(middle.limit_slack, "jobs_of", jobs_of),
              mock.patch.object(middle.time, "sleep", self.slept.append), contextlib.redirect_stdout(output),
              mock.patch.dict(os.environ, {"GITHUB_REPOSITORY": "o/r", "GITHUB_REF_NAME": branch, "GITHUB_RUN_ID": str(TONIGHT), "GITHUB_STEP_SUMMARY": str(summary)})):
            code = middle.main([])
        return code, output.getvalue(), summary.read_text()

    def row(self, text: str, name: str, table: str = "") -> list[str]:
        """The cells of a row, and of the table with this title when more than one has the row."""
        if table:
            text = text.split(f"#### {table}\n")[1].split("#### ")[0]
        (line,) = [line for line in text.splitlines() if line.startswith(f"| {name} |")]
        return [cell.strip() for cell in line.strip("|").split("|")][1:]

    def test_a_slow_machine_fails_nothing(self):
        # Up to half of the runs are over the budget of 7 minutes, wherever they stand.
        for slow in ({0}, {0, 1, 2}, set(range(9)), set(range(10, 20))):
            code, output, _ = self.judge([check(7.4 if index in slow else 5.2) for index in range(20)])
            self.assertEqual(0, code, output)
            self.assertNotIn("::error", output)

    def test_work_that_got_slower_fails_and_is_named(self):
        code, output, summary = self.judge([check(7.4)] * 11 + [check(5.2)] * 9)
        self.assertEqual(1, code)
        self.assertIn("::error title=Time budget::Unit tests took 7.4 min in the middle of its last 20 runs and 7.4 min in the middle of the newest 3, over its budget of 7 min", output)
        self.assertEqual(["20", "7.4 min", "7.4 min", "7.4 min", "7 min"], self.row(summary, "Unit tests"))
        self.assertIn("- Unit tests took 7.4 min", summary)

    def test_a_job_that_was_made_faster_again_passes_with_its_newest_runs(self):
        for newest, code in (([5, 5, 5], 0), ([5, 9, 5], 0), ([5, 9, 9], 1), ([9, 5, 9], 1)):
            self.assertEqual(code, self.judge([check(unit) for unit in newest] + [check(9)] * 17)[0], newest)

    def test_only_the_last_twenty_times_count(self):
        code, output, _ = self.judge([check(5)] * 11 + [check(9)] * 40)
        self.assertEqual((0, "20"), (code, self.row(output, "Unit tests")[0]))
        self.assertEqual(1, self.judge([check(9)] * 11 + [check(5)] * 40)[0])

    def test_a_few_runs_are_shown_and_not_judged(self):
        code, output, _ = self.judge([check(9)] * 4)
        self.assertEqual((0, "7 min, not judged, too few runs"), (code, self.row(output, "Unit tests")[-1]))
        self.assertEqual(1, self.judge([check(9)] * 5)[0])

    def test_a_part_that_is_slow_in_every_run_is_not_hidden_by_the_other_parts(self):
        code, output, _ = self.judge([check(5, part=5, other=9)] * 20)
        self.assertEqual(1, code)
        self.assertIn("::Android 36 device tests, part 2 of 2 took 9.0 min in the middle", output)
        self.assertNotIn("part 1 of 2", output, "One row stands for the parts, the slowest one")

    def test_the_runs_of_main_and_of_pull_requests_count_together(self):
        self.assertEqual(1, self.judge([check(9)] * 5, main=[[job("Unit tests", 9)]] * 6 + [[job("Unit tests", 5)]] * 10)[0])
        self.assertEqual(0, self.judge([check(9)] * 5, main=[[job("Unit tests", 9)]] * 5 + [[job("Unit tests", 5)]] * 10)[0])

    def test_a_branch_that_was_pushed_many_times_counts_once(self):
        # Main is fast, and one branch that nobody merged is slow. Its newest time is one of twenty.
        code, output, _ = self.judge([check(9)] * 11, main=[[job("Unit tests", 5)]] * 20, sources=["slow"] * 11)
        self.assertEqual((0, ["20", "5.0 min", "5.0 min", "9.0 min", "7 min"]), (code, self.row(output, "Unit tests")), output)
        # Eleven branches that are slow show work that got slower.
        self.assertEqual(1, self.judge([check(9)] * 11, main=[[job("Unit tests", 5)]] * 9)[0])
        # Every run on main counts.
        self.assertEqual(1, self.judge([], main=[[job("Unit tests", 9)]] * 11 + [[job("Unit tests", 5)]] * 9)[0])

    def test_the_newest_time_of_a_branch_counts_for_each_job(self):
        # The newest run stood below the top of a stack and had no slow job, and the unit tests failed in the one before.
        below, failed = [job("Release scripts", 1), job("Unit tests", 0, "skipped")], [job("Unit tests", 1, "failure"), job("Time budgets", 0.4)]
        code, output, _ = self.judge([below, failed, check(6), check(9)], sources=["mine"] * 4)
        self.assertEqual((0, "1", "6.0 min"), (code, *self.row(output, "Unit tests")[:2]))
        self.assertEqual(["1", "0.4 min"], self.row(output, "Time budgets")[:2])
        self.assertEqual(["1", "6.0 min"], self.row(output, "Whole run, without the waits for runners", "Checks")[:2])

    def test_the_same_name_of_a_branch_in_two_repositories_is_two_branches(self):
        for sources, count in ((["fix", "fork:fix"], "2"), (["fork:main", "fork:main"], "1"), (["deleted:fix", "fix", "deleted:fix"], "2")):
            _, output, _ = self.judge([check(5)] * len(sources), sources=sources)
            self.assertEqual(count, self.row(output, "Unit tests")[0], sources)

    def test_a_run_below_the_top_of_a_stack_and_a_job_that_failed_say_nothing(self):
        below = [job("Unit tests", 0, "skipped"), job("Release scripts", 1), job("Time budgets", 0, "skipped")]
        code, output, _ = self.judge([below, check(1, conclusion="failure"), check(1, conclusion="cancelled")] * 10 + [check(9)] * 10)
        self.assertEqual((1, "10"), (code, self.row(output, "Unit tests")[0]))

    def test_the_whole_run_is_judged_by_the_runs_with_device_tests(self):
        slow = [*check(5), job("Pictures", 12)]
        code, output, _ = self.judge([slow] * 6, main=[[job("Unit tests", 1)]] * 14)
        self.assertEqual(1, code)
        self.assertIn("::Whole run, without the waits for runners took 12.0 min in the middle of its last 6 runs", output)
        self.assertEqual(["6", "12.0 min", "12.0 min", "12.0 min", "none"], self.row(output, middle.ELAPSED, "Checks"), "No budget holds the time with the waits")

    def test_the_new_tests_are_held_to_their_own_budgets_by_the_longest_part_of_each_run(self):
        # The number of parts is another one in each run, and one part of each run is over the budget of 6 minutes.
        code, output, _ = self.judge([check(5)] * 5, repeated=[repeat(7), repeat(2, 7), repeat(2, 3, 8), repeat(8, 1), repeat(3, 7, 3)])
        self.assertEqual(1, code)
        self.assertIn("::New tests, Android * part * of * took 7.0 min in the middle of its last 5 runs and 7.0 min in the middle of the newest 3, over its budget of 6 min", output)
        self.assertEqual(["5", "7.0 min", "7.0 min", "8.0 min", "9 min"], self.row(output, "Whole run, without the waits for runners", "New tests"), "Not the budget of the checks")
        self.assertEqual(["5", "5.0 min", "5.0 min", "5.0 min", "10 min"], self.row(output, "Whole run, without the waits for runners", "Checks"))
        self.assertNotIn("New tests", output.split("#### New tests")[0], "Each budget has its row in one table")
        self.assertEqual(0, self.judge([check(5)] * 5, repeated=[repeat(5, 5, 5)] * 3 + [repeat(7)] * 5)[0], "Its newest runs are fast enough again")

    def test_runs_of_the_new_tests_that_cannot_be_read_fail(self):
        code, output, _ = self.judge([check(5)] * 5, repeated=[])
        self.assertEqual(1, code)
        self.assertIn("::error title=Time budget::No time of New tests could be read from GitHub", output)

    def nights(self, *damaged: float, **more) -> tuple[int, str, str]:
        """The check in a night in which the job with damaged answers took the first time, after nights with the other times, the newest one first."""
        return self.judge([check(5)] * 5, nights=[night(minutes) for minutes in damaged[1:]], tonight=night(damaged[0])[:-1], **more)

    def test_the_night_counts_a_job_that_failed_and_has_the_time_of_all_jobs(self):
        code, output, _ = self.judge([check(5)] * 5, nights=[night(26, "failure")] * 5, tonight=night(27, "failure")[:-1])
        self.assertEqual(1, code)
        self.assertIn("::Damaged answers took 26.0 min in the middle of its last 6 runs and 27.0 min in the newest one, over its budget of 20 min", output)
        self.assertEqual(["6", "46.0 min", "47.0 min", "47.0 min", "60 min"], self.row(output, "All jobs together"))

    def test_a_few_slow_nights_fail_nothing(self):
        # The first three nights with this job, whose budget came from one night of 18.6 minutes, and slow machines in up to three of seven nights.
        self.assertEqual(0, self.nights(17.5, 26.6, 28.4)[0])
        for slow in ({0}, {0, 1, 2}, {0, 3, 6}):
            code, output, _ = self.nights(*(26 if index in slow else 10 for index in range(20)))
            self.assertEqual(0, code, output)

    def test_a_nightly_job_that_got_slower_fails_on_the_fourth_night(self):
        codes = [self.nights(*[25] * slow, *[10] * 20)[0] for slow in range(1, 8)]
        self.assertEqual([0, 0, 0, 1, 1, 1, 1], codes)

    def test_the_first_night_in_which_a_job_is_fast_enough_again_is_green(self):
        self.assertEqual(1, self.nights(*[25] * 20)[0])
        for fast in range(1, 8):
            code, output, _ = self.nights(*[10] * fast, *[25] * 20)
            self.assertEqual(0, code, output)
        # A slow night right after it is red while the middle is over the budget.
        self.assertEqual(1, self.nights(25, 10, *[25] * 20)[0])

    def test_a_job_that_the_night_does_not_have_any_more_is_not_judged(self):
        old = [[*night(10), job("Android 36, wide tablet", 40)]] * 6
        code, output, _ = self.judge([check(5)] * 5, nights=old, tonight=night(10)[:-1])
        self.assertEqual(0, code, output)
        self.assertNotIn("wide tablet", output)
        self.assertEqual(["5", "1.0 min", "1.0 min", "1.0 min", "2 min"], self.row(self.judge([check(5)] * 5)[1], "Time budgets of the night"), "It begins after this check")

    def test_the_whole_night_is_judged_also_when_a_job_is_new_in_it(self):
        # No night before this one had the job, and a run by hand of the download queues alone is no whole night.
        old = [[job("Android 36, phone", 35), job("Damaged answers", 10)]] * 6
        queues = [job("Android ${{ matrix.api }}, ${{ matrix.screen.name }}", 0, "skipped"), job("Download queue of 10 songs, Android 36", 1)]
        for nights in (old, [queues, *old]):
            code, output, _ = self.judge([check(5)] * 5, nights=nights, tonight=[*old[0], job("Fuzzing", 40)])
            self.assertEqual(1, code)
            self.assertIn("::Whole run, without the waits for runners took 35.0 min in the middle of its last 7 runs and 40.0 min in the newest one, over its budget of 30 min", output)
            self.assertEqual(["7", "45.0 min", "85.0 min", "85.0 min", "60 min"], self.row(output, "All jobs together"))

    def test_a_budget_without_a_time_is_shown_as_not_judged(self):
        code, output, _ = self.judge([[job("Unit tests", 5)]] * 5, nights=[[job("Damaged answers", 10)]] * 5, tonight=[job("Damaged answers", 10)])
        self.assertEqual(0, code)
        for table, name, limit in (("Checks", "Whole run, without the waits for runners", 10), ("Checks", "Android * device tests, part * of 2", 8),
                                   ("Nightly run", "Whole run, without the waits for runners", 30), ("Nightly run", "All jobs together", 60),
                                   ("Nightly run", "Android *, *", 25)):
            self.assertEqual(["0", "", "", "", f"{limit} min, not judged, too few runs"], self.row(output, name, table))

    def test_a_question_that_github_refuses_is_asked_again(self):
        lists = ("event=pull_request", "branch=main&event=push", "branch=main", "tonight")
        code, output, _ = self.judge([check(5)] * 5, main=[check(5)] * 5, refused=dict.fromkeys(lists, 2))
        self.assertEqual((0, [middle.PAUSE] * 8), (code, self.slept), output)
        self.assertEqual("10", self.row(output, "Unit tests")[0])
        code, output, _ = self.judge([check(5)] * 5, refused={"tonight": 3})
        self.assertEqual(1, code)
        self.assertIn("::error title=Time budget::No time of this nightly run could be read from GitHub", output)

    def test_the_times_are_read_when_github_lists_every_other_job_as_ended(self):
        late = {**job("Fuzzing", 0), "status": "in_progress"}
        self.assertTrue(middle.ended([*night(10), GOES_ON]))
        self.assertTrue(middle.ended(night(10)), "The first attempt of a run whose failed jobs were started again")
        self.assertFalse(middle.ended([*night(10), late, GOES_ON]))
        self.assertFalse(middle.ended([]))
        answers = iter([[late, GOES_ON], [*night(10), GOES_ON]])
        with mock.patch.object(middle.time, "sleep"):
            self.assertEqual([*night(10), GOES_ON], middle.again(lambda: next(answers), middle.ended))

    def test_a_branch_that_repairs_a_slow_job_can_pass(self):
        code, output, _ = self.judge([check(9)] * 20, branch="faster-unit-tests")
        self.assertEqual(0, code)
        self.assertIn("::notice title=Time budget::Unit tests took 9.0 min", output)
        self.assertNotIn(str(TONIGHT), self.read, "The run of the branch is no run of main")
        self.assertEqual(0, self.nights(*[25] * 20, branch="shorter-night")[0])

    def test_times_that_cannot_be_read_fail(self):
        code, output, _ = self.judge([[]] * 20)
        self.assertEqual(1, code)
        self.assertIn("::error title=Time budget::No time of Checks could be read from GitHub", output)

    def test_runs_are_read_until_there_are_enough_times(self):
        # The newest runs give one time together: they are of one branch, or they stood below the top of a stack.
        for newest, source in ((check(9), "mine"), ([job("Release scripts", 1)], None)):
            sources = [source or f"below-{index}" for index in range(middle.BATCH + 5)] + [f"branch-{index}" for index in range(middle.RUNS)]
            code, output, _ = self.judge([newest] * (middle.BATCH + 5) + [check(9)] * middle.RUNS, sources=sources)
            self.assertEqual((1, "20"), (code, self.row(output, "Unit tests")[0]))

    def test_the_top_of_each_stack_is_found_behind_the_runs_of_the_pull_requests_below_it(self):
        # Stacks of ten, each pushed as a whole some times. The top alone has the slow jobs, its runs count once, and the runs on main left the device tests out.
        for pushes, times in ((1, 20), (3, 10), (6, 5)):
            stacks = [(stack, place) for stack in range(middle.PULL_REQUESTS) for _ in range(pushes) for place in range(10)][:middle.PULL_REQUESTS]
            code, output, _ = self.judge([check(9) if place == 0 else [job("Release scripts", 1)] for _, place in stacks], main=[[job("Release scripts", 1)]] * middle.RUNS,
                                         sources=[f"stack-{stack}-{place}" for stack, place in stacks])
            self.assertEqual((1, str(times)), (code, self.row(output, "Unit tests")[0]), pushes)
            self.assertEqual(str(times), self.row(output, "Whole run, without the waits for runners", "Checks")[0])

    def test_a_budget_that_holds_nothing_is_named_in_a_warning(self):
        code, output, _ = self.judge([[job("Unit tests", 5), job("Time budgets", 1)]] * 5)
        self.assertEqual(0, code)
        self.assertIn("::warning title=Time budget::Checks: fewer than 5 runs have a time for Whole run, without the waits for runners; Android * device tests, part * of 2\n", output)
        self.assertNotIn("::warning title=Time budget::New tests", output)
        self.assertNotIn("::warning title=Time budget::Checks", self.judge([check(5)] * 5)[1])

    def test_no_more_runs_are_read_than_the_check_needs(self):
        self.judge([check(5)] * middle.PULL_REQUESTS)
        self.assertEqual(middle.BATCH + 5 + 5 + 1, len(self.read), "One batch of the checks, the runs of the new tests, the nights and this night")


class Workflows(unittest.TestCase):
    def test_the_nightly_run_judges_the_middle_and_a_single_run_shows_its_times(self):
        nightly, checks = (yaml.safe_load((WORKFLOWS / name).read_text(encoding="utf-8"))["jobs"] for name in ("nightly.yml", "check.yml"))
        job, budgets = nightly["last-times"], json.loads((ROOT / ".github" / "time-budgets.json").read_text(encoding="utf-8"))
        judged, slack = [step for step in job["steps"] if "run" in step]
        self.assertEqual(("python3 scripts/check_middle_times.py", None), (judged["run"], judged.get("if")))
        self.assertEqual(("python3 scripts/limit_slack.py propose", "always()"), (slack["run"], slack["if"]))
        self.assertNotIn("continue-on-error", str(job))
        # The condition holds in every night, also when a job before it failed. Only a run by hand of the long download queues leaves the job out.
        # A night that the schedule leaves out has no times of its own to judge.
        self.assertEqual("${{ needs.start.outputs.run != 'false' && !cancelled() && !inputs.queues_only && (inputs.only || 'everything') == 'everything' }}", job["if"])
        # The times of this night are there when every other job has ended.
        self.assertEqual(set(nightly) - {"last-times", "budgets"}, set(job["needs"]))
        self.assertEqual({"contents": "read", "actions": "read"}, job["permissions"])
        # The device tests tell a whole night from a run by hand of the download queues. The pattern fits their jobs with and without parts in their
        # names, so that a night from before the parts still counts.
        self.assertEqual(["Android *, *, part * of 2"], [key for key in budgets["nightly"]["job_minutes"] if middle.limit_slack.fits({"name": key}, middle.DEVICES)])
        self.assertTrue(middle.limit_slack.fits({"name": "Android 29, phone"}, middle.DEVICES))
        names = {key: re.sub(r"\$\{\{.*?\}\}", "1", other["name"]) for key, other in nightly.items()}
        self.assertEqual(["device"], [key for key, name in names.items() if middle.limit_slack.fits({"name": name}, middle.DEVICES)])
        self.assertIn(job["name"], budgets["nightly"]["job_minutes"])
        self.assertNotIn("check_middle_times", str(checks))
        # The names and the budgets that the script looks for are those of the workflows.
        self.assertEqual(middle.check_job_times.SELF, checks["budgets"]["name"])
        self.assertTrue(set(middle.WHOLE) <= set(budgets["nightly"]))

    def test_every_budget_of_a_pull_request_is_held_to_the_runs_of_its_own_workflow(self):
        budgets = json.loads((ROOT / ".github" / "time-budgets.json").read_text(encoding="utf-8"))
        parts = {title: middle.part_of(budgets, title) for title in middle.WORKFLOWS}
        for key in ("job_minutes", "waits_for"):
            self.assertEqual(sorted(budgets[key]), sorted(name for part in parts.values() for name in part[key]), "A budget that no workflow has holds nothing")
        self.assertEqual(set(budgets["workflows"]), set(middle.WORKFLOWS) - {"Checks"})
        self.assertEqual({"Checks": budgets["check_minutes"], "New tests": budgets["workflows"]["New tests"]["check_minutes"]},
                         {title: part["check_minutes"] for title, part in parts.items()})
        for title, part in parts.items():
            loaded = yaml.safe_load((WORKFLOWS / middle.WORKFLOWS[title]).read_text(encoding="utf-8"))["jobs"]
            full = [job(re.sub(r"\$\{\{.*?\}\}", "1", entry["name"]), 1) for entry in loaded.values()]
            self.assertTrue(middle.complete(full, part), f"A run with every job of {title} is no whole run, so its budget holds nothing")
            self.assertFalse(middle.complete([listed for listed in full if not re.search(r"Android .*part", listed["name"])], part), title)


if __name__ == "__main__":
    unittest.main()
