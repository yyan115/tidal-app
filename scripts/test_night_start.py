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

FOLDER = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(FOLDER))
import night_start  # noqa: E402
import nightly_halves  # noqa: E402
import nightly_state  # noqa: E402

COMMIT = "ab12" * 10
DAY = "2026-01-02"
EXPECTED = ["Android 29, phone, part 1 of 2", "Android 29, phone, part 2 of 2"]


class GitHub:
    """A stand-in for the questions of the script."""

    def __init__(self, runs=(), jobs=None, under_way=None, refuses=False):
        self.runs, self.of, self.under_way, self.refuses = list(runs), jobs or {}, under_way or {}, refuses

    def items(self, path, key):
        if self.refuses:
            raise nightly_state.GitHubError("GET: refused")
        assert path.startswith(f"actions/workflows/nightly.yml/runs?head_sha={COMMIT}&status=completed"), path
        return self.runs

    def jobs(self, run):
        return self.of[run]

    def call(self, path):
        status = path.split("status=")[1].split("&")[0]
        assert path.startswith("actions/runs?event=pull_request&"), path
        return {"total_count": self.under_way.get(status, 0), "workflow_runs": []}


def run(number, conclusion="success", day=DAY):
    return {"id": number, "run_number": number, "conclusion": conclusion, "created_at": f"{day}T03:00:00Z", "event": "workflow_dispatch", "head_sha": COMMIT,
            "updated_at": f"{day}T05:00:00Z", "html_url": f"https://github.test/runs/{number}"}


def jobs(*conclusions):
    return [{"name": name, "conclusion": conclusion} for name, conclusion in zip(EXPECTED, conclusions)]


class Decide(unittest.TestCase):
    def decide(self, github):
        return night_start.decide(github, COMMIT, 99, DAY, EXPECTED)

    def test_a_night_takes_every_runner_while_no_check_of_a_pull_request_is_under_way_and_half_of_them_while_one_is(self):
        self.assertEqual((True, 40), self.decide(GitHub())[:2])
        for status in night_start.UNDER_WAY:
            runs, parallel, reason = self.decide(GitHub(under_way={status: 1}))
            self.assertEqual((True, 20), (runs, parallel), status)
            self.assertIn("1 runs of pull requests are under way", reason)

    def test_a_whole_night_of_the_same_commit_and_day_leaves_the_night_out(self):
        for conclusion, of in (("success", jobs("success", "success")), ("failure", jobs("failure", "success")), ("failure", jobs("timed_out", "failure"))):
            runs, _, reason = self.decide(GitHub([run(5, conclusion)], {5: of}))
            self.assertFalse(runs, conclusion)
            self.assertIn("A whole night has already run", reason)
            self.assertIn("run 5", reason)

    def test_no_run_that_did_not_run_every_device_job_leaves_the_night_out(self):
        for of in (jobs("success", "skipped"), jobs("skipped", "skipped"), jobs("success"), jobs("success", "cancelled"), []):
            self.assertTrue(self.decide(GitHub([run(5)], {5: of}))[0], of)

    def test_no_cancelled_run_no_run_of_another_day_and_not_the_run_itself_leaves_the_night_out(self):
        whole = jobs("success", "success")
        self.assertTrue(self.decide(GitHub([run(5, "cancelled")], {5: whole}))[0])
        self.assertTrue(self.decide(GitHub([run(5, day="2026-01-01")], {5: whole}))[0])
        self.assertTrue(self.decide(GitHub([run(99)], {99: whole}))[0])


class Answer(unittest.TestCase):
    ENVIRONMENT = {"GITHUB_EVENT_NAME": "schedule", "GITHUB_REPOSITORY": "o/r", "GITHUB_SHA": COMMIT, "GITHUB_RUN_ID": "99"}

    def test_a_run_by_hand_runs_as_it_was_asked_for_and_asks_github_nothing(self):
        with mock.patch.object(nightly_state, "GitHub", side_effect=AssertionError("asked")):
            for given, expected in (({}, "20"), ({"PARALLEL": "6"}, "6")):
                runs, parallel, _ = night_start.answer({"GITHUB_EVENT_NAME": "workflow_dispatch", **given})
                self.assertEqual((True, expected), (runs, parallel))

    def test_the_schedule_runs_with_half_of_the_runners_when_github_cannot_be_asked(self):
        with mock.patch.object(nightly_state, "GitHub", return_value=GitHub(refuses=True)), contextlib.redirect_stdout(io.StringIO()) as printed:
            self.assertEqual((True, "20"), night_start.answer(self.ENVIRONMENT)[:2])
        self.assertIn("::warning title=Start of the night::", printed.getvalue())

    def test_the_schedule_is_held_to_the_device_jobs_of_the_workflow_of_this_commit(self):
        expected = nightly_halves.expected_jobs((FOLDER.parent / nightly_halves.WORKFLOW).read_text(encoding="utf-8"))
        whole = [{"name": name, "conclusion": "success"} for name in expected]
        github = GitHub([run(5, day=night_start.today())], {5: whole})
        with mock.patch.object(nightly_state, "GitHub", return_value=github):
            self.assertFalse(night_start.answer(self.ENVIRONMENT)[0])
            github.of[5] = whole[1:]
            self.assertEqual((True, "40"), night_start.answer(self.ENVIRONMENT)[:2])

    def test_the_answer_goes_to_the_workflow(self):
        folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, folder, True)
        environment = {"GITHUB_EVENT_NAME": "workflow_dispatch", "PARALLEL": "12", "GITHUB_OUTPUT": str(folder / "output"), "GITHUB_STEP_SUMMARY": str(folder / "summary")}
        with mock.patch.dict(os.environ, environment), contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(0, night_start.main([]))
        self.assertEqual("run=true\nparallel=12\n", (folder / "output").read_text(encoding="utf-8"))
        self.assertIn("12 device jobs at a time", (folder / "summary").read_text(encoding="utf-8"))


class LeftOut(unittest.TestCase):
    def test_only_a_run_with_the_step_that_leaves_the_night_out_is_one(self):
        start = {"name": nightly_halves.START_JOB, "conclusion": "success"}
        self.assertFalse(nightly_halves.left_out([{**start, "steps": [{"name": nightly_halves.LEFT_OUT, "conclusion": "skipped"}]}]))
        self.assertFalse(nightly_halves.left_out([start]))
        self.assertTrue(nightly_halves.left_out([{**start, "steps": [{"name": nightly_halves.LEFT_OUT, "conclusion": "success"}]}]))


if __name__ == "__main__":
    unittest.main()
