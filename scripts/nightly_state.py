#!/usr/bin/env python3
"""Keeps a change out of main while the last nightly run on main is red, and starts that check again in the pull requests when a nightly run has ended.

check is the job Nightly state of the workflow Check. It reads the newest completed run of the workflow Nightly on main that counts, and fails when
that run is red. A run counts when it ran by the schedule or by hand and ended green or red. A cancelled run does not count, and a run of only the
long download queues and a night that the schedule left out do not count, because their device jobs were skipped. A run that ended green but lacks a device job of the matrix that the workflow
has at its commit, such as one part of a pair of an Android version and a screen, or in which such a job did not pass, is red
(scripts/nightly_halves.py). A run in which a job was cancelled ends as cancelled and does not count, as before. The job passes when the commit that it checks,
HEAD_SHA, has a green run of the workflow Nightly of its own, which a person starts by hand on the branch. That is how a fix of the nightly gets in. In a stack of pull requests a green run
on the head of one above counts as well, when that head holds the commit, so one run on the top is enough for the whole stack. The job also passes when
no run counts yet, and says so. When it fails it names the run, the jobs that failed in it, the last green run and the commits of main since then,
so that the commit that broke the nightly can be found.
Whatever GitHub answers that this script cannot read, such as a refusal, an answer that is no JSON or an answer of another form, fails the job. A
state that is not known is never a green one.

refresh is the workflow Refresh of the nightly state, which GitHub starts after each run of the workflow Nightly has ended. It is no job of the nightly run,
because check reads only runs that have ended, and a job of the run itself would start it too early. It also needs no list of the jobs of the nightly run, so
no new job can be missing there. A pull request whose checks ran before the nightly run ended holds an old answer of the job Nightly state. After a run
on main, refresh starts that job again in the newest run of the workflow Check of every open pull request. After a run on another branch it does so in the
newest runs of the workflow Check on the commit of that run and on the heads of the pull requests below it in a stack. The job is started with POST
/actions/jobs/ID/rerun, which needs the permission actions: write. The jobs that need it, such as Full run, start again with it. The token also reads the open
pull requests and the contents of the repository, and it has no other permission.
The job is started again in a run that has ended, so a run that is still going is waited for. GitHub starts no job again in a run that was created AGAIN_DAYS
days ago or that was started again AGAIN_TIMES times. Such a run is named and left alone, because the pull request needs a push for a new answer, and the
refusal says nothing about the nightly run.

Usage: scripts/nightly_state.py check | refresh
GITHUB_REPOSITORY and GH_TOKEN say which repository to read. check reads HEAD_SHA. refresh reads NIGHTLY_BRANCH and NIGHTLY_COMMIT, which are those of
the nightly run. NIGHTLY_STATE_ATTEMPTS, 3 when it is not set, is the number of tries for each question to GitHub, and NIGHTLY_STATE_PAUSE_SECONDS,
5 when it is not set, is the time before the second try and twice that before the third. REFRESH_WAIT_SECONDS, 1500 when it is not set, is the
longest wait for a run that is still going, and REFRESH_POLL_SECONDS, 30 when it is not set, is the time between two looks at it.
"""
import base64
import datetime
import json
import os
import subprocess
import sys
import time

import stack_run
from nightly_halves import DEVICE_JOB, WORKFLOW, expected_jobs, missing_jobs

NIGHTLY = "nightly.yml"
CHECK = "check.yml"
# The job of check.yml that this script serves.
JOB = "Nightly state"
# How a run of the workflow Nightly can start. A run by hand on a branch is not a run on main, and the question names the branch.
EVENTS = ("schedule", "workflow_dispatch")
GREEN = ("success",)
RED = ("failure", "timed_out")
LISTED = 25
# https://docs.github.com/en/actions/how-tos/manage-workflow-runs/re-run-workflows-and-jobs
AGAIN_DAYS = 30
AGAIN_TIMES = 50


class GitHubError(Exception):
    """GitHub did not give an answer that the script can use."""


class GitHub:
    def __init__(self, repository: str):
        self.repository = repository
        self.attempts = max(1, int(os.environ.get("NIGHTLY_STATE_ATTEMPTS", "3")))
        self.pause = float(os.environ.get("NIGHTLY_STATE_PAUSE_SECONDS", "5"))
        self.jobs_of: dict[int, list[dict]] = {}
        self.expected_of: dict[str, list[str]] = {}

    def call(self, path: str, method: str = "GET") -> object:
        """The JSON answer of GitHub. A refusal, an error and an answer that is no JSON are asked again, and then they raise GitHubError."""
        command = ["gh", "api", *(["-X", method] if method != "GET" else []), f"repos/{self.repository}/{path}"]
        reason = ""
        for attempt in range(1, self.attempts + 1):
            done = subprocess.run(command, capture_output=True, text=True)
            text = done.stdout.strip()
            if done.returncode == 0:
                if method != "GET" and not text:
                    return {}
                try:
                    return json.loads(text)
                except ValueError:
                    reason = f"the answer is not JSON: {text[:200]!r}" if text else "the answer is empty"
            else:
                reason = (done.stderr.strip() or text or f"gh exited with {done.returncode}")[:300]
                try:
                    reason = f"{json.loads(text)['message']} ({reason})"
                except (ValueError, KeyError, TypeError):
                    pass
            if attempt < self.attempts:
                time.sleep(self.pause * attempt)
        raise GitHubError(f"{method} {path}: {reason}")

    # The name under which the functions of a stack ask.
    get = call

    def items(self, path: str, key: str) -> list[dict]:
        """One list of an answer of the form {key: [...]}."""
        answer = self.call(path)
        if not isinstance(answer, dict) or not isinstance(answer.get(key), list):
            raise GitHubError(f"GET {path}: the answer has no list {key}")
        return answer[key]

    def expected(self, sha: str) -> list[str]:
        """The names of the device jobs that the nightly workflow has at a commit."""
        if sha not in self.expected_of:
            answer = self.call(f"contents/{WORKFLOW}?ref={sha}")
            try:
                self.expected_of[sha] = expected_jobs(base64.b64decode(answer["content"]).decode())
            except (KeyError, TypeError, ValueError) as error:
                raise GitHubError(f"The workflow of the commit {sha[:7]} cannot be read: {error}") from None
        return self.expected_of[sha]

    def jobs(self, run: int, fresh: bool = False) -> list[dict]:
        """All jobs of the newest attempt of a run."""
        if fresh or run not in self.jobs_of:
            jobs: list[dict] = []
            page = 1
            while True:
                found = self.items(f"actions/runs/{run}/jobs?per_page=50&page={page}", "jobs")
                jobs += found
                if len(found) < 50:
                    break
                page += 1
            self.jobs_of[run] = jobs
        return self.jobs_of[run]


def colour(github: GitHub, run: dict) -> str | None:
    """green or red for a run of the workflow Nightly that counts, and None for one that does not."""
    if run.get("status") != "completed" or run.get("event") not in EVENTS:
        return None
    conclusion = run.get("conclusion")
    # A run that did not start has no jobs. The workflow of main that cannot start is a red nightly.
    if conclusion == "startup_failure":
        return "red"
    if conclusion not in GREEN + RED:
        return None
    jobs = github.jobs(run["id"])
    if not any(DEVICE_JOB.match(str(job["name"])) and job.get("conclusion") != "skipped" for job in jobs):
        return None
    return "green" if conclusion in GREEN and not missing_jobs(jobs, github.expected(run["head_sha"])) else "red"


def counting(github: GitHub, runs: list[dict]):
    """The runs that count, newest first, each with its colour. The runs are read one by one, so that no list of jobs is asked for more than needed."""
    for run in sorted(runs, key=lambda run: run["run_number"], reverse=True):
        found = colour(github, run)
        if found:
            yield run, found


def describe(run: dict) -> str:
    return f"run {run['run_number']} ({run['event']}), commit {run['head_sha'][:7]}, ended {run['updated_at']}, {run['html_url']}"


def failed_jobs(github: GitHub, run: dict) -> list[str]:
    jobs = sorted((job for job in github.jobs(run["id"]) if job.get("conclusion") in RED), key=lambda job: job["name"])
    lines = [f"- {job['name']} ({job['conclusion']}): {job.get('html_url', '')}" for job in jobs]
    title = "Failed jobs"
    if run.get("conclusion") in GREEN:
        # The run is green and counts as red because of the device jobs that it lacks.
        lines = [f"- {name}" for name in missing_jobs(github.jobs(run["id"]), github.expected(run["head_sha"]))]
        title = "Device jobs that did not pass"
    count = len(lines)
    if count > LISTED:
        lines[LISTED:] = [f"- and {count - LISTED} more"]
    return [f"{title} ({count}):", *(lines or ["- no job is listed as failed. Read the run."])]


def commits_since(github: GitHub, green: dict | None, red: dict) -> list[str]:
    if green is None:
        return ["No green nightly run on main is among the newest runs, so the commits of main since the last green run are not known."]
    if green["head_sha"] == red["head_sha"]:
        return [f"The last green nightly run on main, run {green['run_number']}, ran the same commit {red['head_sha'][:7]}. No commit of main caused the failure."]
    head = f"Last green nightly run on main: {describe(green)}"
    try:
        # GitHub gives the commits of a comparison in pages with the oldest first, so the newest ones are read from the history of the red run.
        total = github.call(f"compare/{green['head_sha']}...{red['head_sha']}?per_page=1")["total_commits"]
        commits = github.call(f"commits?sha={red['head_sha']}&per_page={LISTED}")[:total]
        lines = [f"- {commit['sha'][:7]} {(str(commit['commit']['message']).splitlines() or [''])[0]}" for commit in commits]
    except (GitHubError, KeyError, TypeError) as error:
        return [head, f"The commits since then could not be listed: {error}"]
    return [head, f"Commits of main from that run to the red run ({total}), newest first:", *lines, *([f"- and {total - LISTED} older ones"] if total > LISTED else [])]


def green_run_of(github: GitHub, commit: str) -> dict | None:
    """The newest green run of the workflow Nightly on a commit."""
    runs = github.items(f"actions/workflows/{NIGHTLY}/runs?head_sha={commit}&status=completed&per_page=100", "workflow_runs")
    return next((run for run, found in counting(github, runs) if found == "green"), None)


def in_stack(github: GitHub, commit: str) -> tuple[list[stack_run.Pull], list[stack_run.Pull]]:
    """The pull requests below and above the one whose head is the commit, both with the lowest first. Two empty lists without a clear stack."""
    pulls = stack_run.open_pulls(github)
    for pull in pulls:
        if pull.head == commit and pull.own:
            try:
                stack = stack_run.stack_of(pull, pulls)
            except stack_run.Unclear:
                break
            return stack[:stack.index(pull)], stack[stack.index(pull) + 1:]
    return [], []


def own_proof(github: GitHub, head: str) -> str | None:
    """The line that says which green nightly run lets the commit in although main is red."""
    own = green_run_of(github, head)
    if own:
        return f"The head commit {head[:7]} has a green run of the workflow Nightly of its own: {describe(own)}. The job passes."
    for pull in reversed(in_stack(github, head)[1]):
        found = green_run_of(github, pull.head)
        if found and stack_run.holds(github, pull.head, head):
            return f"The head of #{pull.number} above in the stack holds {head[:7]} and has a green run of the workflow Nightly: {describe(found)}. The job passes."
    return None


def report(lines: list[str]) -> None:
    text = "\n".join(lines)
    print(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
            summary.write("### Nightly state\n\n" + text + "\n\n")


def check(github: GitHub, head: str) -> int:
    runs = github.items(f"actions/workflows/{NIGHTLY}/runs?branch=main&status=completed&per_page=100", "workflow_runs")
    found = counting(github, runs)
    newest = next(found, None)
    if newest is None:
        report(["No completed run of the workflow Nightly on main counts yet, so there is no nightly state to hold a change back. A cancelled run and a run of "
                "only the download queues do not count. The job passes."])
        return 0
    run, state = newest
    if state == "green":
        report([f"The last nightly run on main is green: {describe(run)}."])
        return 0
    proof = own_proof(github, head)
    if proof:
        report([f"The last nightly run on main is red: {describe(run)}.", proof])
        return 0
    green = next((item[0] for item in found if item[1] == "green"), None)
    report([f"The last nightly run on main is red: {describe(run)}.", *failed_jobs(github, run), "", *commits_since(github, green, run), "",
            "A change does not get into main while the nightly is red. Revert the commit that broke the nightly first. A fix instead of a revert needs a green run "
            "of the workflow Nightly of its own head commit, or of the top of its stack, which is started on the branch with: gh workflow run nightly.yml --ref BRANCH",
            "This job runs again by itself when that run ends, and when a nightly run on main ends green."])
    print(f"::error title=Nightly state::The last nightly run on main is red, run {run['run_number']}: {run['html_url']}. Revert the commit that broke it first. "
          "A fix needs a green run of the workflow Nightly on its own head commit or on the top of its stack.")
    return 1


def targets(github: GitHub, ref: str, sha: str) -> list[dict]:
    """The newest run of the workflow Check, for each way of starting it that holds the job, on each commit that this nightly run decides about."""
    if ref == "main":
        heads = [pull.head for pull in stack_run.open_pulls(github)]
    else:
        heads = [sha, *(pull.head for pull in in_stack(github, sha)[0])]
    runs: dict[int, dict] = {}
    for head in dict.fromkeys(heads):
        for event in ("pull_request", "workflow_dispatch"):
            found = github.items(f"actions/workflows/{CHECK}/runs?head_sha={head}&event={event}&per_page=10", "workflow_runs")
            if found:
                newest = max(found, key=lambda run: run["run_number"])
                runs[newest["id"]] = newest
    return list(runs.values())


def closed(run: dict) -> str | None:
    """Why GitHub starts no job of a run again, or None when it does."""
    age = stack_run.now() - datetime.datetime.fromisoformat(run["created_at"].replace("Z", "+00:00"))
    if age >= datetime.timedelta(days=AGAIN_DAYS):
        return f"was created {age.days} days ago"
    return f"was started again {AGAIN_TIMES} times" if run["run_attempt"] > AGAIN_TIMES else None


def start_again(github: GitHub, run: dict) -> None:
    """Starts the job Nightly state again in a run that has ended."""
    name = f"run {run['run_number']} of {run['head_branch']} ({run['event']}), commit {run['head_sha'][:7]}"
    reason = closed(run)
    if reason:
        print(f"{name} {reason}, and GitHub starts no job of it again. A push to the branch gives a new answer.")
        return
    job = next((job for job in github.jobs(run["id"], fresh=True) if job["name"] == JOB), None)
    if job is None:
        print(f"{name} has no job {JOB}. It ran before the job existed, so there is nothing to start again.")
        return
    github.call(f"actions/jobs/{job['id']}/rerun", "POST")
    print(f"Started the job {JOB} again in {name}: {run['html_url']}")


def refresh(github: GitHub, ref: str, sha: str, wait: float, poll: float) -> int:
    pending = targets(github, ref, sha)
    if not pending:
        print("No run of the workflow Check holds the nightly state of a commit that this run decides about.")
    deadline = time.monotonic() + wait
    failures = 0
    while pending:
        waiting = []
        for run in pending:
            try:
                now = github.call(f"actions/runs/{run['id']}")
                if now["status"] != "completed":
                    waiting.append(now)
                else:
                    start_again(github, now)
            except GitHubError as error:
                print(f"::error::Run {run['run_number']} of the workflow Check: {error}")
                failures += 1
            except (KeyError, TypeError, ValueError) as error:
                print(f"::error::Run {run['run_number']} of the workflow Check: an answer of GitHub has a form that this script does not know ({type(error).__name__}: {error})")
                failures += 1
        pending = waiting
        if pending and time.monotonic() >= deadline:
            for run in pending:
                print(f"::error::Run {run['run_number']} of the workflow Check, {run['html_url']}, did not end within {wait:.0f} seconds, so the job {JOB} was not started again.")
            return 1
        if pending:
            print(f"Waiting for {len(pending)} run(s) of the workflow Check to end before the job {JOB} is started again.")
            time.sleep(poll)
    return 1 if failures else 0


def main(arguments: list[str]) -> int:
    if len(arguments) != 1 or arguments[0] not in ("check", "refresh"):
        print("Usage: scripts/nightly_state.py check | refresh", file=sys.stderr)
        return 2
    command = arguments[0]
    needed = ["GITHUB_REPOSITORY", "HEAD_SHA"] if command == "check" else ["GITHUB_REPOSITORY", "NIGHTLY_BRANCH", "NIGHTLY_COMMIT"]
    missing = [name for name in needed if not os.environ.get(name)]
    if missing:
        print(f"{', '.join(missing)} is not set.", file=sys.stderr)
        return 2
    github = GitHub(os.environ["GITHUB_REPOSITORY"])
    try:
        if command == "check":
            return check(github, os.environ["HEAD_SHA"])
        return refresh(github, os.environ["NIGHTLY_BRANCH"], os.environ["NIGHTLY_COMMIT"], float(os.environ.get("REFRESH_WAIT_SECONDS", "1500")),
                       float(os.environ.get("REFRESH_POLL_SECONDS", "30")))
    except GitHubError as error:
        print(f"::error title=Nightly state::The nightly state could not be read: {error}. The job fails, because a state that is not known is not a green one.")
        return 1
    except (KeyError, TypeError, ValueError, AttributeError) as error:
        print(f"::error title=Nightly state::An answer of GitHub has a form that this script does not know ({type(error).__name__}: {error}). The job fails, because "
              "a state that is not known is not a green one.")
        return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
