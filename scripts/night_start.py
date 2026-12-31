#!/usr/bin/env python3
"""Decides when the workflow Nightly starts whether the night runs, and how many of its device jobs run at a time.

A run by hand runs as it was asked for. The night of the schedule
- is left out when a whole night has already run on the same commit on the same day (UTC). A whole night is a run in which every device job of the matrix ran to
  its end, green or red. A cancelled run, a run of only one part of the night and a run whose build failed are none.
- takes all the runners of the account for its device jobs while no checks of a pull request run or wait for a runner, and half of them when some do. GitHub
  takes the number when the device jobs start, and it holds for the whole night.
When GitHub cannot be asked, the night runs, with half of the runners.

Usage: scripts/night_start.py
GITHUB_EVENT_NAME, GITHUB_REPOSITORY, GITHUB_RUN_ID, GITHUB_SHA and GH_TOKEN are those of the run. PARALLEL is the number that a run by hand asks for.
It writes run (true or false) and parallel to GITHUB_OUTPUT and the reason to GITHUB_STEP_SUMMARY.
"""
import datetime
import os
import pathlib
import sys

import nightly_state
from nightly_halves import WORKFLOW, expected_jobs

ROOT = pathlib.Path(__file__).resolve().parent.parent
# The jobs that GitHub runs for the account at a time, and the half of them that leaves as many to the checks of pull requests.
EVERY_RUNNER = 40
HALF = 20
# How a run or a job ended when its tests ran. A job that was skipped or cancelled ran none.
RAN = ("success", "failure", "timed_out")
# The states of a run that has a job to do.
UNDER_WAY = ("requested", "waiting", "pending", "queued", "in_progress")


def today() -> str:
    return datetime.datetime.now(datetime.timezone.utc).date().isoformat()


def whole_night(jobs: list[dict], expected: list[str]) -> bool:
    ran = {str(job["name"]) for job in jobs if job.get("conclusion") in RAN}
    return all(name in ran for name in expected)


def earlier_night(github: nightly_state.GitHub, commit: str, current: int, day: str, expected: list[str]) -> dict | None:
    """A whole night on the commit that was started on the day and has ended, or None."""
    runs = github.items(f"actions/workflows/{nightly_state.NIGHTLY}/runs?head_sha={commit}&status=completed&per_page=100", "workflow_runs")
    return next((run for run in runs if run["id"] != current and run["created_at"].startswith(day) and run.get("conclusion") in RAN
                 and whole_night(github.jobs(run["id"]), expected)), None)


def checks_under_way(github: nightly_state.GitHub) -> int:
    """The runs of pull requests that run or wait."""
    total = 0
    for status in UNDER_WAY:
        answer = github.call(f"actions/runs?event=pull_request&status={status}&per_page=1")
        if not isinstance(answer, dict) or not isinstance(answer.get("total_count"), int):
            raise nightly_state.GitHubError(f"The answer for the runs that are {status} has no total_count.")
        total += answer["total_count"]
    return total


def decide(github: nightly_state.GitHub, commit: str, current: int, day: str, expected: list[str]) -> tuple[bool, int, str]:
    """Whether the night of the schedule runs, its device jobs at a time and the reason."""
    earlier = earlier_night(github, commit, current, day, expected)
    if earlier:
        return False, HALF, f"A whole night has already run on {commit[:7]} on {day}: {nightly_state.describe(earlier)}. This one is left out."
    checks = checks_under_way(github)
    if checks:
        return True, HALF, f"{checks} runs of pull requests are under way, so {HALF} device jobs of the night run at a time."
    return True, EVERY_RUNNER, f"No run of a pull request is under way, so {EVERY_RUNNER} device jobs of the night run at a time."


def answer(environment: dict[str, str]) -> tuple[bool, str, str]:
    """Whether the night runs, the number of device jobs at a time as the workflow reads it, and the reason."""
    if environment.get("GITHUB_EVENT_NAME") != "schedule":
        asked = environment.get("PARALLEL") or str(HALF)
        return True, asked, f"A run by hand runs as it was asked for, with {asked} device jobs at a time."
    try:
        github = nightly_state.GitHub(environment["GITHUB_REPOSITORY"])
        expected = expected_jobs((ROOT / WORKFLOW).read_text(encoding="utf-8"))
        runs, parallel, reason = decide(github, environment["GITHUB_SHA"], int(environment["GITHUB_RUN_ID"]), today(), expected)
    except (nightly_state.GitHubError, KeyError, TypeError, ValueError, AttributeError) as error:
        print(f"::warning title=Start of the night::GitHub could not be asked ({type(error).__name__}: {error}).")
        runs, parallel, reason = True, HALF, f"GitHub could not be asked, so the night runs with {HALF} device jobs at a time."
    return runs, str(parallel), reason


def main(arguments: list[str]) -> int:
    if arguments:
        print("Usage: scripts/night_start.py", file=sys.stderr)
        return 2
    runs, parallel, reason = answer(dict(os.environ))
    print(reason)
    for variable, text in (("GITHUB_OUTPUT", f"run={str(runs).lower()}\nparallel={parallel}\n"), ("GITHUB_STEP_SUMMARY", f"### Start of the night\n\n{reason}\n\n")):
        if os.environ.get(variable):
            with open(os.environ[variable], "a", encoding="utf-8") as output:
                output.write(text)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
