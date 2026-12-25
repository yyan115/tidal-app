import datetime
import json
import os
import pathlib
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "nightly_state.py"
WORKFLOWS = ROOT / ".github" / "workflows"
sys.path.insert(0, str(SCRIPT.parent))
import nightly_state  # noqa: E402

REPO = "owner/repository"
HEAD = "d" * 40
NIGHTLY_RUNS = f"repos/{REPO}/actions/workflows/nightly.yml/runs?branch=main&status=completed&per_page=100"
OWN_RUNS = f"repos/{REPO}/actions/workflows/nightly.yml/runs?head_sha={HEAD}&status=completed&per_page=100"
PULLS = f"GET repos/{REPO}/pulls?state=open&per_page=100&page=1"

# A stand-in for the gh tool. PLAN gives, for each question ("METHOD path"), the answers in turn, and the last one repeats. An answer is a dictionary
# with stdout, stderr and exit. A question that the plan does not know fails and says so, so that a test notices a question that it did not plan.
FAKE_GH = """#!/usr/bin/env python3
import json, os, pathlib, sys
state = pathlib.Path(os.environ["FAKE_GH_STATE"])
args = sys.argv[1:]
method, path = ("GET", args[1]) if args[1] != "-X" else (args[2], args[3])
with (state / "calls.txt").open("a") as calls:
    calls.write(method + " " + path + "\\n")
plan = json.loads((state / "plan.json").read_text())
counts = json.loads((state / "counts.json").read_text()) if (state / "counts.json").exists() else {}
key = method + " " + path
if key not in plan:
    sys.stderr.write("no answer planned for " + key + "\\n")
    sys.exit(1)
n = counts.get(key, 0)
counts[key] = n + 1
(state / "counts.json").write_text(json.dumps(counts))
steps = plan[key]
step = steps[min(n, len(steps) - 1)]
sys.stdout.write(step.get("stdout", ""))
sys.stderr.write(step.get("stderr", ""))
sys.exit(step.get("exit", 0))
"""


def run(number: int, conclusion: str | None = "success", event: str = "schedule", sha: str | None = None, status: str = "completed", branch: str = "main",
        age: datetime.timedelta = datetime.timedelta(hours=1), attempt: int = 1) -> dict:
    created = (datetime.datetime.now(datetime.timezone.utc) - age).strftime("%Y-%m-%dT%H:%M:%SZ")
    return {"id": 1000 + number, "run_number": number, "event": event, "status": status, "conclusion": conclusion, "head_sha": sha or f"{number:040x}",
            "created_at": created, "run_attempt": attempt, "head_branch": branch, "updated_at": f"2026-12-{number:02d}T01:00:00Z", "html_url": f"https://github.com/{REPO}/actions/runs/{1000 + number}"}


def pull(number: int, head: str, below: int | None = None) -> dict:
    """An open pull request from the branch b-NUMBER, which goes into the branch of another one or into main."""
    return {"number": number, "created_at": "2026-12-01T00:00:00Z", "head": {"ref": f"b-{number}", "sha": head, "repo": {"full_name": REPO}},
            "base": {"ref": f"b-{below}" if below else "main", "sha": "0" * 40}}


def job(name: str, conclusion: str = "success", number: int = 1) -> dict:
    return {"id": number, "name": name, "conclusion": conclusion, "html_url": f"https://github.com/{REPO}/actions/runs/1/job/{number}"}


# The jobs of a full nightly run, and of a run of only the download queues, whose device jobs are skipped.
FULL = [job("Build for nightly device tests"), job("Android 29, phone"), job("Android 36, tablet"), job("Download queue of 10,000 songs, Android 29")]
QUEUES = [job("Build for nightly device tests"), job("Android 29, phone", "skipped"), job("Android 36, tablet", "skipped"), job("Download queue of 10,000 songs, Android 29")]
RED_JOBS = [job("Build for nightly device tests"), job("Android 36, tablet", "failure", 7), job("Android 29, phone", "timed_out", 8), job("Download queue of 10,000 songs, Android 29")]


def ok(body: object) -> dict:
    return {"stdout": json.dumps(body)}


def refused(code: int, message: str) -> dict:
    return {"exit": 1, "stdout": json.dumps({"message": message, "status": str(code)}), "stderr": f"gh: {message} (HTTP {code})\n"}


class Script(unittest.TestCase):
    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        self.state = self.folder / "state"
        self.state.mkdir()
        bin_folder = self.folder / "bin"
        bin_folder.mkdir()
        gh = bin_folder / "gh"
        gh.write_text(FAKE_GH)
        gh.chmod(gh.stat().st_mode | stat.S_IEXEC)
        self.plan: dict[str, list[dict]] = {}
        self.env = {"PATH": f"{bin_folder}{os.pathsep}{os.environ['PATH']}", "FAKE_GH_STATE": str(self.state), "GITHUB_REPOSITORY": REPO, "HEAD_SHA": HEAD,
                    "NIGHTLY_BRANCH": "main", "NIGHTLY_COMMIT": "e" * 40, "NIGHTLY_STATE_PAUSE_SECONDS": "0", "REFRESH_POLL_SECONDS": "0", "REFRESH_WAIT_SECONDS": "5"}

    def start(self, command: str, **env: str):
        (self.state / "plan.json").write_text(json.dumps(self.plan))
        return subprocess.run([sys.executable, str(SCRIPT), command], capture_output=True, text=True, env={**self.env, **env}, timeout=60)

    def calls(self) -> list[str]:
        return (self.state / "calls.txt").read_text().splitlines() if (self.state / "calls.txt").exists() else []

    def runs(self, *runs: dict) -> None:
        self.plan["GET " + NIGHTLY_RUNS] = [ok({"total_count": len(runs), "workflow_runs": list(runs)})]

    def own_runs(self, *runs: dict) -> None:
        """The nightly runs of the head commit, whose pull request stands alone when the test does not say otherwise."""
        self.plan.setdefault(PULLS, [ok([pull(1, HEAD)])])
        self.plan["GET " + OWN_RUNS] = [ok({"total_count": len(runs), "workflow_runs": list(runs)})]

    def jobs(self, number: int, jobs: list[dict]) -> None:
        self.plan[f"GET repos/{REPO}/actions/runs/{1000 + number}/jobs?per_page=100&page=1"] = [ok({"total_count": len(jobs), "jobs": jobs})]

    def commits(self, green: int, red: int, messages: list[str]) -> None:
        listed = [{"sha": f"{index:040x}", "commit": {"message": message + "\n\nbody"}} for index, message in enumerate(messages, start=500)]
        self.plan[f"GET repos/{REPO}/compare/{green:040x}...{red:040x}?per_page=1"] = [ok({"total_commits": len(listed), "commits": listed[:1]})]
        # The history goes on with the commits before the green run.
        older = [{"sha": "0" * 40, "commit": {"message": "Before the green run"}}]
        self.plan[f"GET repos/{REPO}/commits?sha={red:040x}&per_page=25"] = [ok([*reversed(listed), *older][:25])]


class Check(Script):
    def test_a_green_last_run_passes(self):
        self.runs(run(5), run(4, "failure"))
        self.jobs(5, FULL)
        done = self.start("check")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn("The last nightly run on main is green: run 5 (schedule)", done.stdout)
        # The older run is not read.
        self.assertEqual(["GET " + NIGHTLY_RUNS, f"GET repos/{REPO}/actions/runs/1005/jobs?per_page=100&page=1"], self.calls())

    def test_a_red_last_run_fails_and_names_the_run_its_failed_jobs_and_the_commits_since_the_last_green_run(self):
        self.runs(run(7, "failure"), run(6, "cancelled"), run(5, "success", event="workflow_dispatch"))
        self.jobs(7, RED_JOBS)
        self.jobs(5, FULL)
        self.own_runs()
        self.commits(5, 7, ["Add the queue", "Change the player", "Fix the search"])
        done = self.start("check")
        self.assertEqual(1, done.returncode, done.stdout)
        out = done.stdout
        self.assertIn("The last nightly run on main is red: run 7 (schedule), commit 0000000, ended 2026-12-07T01:00:00Z, https://github.com/owner/repository/actions/runs/1007", out)
        self.assertIn("Failed jobs (2):", out)
        self.assertLess(out.index("- Android 29, phone (timed_out)"), out.index("- Android 36, tablet (failure): https://github.com/owner/repository/actions/runs/1/job/7"))
        self.assertNotIn("Build for nightly device tests", out)
        self.assertNotIn("Before the green run", out)
        self.assertIn("Last green nightly run on main: run 5 (workflow_dispatch)", out)
        self.assertIn("Commits of main from that run to the red run (3), newest first:", out)
        self.assertLess(out.index("Fix the search"), out.index("Add the queue"))
        self.assertNotIn("body", out)
        self.assertIn("Revert the commit that broke the nightly first.", out)
        self.assertIn("needs a green run of the workflow Nightly of its own head commit", out)
        self.assertIn("gh workflow run nightly.yml --ref BRANCH", out)
        self.assertIn("::error title=Nightly state::The last nightly run on main is red, run 7:", out)

    def test_the_summary_of_the_run_holds_the_same_text(self):
        self.runs(run(7, "failure"))
        self.jobs(7, RED_JOBS)
        self.own_runs()
        summary = self.folder / "summary.md"
        done = self.start("check", GITHUB_STEP_SUMMARY=str(summary))
        self.assertEqual(1, done.returncode)
        self.assertIn("### Nightly state", summary.read_text())
        self.assertIn("Failed jobs (2):", summary.read_text())

    def test_a_red_last_run_passes_when_the_head_commit_has_a_green_run_of_its_own(self):
        self.runs(run(7, "failure"))
        self.jobs(7, RED_JOBS)
        self.own_runs(run(9, "success", event="workflow_dispatch", sha=HEAD, branch="fix"))
        self.jobs(9, FULL)
        done = self.start("check")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn("The last nightly run on main is red: run 7", done.stdout)
        self.assertIn(f"The head commit {HEAD[:7]} has a green run of the workflow Nightly of its own: run 9 (workflow_dispatch)", done.stdout)
        self.assertNotIn("::error", done.stdout)

    def test_a_red_last_run_fails_when_the_run_of_the_head_commit_is_red_cancelled_or_only_the_queues(self):
        for own, jobs in ((run(9, "failure", event="workflow_dispatch", sha=HEAD), RED_JOBS), (run(9, "cancelled", event="workflow_dispatch", sha=HEAD), FULL),
                          (run(9, "success", event="workflow_dispatch", sha=HEAD), QUEUES)):
            with self.subTest(conclusion=own["conclusion"]):
                self.plan = {}
                self.runs(run(7, "failure"), run(5))
                self.jobs(7, RED_JOBS)
                self.jobs(5, FULL)
                self.commits(5, 7, ["Add the queue"])
                self.own_runs(own)
                self.jobs(9, jobs)
                done = self.start("check")
                self.assertEqual(1, done.returncode, done.stdout)

    def test_a_green_run_of_the_head_commit_counts_when_a_later_run_of_it_is_red(self):
        self.runs(run(7, "failure"))
        self.jobs(7, RED_JOBS)
        self.own_runs(run(10, "failure", event="workflow_dispatch", sha=HEAD), run(9, "success", event="workflow_dispatch", sha=HEAD))
        self.jobs(10, RED_JOBS)
        self.jobs(9, FULL)
        self.assertEqual(0, self.start("check").returncode)

    def stack(self, *heads: str) -> None:
        """Open pull requests that stand on top of each other, with the lowest one first."""
        self.plan[PULLS] = [ok([pull(number, head, number - 1 or None) for number, head in enumerate(heads, 1)])]

    def runs_above(self, head: str, *runs: dict, holds: bool = True) -> None:
        """The nightly runs on the head of a pull request above, and whether that head holds the commit that is checked."""
        self.plan["GET " + OWN_RUNS.replace(HEAD, head)] = [ok({"workflow_runs": list(runs)})]
        self.plan[f"GET repos/{REPO}/compare/{HEAD}...{head}?per_page=1"] = [ok({"merge_base_commit": {"sha": HEAD if holds else "0" * 40}})]

    def test_a_green_run_of_the_top_of_a_stack_counts_for_the_pull_requests_below_it(self):
        middle, top = "b" * 40, "c" * 40
        self.runs(run(7, "failure"))
        self.jobs(7, RED_JOBS)
        self.jobs(9, FULL)
        self.own_runs()
        self.stack(HEAD, middle, top)
        self.runs_above(top, run(9, event="workflow_dispatch", sha=top))
        done = self.start("check")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn("The last nightly run on main is red: run 7", done.stdout)
        self.assertIn(f"The head of #3 above in the stack holds {HEAD[:7]} and has a green run of the workflow Nightly: run 9 (workflow_dispatch)", done.stdout)
        # The run of one in the middle holds everything below it as well.
        self.runs_above(top)
        self.runs_above(middle, run(9, event="workflow_dispatch", sha=middle))
        self.assertIn("The head of #2 above in the stack", self.start("check").stdout)

    def test_a_run_of_the_top_that_proves_nothing_for_this_commit_does_not_count(self):
        top = "c" * 40
        for name, runs, jobs, holds in (("red", [run(9, "failure", sha=top)], RED_JOBS, True), ("cancelled", [run(9, "cancelled", sha=top)], FULL, True),
                                        ("queues", [run(9, sha=top)], QUEUES, True), ("no run", [], FULL, True), ("other history", [run(9, sha=top)], FULL, False)):
            with self.subTest(name=name):
                self.plan = {}
                self.runs(run(7, "failure"))
                self.jobs(7, RED_JOBS)
                self.jobs(9, jobs)
                self.own_runs()
                self.stack(HEAD, top)
                self.runs_above(top, *runs, holds=holds)
                done = self.start("check")
                self.assertEqual(1, done.returncode, done.stdout)
                self.assertIn("The last nightly run on main is red: run 7", done.stdout)

    def test_a_green_run_below_or_beside_the_commit_does_not_count(self):
        self.runs(run(7, "failure"))
        self.jobs(7, RED_JOBS)
        self.own_runs()
        self.plan[PULLS] = [ok([pull(1, "a" * 40), pull(2, HEAD, 1)])]
        self.assertEqual(1, self.start("check").returncode, "The run of the one below does not hold this change")
        # Two pull requests go into the branch, so there is no top.
        self.plan[PULLS] = [ok([pull(1, HEAD), pull(2, "b" * 40, 1), pull(3, "c" * 40, 1)])]
        self.assertEqual(1, self.start("check").returncode)
        self.assertFalse([call for call in self.calls() if "a" * 40 in call or "b" * 40 in call])

    def test_a_stack_that_cannot_be_read_fails_the_job(self):
        self.runs(run(7, "failure"))
        self.jobs(7, RED_JOBS)
        self.own_runs()
        for answer in (refused(502, "Bad Gateway"), ok({"message": "x"}), ok([{"number": 1}])):
            self.plan[PULLS] = [answer]
            self.assert_fails_without_passing_blind(self.start("check"))

    def test_no_run_at_all_passes_and_says_so(self):
        self.runs()
        done = self.start("check")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn("No completed run of the workflow Nightly on main counts yet", done.stdout)
        self.assertIn("The job passes.", done.stdout)

    def test_a_cancelled_newest_run_does_not_count(self):
        self.runs(run(8, "cancelled"), run(7, "success"))
        self.jobs(7, FULL)
        done = self.start("check")
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("green: run 7", done.stdout)
        self.plan = {}
        self.runs(run(8, "cancelled"), run(7, "failure"), run(6))
        self.jobs(7, RED_JOBS)
        self.jobs(6, FULL)
        self.own_runs()
        self.commits(6, 7, ["Add the queue"])
        done = self.start("check")
        self.assertEqual(1, done.returncode)
        self.assertIn("The last nightly run on main is red: run 7", done.stdout)

    def test_only_runs_that_do_not_count_are_no_run(self):
        self.runs(run(8, "cancelled"), run(7, "skipped"), run(6, "neutral"), run(5, "action_required"))
        done = self.start("check")
        self.assertEqual(0, done.returncode)
        self.assertIn("No completed run of the workflow Nightly on main counts yet", done.stdout)

    def test_a_run_of_only_the_download_queues_does_not_count(self):
        self.runs(run(8, "success", event="workflow_dispatch"), run(7, "failure"))
        self.jobs(8, QUEUES)
        self.jobs(7, RED_JOBS)
        self.own_runs()
        done = self.start("check")
        self.assertEqual(1, done.returncode, done.stdout)
        self.assertIn("The last nightly run on main is red: run 7", done.stdout)
        self.assertIn("No green nightly run on main is among the newest runs", done.stdout)

    def test_a_red_run_of_only_the_download_queues_does_not_count_either(self):
        self.runs(run(8, "failure", event="workflow_dispatch"), run(7))
        self.jobs(8, [job("Build for nightly device tests"), job("Android 29, phone", "skipped"), job("Download queue of 10,000 songs, Android 29", "failure")])
        self.jobs(7, FULL)
        done = self.start("check")
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("The last nightly run on main is green: run 7", done.stdout)

    def test_a_workflow_that_did_not_start_is_red_and_a_run_started_in_another_way_does_not_count(self):
        self.runs(run(9, "success", event="push"), run(8, "startup_failure"), run(7))
        self.jobs(7, FULL)
        self.jobs(8, [])
        self.own_runs()
        self.commits(7, 8, ["Break the workflow"])
        done = self.start("check")
        self.assertEqual(1, done.returncode, done.stdout)
        self.assertIn("The last nightly run on main is red: run 8", done.stdout)
        self.assertIn("Break the workflow", done.stdout)
        self.assertIn("Failed jobs (0):\n- no job is listed as failed. Read the run.", done.stdout)

    def test_a_red_run_that_ran_the_commit_of_the_last_green_run_is_not_blamed_on_a_commit(self):
        self.runs(run(8, "failure", sha="a" * 40), run(7, sha="a" * 40))
        self.jobs(8, RED_JOBS)
        self.jobs(7, FULL)
        self.own_runs()
        done = self.start("check")
        self.assertEqual(1, done.returncode)
        self.assertIn("ran the same commit aaaaaaa. No commit of main caused the failure.", done.stdout)

    def test_a_long_list_of_failed_jobs_and_of_commits_is_cut_and_counted(self):
        many = [job("Build for nightly device tests"), job("Android 29, phone")] + [job(f"Android 3{n % 10}, size {n}", "failure", 100 + n) for n in range(30)]
        self.runs(run(8, "failure"), run(7))
        self.jobs(8, many)
        self.jobs(7, FULL)
        self.own_runs()
        self.commits(7, 8, [f"Change {n}" for n in range(40)])
        out = self.start("check").stdout
        self.assertIn("Failed jobs (30):", out)
        self.assertIn("- and 5 more", out)
        self.assertIn("Commits of main from that run to the red run (40), newest first:", out)
        self.assertIn("- and 15 older ones", out)
        self.assertIn("Change 39", out)
        self.assertNotIn("Change 14", out)
        self.assertLess(out.index("Change 39"), out.index("Change 15"), "The newest one is the first")

    def test_commits_that_cannot_be_listed_do_not_hide_the_red_state(self):
        self.runs(run(8, "failure"), run(7))
        self.jobs(8, RED_JOBS)
        self.jobs(7, FULL)
        self.own_runs()
        self.plan[f"GET repos/{REPO}/compare/{7:040x}...{8:040x}?per_page=1"] = [refused(404, "Not Found")]
        done = self.start("check")
        self.assertEqual(1, done.returncode)
        self.assertIn("The commits since then could not be listed: GET compare/", done.stdout)
        self.assertIn("Failed jobs (2):", done.stdout)

    def test_jobs_beyond_the_first_page_are_read(self):
        self.runs(run(8))
        self.plan[f"GET repos/{REPO}/actions/runs/1008/jobs?per_page=100&page=1"] = [ok({"jobs": [job(f"Build {n}") for n in range(100)]})]
        self.plan[f"GET repos/{REPO}/actions/runs/1008/jobs?per_page=100&page=2"] = [ok({"jobs": [job("Android 29, phone")]})]
        done = self.start("check")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn("green: run 8", done.stdout)

    def assert_fails_without_passing_blind(self, done) -> None:
        self.assertEqual(1, done.returncode, done.stdout)
        self.assertIn("::error title=Nightly state::", done.stdout)
        self.assertIn("The job fails, because a state that is not known is not a green one.", done.stdout)
        self.assertNotIn("The job passes", done.stdout)

    def test_an_answer_that_is_no_json_fails_the_job(self):
        self.plan["GET " + NIGHTLY_RUNS] = [{"stdout": "<html>Bad gateway</html>"}]
        done = self.start("check")
        self.assert_fails_without_passing_blind(done)
        self.assertIn("the answer is not JSON: '<html>Bad gateway</html>'", done.stdout)

    def test_an_empty_answer_fails_the_job(self):
        self.plan["GET " + NIGHTLY_RUNS] = [{"stdout": ""}]
        done = self.start("check")
        self.assert_fails_without_passing_blind(done)
        self.assertIn("the answer is empty", done.stdout)

    def test_a_refusal_fails_the_job(self):
        self.plan["GET " + NIGHTLY_RUNS] = [refused(403, "API rate limit exceeded")]
        done = self.start("check")
        self.assert_fails_without_passing_blind(done)
        self.assertIn("API rate limit exceeded", done.stdout)
        self.assertEqual(3, len(self.calls()), "Each question is tried three times")

    def test_an_answer_of_another_form_fails_the_job(self):
        for body in ({"message": "Workflow not found"}, ["a"], {"workflow_runs": {"a": 1}}, {"workflow_runs": [{"id": 1}]}, "text", None):
            with self.subTest(body=body):
                self.plan = {"GET " + NIGHTLY_RUNS: [ok(body)]}
                self.assert_fails_without_passing_blind(self.start("check"))

    def test_a_refused_list_of_jobs_or_of_the_runs_of_the_head_commit_fails_the_job(self):
        self.runs(run(8))
        self.plan[f"GET repos/{REPO}/actions/runs/1008/jobs?per_page=100&page=1"] = [refused(500, "Server Error")]
        self.assert_fails_without_passing_blind(self.start("check"))
        self.plan = {}
        self.runs(run(8, "failure"))
        self.jobs(8, RED_JOBS)
        self.plan["GET " + OWN_RUNS] = [{"stdout": "no json"}]
        self.assert_fails_without_passing_blind(self.start("check"))

    def test_an_answer_that_comes_after_a_failed_try_is_used(self):
        self.runs(run(8))
        self.plan["GET " + NIGHTLY_RUNS].insert(0, refused(502, "Bad Gateway"))
        self.jobs(8, FULL)
        done = self.start("check")
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertEqual(2, len([call for call in self.calls() if call == "GET " + NIGHTLY_RUNS]))

    def test_the_job_needs_the_commit_and_the_repository_and_a_known_command(self):
        for name in ("HEAD_SHA", "GITHUB_REPOSITORY"):
            env = {**self.env}
            del env[name]
            done = subprocess.run([sys.executable, str(SCRIPT), "check"], capture_output=True, text=True, env=env)
            self.assertEqual(2, done.returncode)
            self.assertIn(f"{name} is not set.", done.stderr)
        self.assertEqual(2, subprocess.run([sys.executable, str(SCRIPT), "other"], capture_output=True, text=True, env=self.env).returncode)
        self.assertEqual(2, subprocess.run([sys.executable, str(SCRIPT)], capture_output=True, text=True, env=self.env).returncode)


class Refresh(Script):
    def check_runs(self, head: str, event: str, *runs: dict) -> None:
        self.plan[f"GET repos/{REPO}/actions/workflows/check.yml/runs?head_sha={head}&event={event}&per_page=10"] = [ok({"workflow_runs": list(runs)})]

    def check_jobs(self, run_id: int, *jobs: dict) -> None:
        self.plan[f"GET repos/{REPO}/actions/runs/{run_id}/jobs?per_page=100&page=1"] = [ok({"jobs": list(jobs)})]

    def current(self, run_id: int, *answers: dict) -> None:
        self.plan[f"GET repos/{REPO}/actions/runs/{run_id}"] = [ok(answer) for answer in answers]

    def started(self) -> list[str]:
        return [call for call in self.calls() if call.startswith("POST")]

    def test_a_nightly_run_on_main_starts_the_job_again_in_the_newest_run_of_every_open_pull_request(self):
        self.plan[PULLS] = [ok([pull(1, "a" * 40), pull(2, "b" * 40)])]
        self.check_runs("a" * 40, "pull_request", run(28, branch="one", event="pull_request"), run(30, branch="one", event="pull_request"))
        self.check_runs("a" * 40, "workflow_dispatch")
        self.check_runs("b" * 40, "pull_request", run(31, branch="two", event="pull_request"))
        self.check_runs("b" * 40, "workflow_dispatch")
        for number in (30, 31):
            self.current(1000 + number, run(number, branch="x", event="pull_request"))
            self.check_jobs(1000 + number, job("Release scripts", number=1), job("Nightly state", "failure", 50 + number))
            self.plan[f"POST repos/{REPO}/actions/jobs/{50 + number}/rerun"] = [{"stdout": ""}]
        done = self.start("refresh")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertEqual([f"POST repos/{REPO}/actions/jobs/80/rerun", f"POST repos/{REPO}/actions/jobs/81/rerun"], self.started())
        self.assertEqual(2, done.stdout.count("Started the job Nightly state again"))

    def test_a_nightly_run_on_another_branch_starts_the_job_again_on_its_own_commit_and_below_it_in_the_stack(self):
        below, sha, above = "b" * 40, "c" * 40, "d" * 40
        self.plan[PULLS] = [ok([pull(3, above, 2), pull(2, sha, 1), pull(1, below), pull(7, "a" * 40)])]
        self.check_runs(sha, "pull_request", run(40, event="pull_request", branch="b-2"))
        self.check_runs(sha, "workflow_dispatch", run(41, event="workflow_dispatch", branch="b-2"))
        self.check_runs(below, "pull_request", run(42, event="pull_request", branch="b-1"))
        self.check_runs(below, "workflow_dispatch")
        for number in (40, 41, 42):
            self.current(1000 + number, run(number, event="pull_request"))
            self.check_jobs(1000 + number, job("Nightly state", number=60 + number))
            self.plan[f"POST repos/{REPO}/actions/jobs/{60 + number}/rerun"] = [{"stdout": "{}"}]
        done = self.start("refresh", NIGHTLY_BRANCH="b-2", NIGHTLY_COMMIT=sha)
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertEqual([f"POST repos/{REPO}/actions/jobs/{number}/rerun" for number in (100, 101, 102)], self.started())
        # A branch without a pull request has its own runs alone.
        self.plan[PULLS] = [ok([])]
        self.start("refresh", NIGHTLY_BRANCH="b-2", NIGHTLY_COMMIT=sha)
        self.assertEqual(5, len(self.started()))

    def test_a_run_without_the_job_is_left_alone(self):
        self.plan[PULLS] = [ok([pull(1, "a" * 40)])]
        self.check_runs("a" * 40, "pull_request", run(30, branch="one", event="pull_request"))
        self.check_runs("a" * 40, "workflow_dispatch")
        self.current(1030, run(30, event="pull_request"))
        self.check_jobs(1030, job("Release scripts"))
        done = self.start("refresh")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn("has no job Nightly state", done.stdout)
        self.assertFalse(self.started())

    def test_no_open_pull_request_starts_nothing(self):
        self.plan[PULLS] = [ok([])]
        done = self.start("refresh")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn("No run of the workflow Check holds the nightly state", done.stdout)

    def test_a_run_that_goes_on_is_waited_for_and_then_the_job_starts_again(self):
        self.plan[PULLS] = [ok([pull(1, "a" * 40)])]
        self.check_runs("a" * 40, "pull_request", run(30, status="in_progress", conclusion=None, event="pull_request"))
        self.check_runs("a" * 40, "workflow_dispatch")
        self.current(1030, run(30, status="in_progress", conclusion=None), run(30, status="in_progress", conclusion=None), run(30))
        self.check_jobs(1030, job("Nightly state", number=70))
        self.plan[f"POST repos/{REPO}/actions/jobs/70/rerun"] = [{"stdout": ""}]
        done = self.start("refresh")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertEqual(2, done.stdout.count("Waiting for 1 run(s)"))
        self.assertIn("Started the job Nightly state again", done.stdout)

    def test_a_run_that_does_not_end_in_time_fails_the_job_and_names_the_run(self):
        self.plan[PULLS] = [ok([pull(1, "a" * 40)])]
        self.check_runs("a" * 40, "pull_request", run(30, status="in_progress", conclusion=None, event="pull_request"))
        self.check_runs("a" * 40, "workflow_dispatch")
        self.current(1030, run(30, status="in_progress", conclusion=None))
        done = self.start("refresh", REFRESH_WAIT_SECONDS="0")
        self.assertEqual(1, done.returncode)
        self.assertIn("did not end within 0 seconds, so the job Nightly state was not started again.", done.stdout)
        self.assertFalse(self.started())

    def test_a_refused_start_fails_the_job_and_the_other_runs_are_still_started(self):
        self.plan[PULLS] = [ok([pull(1, "a" * 40), pull(2, "b" * 40)])]
        self.check_runs("a" * 40, "pull_request", run(30, event="pull_request"))
        self.check_runs("a" * 40, "workflow_dispatch")
        self.check_runs("b" * 40, "pull_request", run(31, event="pull_request"))
        self.check_runs("b" * 40, "workflow_dispatch")
        for number in (30, 31):
            self.current(1000 + number, run(number))
            self.check_jobs(1000 + number, job("Nightly state", number=90 + number))
        self.plan[f"POST repos/{REPO}/actions/jobs/120/rerun"] = [refused(403, "Resource not accessible by integration")]
        self.plan[f"POST repos/{REPO}/actions/jobs/121/rerun"] = [{"stdout": ""}]
        done = self.start("refresh")
        self.assertEqual(1, done.returncode)
        self.assertIn("::error::Run 30 of the workflow Check: POST actions/jobs/120/rerun: Resource not accessible by integration", done.stdout)
        self.assertIn("Started the job Nightly state again in run 31", done.stdout)

    def test_a_run_that_github_does_not_start_again_is_named_and_fails_nothing(self):
        days = lambda count: datetime.timedelta(days=count)  # noqa: E731
        # The first two runs are closed. GitHub would refuse them, and the plan has no answer for such a question.
        old, often = run(30, "failure", event="pull_request", branch="b-1", age=days(45)), run(31, event="pull_request", branch="b-2", attempt=51)
        young, last = run(32, event="pull_request", branch="b-3", age=days(29.9)), run(33, event="pull_request", branch="b-4", attempt=50)
        runs = {"a" * 40: old, "b" * 40: often, "c" * 40: young, "d" * 40: last}
        self.plan[PULLS] = [ok([pull(number, head) for number, head in enumerate(runs, 1)])]
        for head, listed in runs.items():
            self.check_runs(head, "pull_request", listed)
            self.check_runs(head, "workflow_dispatch")
            self.current(listed["id"], listed)
            self.check_jobs(listed["id"], job("Nightly state", "failure", listed["run_number"]))
        for number in (32, 33):
            self.plan[f"POST repos/{REPO}/actions/jobs/{number}/rerun"] = [{"stdout": ""}]
        done = self.start("refresh")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertEqual([f"POST repos/{REPO}/actions/jobs/{number}/rerun" for number in (32, 33)], self.started())
        self.assertIn("run 30 of b-1 (pull_request), commit 0000000 was created 45 days ago, and GitHub starts no job of it again. A push to the branch", done.stdout)
        self.assertIn("run 31 of b-2 (pull_request), commit 0000000 was started again 50 times, and GitHub starts no job of it again.", done.stdout)
        self.assertNotIn("::error", done.stdout)
        # The limit of the age counts from the thirtieth day on.
        self.assertIsNone(nightly_state.closed(run(1, age=days(29.99))))
        self.assertEqual("was created 30 days ago", nightly_state.closed(run(1, age=days(30.01))))

    def test_an_answer_of_another_form_fails_the_job_and_the_other_runs_are_still_started(self):
        self.plan[PULLS] = [ok([pull(1, "a" * 40), pull(2, "b" * 40)])]
        self.check_runs("a" * 40, "pull_request", run(30, event="pull_request"))
        self.check_runs("a" * 40, "workflow_dispatch")
        self.check_runs("b" * 40, "pull_request", run(31, event="pull_request"))
        self.check_runs("b" * 40, "workflow_dispatch")
        self.current(1030, {"id": 1030})
        self.current(1031, run(31))
        self.check_jobs(1031, job("Nightly state", number=77))
        self.plan[f"POST repos/{REPO}/actions/jobs/77/rerun"] = [{"stdout": ""}]
        done = self.start("refresh")
        self.assertEqual(1, done.returncode)
        self.assertIn("::error::Run 30 of the workflow Check: an answer of GitHub has a form that this script does not know (KeyError: 'status')", done.stdout)
        self.assertEqual([f"POST repos/{REPO}/actions/jobs/77/rerun"], self.started())

    def test_a_pull_request_list_that_cannot_be_read_fails_the_job(self):
        for answer in (refused(403, "Forbidden"), {"stdout": "no json"}, ok({"message": "x"})):
            self.plan = {PULLS: [answer]}
            done = self.start("refresh")
            self.assertEqual(1, done.returncode, done.stdout)
            self.assertIn("::error title=Nightly state::", done.stdout)

    def test_the_job_needs_the_run_that_it_follows(self):
        env = {**self.env}
        del env["NIGHTLY_COMMIT"]
        done = subprocess.run([sys.executable, str(SCRIPT), "refresh"], capture_output=True, text=True, env=env)
        self.assertEqual(2, done.returncode)
        self.assertIn("NIGHTLY_COMMIT is not set.", done.stderr)


class Workflows(unittest.TestCase):
    """The workflows give the script what it reads, and nothing more."""

    def setUp(self):
        self.check = yaml.safe_load((WORKFLOWS / "check.yml").read_text(encoding="utf-8"))
        self.nightly = yaml.safe_load((WORKFLOWS / "nightly.yml").read_text(encoding="utf-8"))
        self.state = self.check["jobs"]["nightly-state"]

    def test_the_job_of_the_checks_is_named_as_the_script_expects(self):
        self.assertEqual(nightly_state.JOB, self.state["name"])
        self.assertEqual("Nightly state", self.state["name"])

    def test_the_job_runs_for_pull_requests_and_runs_by_hand_and_not_in_the_release_or_for_the_push_to_main(self):
        # A workflow that another workflow calls has the event of the caller, and its name is that of the caller's workflow, which is Release for the release.
        self.assertEqual("github.workflow == 'Check' && github.event_name != 'push'", self.state["if"])
        events = self.check[True]
        self.assertEqual({"push", "pull_request", "workflow_dispatch", "workflow_call"}, set(events))
        self.assertEqual(["main"], events["push"]["branches"])
        self.assertEqual("Check", self.check["name"])
        self.assertEqual("Release", yaml.safe_load((WORKFLOWS / "release.yml").read_text(encoding="utf-8"))["name"])

    def test_the_job_only_reads_and_gets_the_commit_of_the_pull_request(self):
        self.assertEqual({"contents": "read", "actions": "read", "pull-requests": "read"}, self.state["permissions"])
        step = self.state["steps"][1]
        self.assertEqual({"GH_TOKEN": "${{ github.token }}", "HEAD_SHA": "${{ github.event.pull_request.head.sha || github.sha }}"}, step["env"])
        self.assertEqual("python3 scripts/nightly_state.py check", step["run"])
        self.assertNotIn("continue-on-error", self.state)
        self.assertNotIn("continue-on-error", step)
        self.assertNotIn("needs", self.state)

    def test_the_job_is_started_again_when_the_whole_nightly_run_has_ended(self):
        # A job of the nightly run itself would start it while that run still goes on, and the job reads only runs that have ended. It would also need a list of all
        # jobs of the nightly run. GitHub starts this workflow after the whole run, whatever its jobs did, so a new job of the nightly run cannot be missing.
        refresh = yaml.safe_load((WORKFLOWS / "nightly-refresh.yml").read_text(encoding="utf-8"))
        self.assertEqual({"workflow_run": {"workflows": [self.nightly["name"]], "types": ["completed"]}}, refresh[True])
        (job,) = refresh["jobs"].values()
        self.assertNotIn("if", job)
        self.assertNotIn("nightly_state", (WORKFLOWS / "nightly.yml").read_text(encoding="utf-8"))
        take, start = job["steps"]
        self.assertEqual({"persist-credentials": False}, take["with"], "It takes the code of main")
        self.assertEqual("python3 scripts/nightly_state.py refresh", start["run"])
        self.assertEqual({"GH_TOKEN": "${{ github.token }}", "NIGHTLY_BRANCH": "${{ github.event.workflow_run.head_branch }}",
                          "NIGHTLY_COMMIT": "${{ github.event.workflow_run.head_sha }}"}, start["env"])

    def test_the_permission_to_start_a_job_again_is_given_to_that_job_only(self):
        writers = {}
        for path in WORKFLOWS.glob("*.yml"):
            workflow = yaml.safe_load(path.read_text(encoding="utf-8"))
            self.assertNotEqual("write", (workflow.get("permissions") or {}).get("actions"), path.name)
            writers |= {f"{path.name}:{key}": job_of["permissions"] for key, job_of in workflow["jobs"].items() if (job_of.get("permissions") or {}).get("actions") == "write"}
        self.assertEqual({"nightly-refresh.yml:refresh-nightly-state": {"contents": "read", "pull-requests": "read", "actions": "write"}}, writers)

    def test_the_names_that_the_script_reads_are_those_of_the_workflows(self):
        device = self.nightly["jobs"]["device"]["name"]
        rendered = re.sub(r"\$\{\{\s*matrix\.api\s*\}\}", "37.0", re.sub(r"\$\{\{\s*matrix\.screen\.name\s*\}\}", "small phone", device))
        self.assertRegex(rendered, nightly_state.DEVICE_JOB)
        self.assertNotRegex(self.nightly["jobs"]["large-queues"]["name"], nightly_state.DEVICE_JOB)
        self.assertNotRegex(self.nightly["jobs"]["generated-cases"]["name"], nightly_state.DEVICE_JOB)
        self.assertTrue((WORKFLOWS / nightly_state.NIGHTLY).exists())
        self.assertTrue((WORKFLOWS / nightly_state.CHECK).exists())
        self.assertEqual("Nightly", self.nightly["name"])

    def test_the_run_of_only_the_download_queues_skips_the_device_jobs(self):
        # A run by hand with only the download queues skips these jobs, and a run that skips them does not count.
        self.assertIn("!inputs.queues_only", self.nightly["jobs"]["device"]["if"])
        self.assertIn("queues_only", self.nightly[True]["workflow_dispatch"]["inputs"])


if __name__ == "__main__":
    unittest.main()
