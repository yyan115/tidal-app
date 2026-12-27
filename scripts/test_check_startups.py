import datetime
import json
import os
import pathlib
import stat
import subprocess
import sys
import tempfile
import unittest

import yaml

import check_startups

ROOT = pathlib.Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "check_startups.py"
REPOSITORY = "owner/app"
NOW = datetime.datetime(2026, 12, 27, 1, 30, tzinfo=datetime.timezone.utc)
NIGHT = "2026-12-26T01:17:00Z"


def run(number: int, conclusion: str | None = "startup_failure", file: str = "base-change.yml", at: str = "2026-12-26T12:00:00Z", **other) -> dict:
    path = f".github/workflows/{file}"
    return {"id": number, "name": "Change of a base", "path": path, "conclusion": conclusion, "event": "pull_request_target", "head_branch": "b-1",
            "head_repository": {"full_name": REPOSITORY}, "display_title": "A title", "created_at": at,
            "html_url": f"https://github.com/{REPOSITORY}/actions/runs/{number}", **other}


def night(number: int, conclusion: str | None = "success", at: str = NIGHT) -> dict:
    return {"id": number, "conclusion": conclusion, "created_at": at}


class FakeGitHub:
    repository = REPOSITORY

    def __init__(self, *runs: dict):
        self.runs = sorted(runs, key=lambda run: run["created_at"], reverse=True)
        self.nights = [night(1)]
        self.asked: list[str] = []

    def get(self, path: str):
        self.asked.append(path)
        if path == "actions/workflows/nightly.yml/runs?branch=main&event=schedule&status=completed&per_page=20":
            return {"workflow_runs": self.nights}
        if path.startswith("actions/runs?per_page=100&page="):
            page = int(path.rsplit("=", 1)[1])
            return {"workflow_runs": self.runs[(page - 1) * 100:page * 100]}
        raise AssertionError(f"The script asked for {path}")


class Check(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = pathlib.Path(folder.name)
        (self.root / ".github" / "workflows").mkdir(parents=True)
        for file in ("base-change.yml", "check.yml", "nightly.yml", "stack-results.yml"):
            (self.root / ".github" / "workflows" / file).write_text("")

    def found(self, *runs: dict, github: FakeGitHub | None = None, current: int = 0) -> list[str]:
        return check_startups.check(github or FakeGitHub(*runs), current, NOW, self.root)[1]

    def named(self, *runs: dict) -> list[str]:
        return check_startups.check(FakeGitHub(*runs), 0, NOW, self.root)[2]

    def test_a_workflow_that_ended_with_startup_failure_is_named_with_its_newest_run(self):
        (line,) = self.found(run(51), run(52, at="2026-12-26T13:00:00Z"))
        self.assertEqual(f"Change of a base (.github/workflows/base-change.yml) did not start in 2 runs since {NIGHT}. Newest: https://github.com/owner/app/actions/runs/52", line)
        (line,) = self.found(run(51))
        self.assertIn("did not start in 1 run since", line)

    def test_a_file_that_github_cannot_read_is_named_by_its_path(self):
        unreadable = run(53, "failure", "check.yml", event="push", head_branch="main", name=".github/workflows/check.yml")
        (line,) = self.found(unreadable)
        self.assertIn(".github/workflows/check.yml (.github/workflows/check.yml) did not start", line)

    def test_each_workflow_has_a_line_of_its_own(self):
        lines = self.found(run(1), run(2, file="check.yml", name="Check"), run(3, file="check.yml", name="Check"))
        self.assertEqual(["Change of a base", "Check"], [line.split(" (")[0] for line in lines])

    def test_a_run_that_started_is_no_matter_how_it_ended(self):
        for conclusion in ("success", "failure", "cancelled", "skipped", "timed_out", "action_required", None):
            self.assertEqual([], self.found(run(1, conclusion)), conclusion)

    def test_only_a_run_that_took_the_file_of_main_fails_the_check_and_the_others_are_named(self):
        unreadable = {"conclusion": "failure", "name": ".github/workflows/base-change.yml"}
        # The lines that fail the check and the lines that only name a run.
        counted = lambda **run_of: (len(self.found(run(1, **run_of))), len(self.named(run(1, **run_of))))  # noqa: E731
        for fault in ({}, unreadable):
            # GitHub takes the file of main for these events, whatever branch the run names.
            for event in ("schedule", "workflow_run", "pull_request_target", "repository_dispatch", "branch_protection_rule", "check_run", "check_suite", "delete",
                          "discussion", "discussion_comment", "fork", "gollum", "issue_comment", "issues", "label", "milestone", "page_build", "public", "status", "watch"):
                self.assertEqual((1, 0), counted(event=event, head_branch="try-something", **fault), event)
            for event in ("push", "workflow_dispatch"):
                self.assertEqual((1, 0), counted(event=event, head_branch="main", **fault), event)
                self.assertEqual((0, 1), counted(event=event, head_branch="scratch-night", **fault), event)
            # A pull request takes a file of its own, also one from the branch main of a fork.
            for event in ("pull_request", "pull_request_review", "pull_request_review_comment", "merge_group", "create", "release", "deployment"):
                self.assertEqual((0, 1), counted(event=event, head_branch="main", **fault), event)
        (line,) = self.named(run(51, event="pull_request"))
        self.assertEqual(f"Not the file of main: Change of a base (.github/workflows/base-change.yml) did not start in 1 run since {NIGHT}. "
                         "Newest: https://github.com/owner/app/actions/runs/51", line)

    def test_a_failed_hold_of_a_changed_base_is_named_apart(self):
        hold = lambda **other: run(60, **{"conclusion": "failure", "file": "stack-results.yml", "name": "Stack results", "event": "workflow_run",  # noqa: E731
                                          "display_title": "Hold after a change of a base", **other})
        self.assertEqual([], self.found(hold()))
        self.assertEqual(["A changed base was not held, because this run of Stack results failed: https://github.com/owner/app/actions/runs/60"], self.named(hold()))
        # A hold that passed, a failed report of the stacks and a run of another workflow with the title of a hold say nothing.
        for other in (hold(conclusion="success"), hold(display_title="Stack results"), hold(path=".github/workflows/check.yml")):
            self.assertEqual([], self.named(other))

    def test_a_workflow_that_the_checkout_does_not_have_does_not_count(self):
        self.assertEqual([], self.found(run(1, file="scratch.yml"), run(2, path="dynamic/dependabot/dependabot-updates")))
        # GitHub writes the reference after the path of some runs.
        self.assertEqual(1, len(self.found(run(3, path=".github/workflows/check.yml@main"))))

    def test_the_runs_since_the_night_before_count(self):
        self.assertEqual([], self.found(run(1, at="2026-12-26T01:16:59Z")))
        self.assertEqual(1, len(self.found(run(1, at=NIGHT))))

    def test_the_night_before_is_the_newest_earlier_one_that_the_schedule_started_and_that_ended(self):
        github = FakeGitHub(run(1, at="2026-12-23T12:00:00Z"))
        github.nights = [night(9, None, "2026-12-27T01:17:00Z"), night(8, "startup_failure", "2026-12-26T01:17:00Z"), night(7, "cancelled", "2026-12-25T01:17:00Z"),
                         night(6, "failure", "2026-12-23T01:17:00Z"), night(5, "success", "2026-12-22T01:17:00Z")]
        self.assertEqual(1, len(self.found(github=github)))
        # A night that did not start is found by the next one, which looks back to the night before it.
        github.runs.insert(0, run(2, file="nightly.yml", name="Nightly", event="schedule", at="2026-12-26T01:17:00Z"))
        self.assertEqual(2, len(self.found(github=github)))
        # The run of the check is no night before.
        self.assertEqual("2026-12-22T01:17:00Z", check_startups.since(github, 6, NOW))

    def test_without_a_night_before_the_last_seven_days_count(self):
        github = FakeGitHub()
        github.nights = []
        self.assertEqual("2026-12-20T01:30:00Z", check_startups.since(github, 0, NOW))

    def test_the_pages_of_the_runs_are_read_until_one_is_older(self):
        old = [run(1000 + number, "success", at="2026-12-25T12:00:00Z") for number in range(150)]
        new = [run(number, "success", at="2026-12-26T13:00:00Z") for number in range(250)]
        github = FakeGitHub(*new, run(999), *old)
        self.assertEqual(1, len(self.found(github=github)))
        self.assertEqual([f"actions/runs?per_page=100&page={page}" for page in (1, 2, 3, 4)], github.asked[1:])

    def test_more_runs_than_are_read_fail_the_check(self):
        github = FakeGitHub(*(run(number, "success") for number in range(100 * check_startups.PAGES)))
        with self.assertRaisesRegex(check_startups.NotProved, "not all of them were looked at"):
            self.found(github=github)


class Script(unittest.TestCase):
    """The script as the night starts it, with a stand-in for the GitHub command line tool."""

    def start(self, answers: dict, branch: str = "main"):
        with tempfile.TemporaryDirectory() as name:
            folder = pathlib.Path(name)
            (folder / "gh").write_text(f"""#!{sys.executable} -I
import json, pathlib, sys
folder = pathlib.Path({name!r})
answers = json.loads((folder / "answers.json").read_text())
if sys.argv[2] not in answers: sys.exit("HTTP 502")
print(json.dumps(answers[sys.argv[2]]))
""", encoding="utf-8")
            (folder / "gh").chmod(stat.S_IRWXU)
            (folder / "answers.json").write_text(json.dumps(answers))
            env = {**os.environ, "PATH": f"{name}:{os.environ['PATH']}", "GITHUB_REPOSITORY": REPOSITORY, "GITHUB_REF_NAME": branch, "GITHUB_RUN_ID": "2",
                   "GITHUB_STEP_SUMMARY": f"{name}/summary", "DECISION_WAIT_SECONDS": "0"}
            done = subprocess.run([sys.executable, str(SCRIPT)], env=env, capture_output=True, text=True, timeout=60)
            return done, (folder / "summary").read_text() if (folder / "summary").exists() else ""

    def answers(self, *runs: dict) -> dict:
        github = FakeGitHub(*runs)
        paths = ("actions/workflows/nightly.yml/runs?branch=main&event=schedule&status=completed&per_page=20", "actions/runs?per_page=100&page=1")
        return {f"repos/{REPOSITORY}/{path}": github.get(path) for path in paths}

    def test_a_workflow_that_did_not_start_fails_the_job_of_main_with_its_name_and_link(self):
        done, summary = self.start(self.answers(run(51)))
        self.assertEqual(1, done.returncode, done.stdout + done.stderr)
        line = f"Change of a base (.github/workflows/base-change.yml) did not start in 1 run since {NIGHT}. Newest: https://github.com/owner/app/actions/runs/51"
        self.assertIn(f"::error title=Workflow did not start::{line}", done.stdout)
        self.assertIn(f"- {line}", summary)

    def test_another_branch_only_shows_what_it_found(self):
        done, _ = self.start(self.answers(run(51)), branch="a-fix")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn("::notice title=Workflow did not start::Change of a base", done.stdout)

    def test_a_failed_hold_is_a_warning_and_does_not_fail_the_job(self):
        held = run(60, "failure", "stack-results.yml", name="Stack results", event="workflow_run", display_title=check_startups.HOLD)
        done, summary = self.start(self.answers(held))
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn("::warning title=Run to look at::A changed base was not held", done.stdout)
        self.assertIn("runs/60", summary)

    def test_a_night_without_such_a_run_passes(self):
        done, summary = self.start(self.answers(run(51, "success")))
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn(f"Every workflow started since {NIGHT}.", summary)

    def test_runs_that_cannot_be_read_fail_the_job_on_every_branch(self):
        for branch in ("main", "a-fix"):
            done, _ = self.start({}, branch=branch)
            self.assertEqual(1, done.returncode)
            self.assertIn("The runs could not be read", done.stdout)


class Night(unittest.TestCase):
    def test_the_nightly_run_looks_for_workflows_that_did_not_start(self):
        jobs = yaml.safe_load((ROOT / ".github" / "workflows" / "nightly.yml").read_text(encoding="utf-8"))["jobs"]
        job = jobs["startups"]
        self.assertEqual({"contents": "read", "actions": "read"}, job["permissions"])
        self.assertEqual("${{ !inputs.queues_only && (inputs.only || 'everything') == 'everything' }}", job["if"])
        self.assertNotIn("needs", job, "A build that fails does not keep it from looking")
        step = job["steps"][-1]
        self.assertEqual("python3 scripts/check_startups.py", step["run"])
        self.assertEqual({"GH_TOKEN": "${{ github.token }}"}, step["env"])
        for part in (job, *job["steps"]):
            self.assertNotIn("continue-on-error", part)
        # The check knows a hold by the name that stack-results.yml gives its run.
        results = yaml.safe_load((ROOT / ".github" / "workflows" / "stack-results.yml").read_text(encoding="utf-8"))
        self.assertIn(f"'{check_startups.HOLD}'", results["run-name"])


if __name__ == "__main__":
    unittest.main()