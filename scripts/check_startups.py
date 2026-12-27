#!/usr/bin/env python3
"""Fails when a workflow of main did not start since the last night.

A run that GitHub cannot start has no job, so no check of it fails and no pull request waits for it. Such a run ends with startup_failure, for example for an event
that GitHub blocks on a public repository. A file that GitHub cannot read gives a run that failed and has the path of the file for its name.

Only a run that took the workflow file of main fails the check: a run of an event for which GitHub takes that file, and a run of a push or by hand on main. A pull
request and a branch that somebody works on take files of their own. Their runs are only named, so that a workflow which starts for pull requests alone, as the one
that marks a changed base does, does not fail unnoticed.

The runs are those since the newest earlier run of the workflow Nightly that the schedule started on main and that ended with success or failure, so that none falls
between two nights. Without such a run they are those of the last DAYS days.

The check also names each run of Stack results that was to hold a changed base and failed. It does not fail for one, because no file is at fault.

On another branch than main the check only shows what it found, so that the branch of a fix can get its green run.

Usage: scripts/check_startups.py
GITHUB_REPOSITORY and GH_TOKEN say where to ask, GITHUB_REF_NAME is the branch of the run and GITHUB_RUN_ID the nightly run itself.
"""
import datetime
import os
import pathlib
import sys

from device_tests_of_main import MAIN, GitHub, NotProved

ROOT = pathlib.Path(__file__).resolve().parent.parent
TITLE = "Workflow did not start"
# The name of a run of stack-results.yml that holds a changed base.
HOLD = "Hold after a change of a base"
DAYS = 7
# The most pages of 100 runs that are read. A busy day of the stacks has about 1,500 runs.
PAGES = 100
# The events for which GitHub takes the workflow file of the default branch, from
# https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows.
FROM_MAIN = ("schedule", "workflow_run", "pull_request_target", "repository_dispatch", "branch_protection_rule", "check_run", "check_suite", "delete", "discussion",
             "discussion_comment", "fork", "gollum", "issue_comment", "issues", "label", "milestone", "page_build", "public", "status", "watch")


def since(github, current: int, now: datetime.datetime) -> str:
    """The time from which the runs are looked at, as GitHub writes a time."""
    nights = github.get("actions/workflows/nightly.yml/runs?branch=main&event=schedule&status=completed&per_page=20")["workflow_runs"]
    earlier = [night["created_at"] for night in nights if night["id"] != current and night["conclusion"] in ("success", "failure")]
    return max(earlier, default=(now - datetime.timedelta(days=DAYS)).strftime("%Y-%m-%dT%H:%M:%SZ"))


def runs_since(github, start: str) -> list[dict]:
    """Every run of the repository that was made at the time or after it. GitHub lists the newest ones first. The list is asked without a filter, because GitHub
    gives at most 1,000 runs for one with a filter."""
    found: dict[int, dict] = {}
    for page in range(1, PAGES + 1):
        runs = github.get(f"actions/runs?per_page=100&page={page}")["workflow_runs"]
        found |= {run["id"]: run for run in runs if run["created_at"] >= start}
        if len(runs) < 100 or all(run["created_at"] < start for run in runs):
            return list(found.values())
    raise NotProved(f"There are more than {PAGES * 100} runs since {start}, so not all of them were looked at.")


def did_not_start(run: dict, root: pathlib.Path) -> bool:
    """Whether a run of a workflow of the project ended without a job that GitHub could start."""
    unreadable = run["conclusion"] == "failure" and run["name"] == run["path"]
    return (unreadable or run["conclusion"] == "startup_failure") and (root / run["path"].split("@")[0]).is_file()


def of_main(run: dict) -> bool:
    """Whether the run took the workflow file of main."""
    return run["event"] in FROM_MAIN or run["event"] in ("push", "workflow_dispatch") and run["head_branch"] == MAIN


def lines_of(runs: list[dict], start: str) -> list[str]:
    """One line for each workflow with its name and the link to its newest run."""
    by_file: dict[str, list[dict]] = {}
    for run in sorted(runs, key=lambda run: run["created_at"], reverse=True):
        by_file.setdefault(run["path"].split("@")[0], []).append(run)
    return [f"{' '.join(found[0]['name'].split())} ({file}) did not start in {len(found)} run{'s' if len(found) > 1 else ''} since {start}. Newest: {found[0]['html_url']}"
            for file, found in sorted(by_file.items())]


def check(github, current: int, now: datetime.datetime, root: pathlib.Path = ROOT) -> tuple[str, list[str], list[str]]:
    """The time from which the runs were looked at, a line for each workflow of main that did not start, which fails the check, and a line for each other run that
    is only named."""
    start = since(github, current, now)
    runs = runs_since(github, start)
    broken = [run for run in runs if did_not_start(run, root)]
    named = [f"Not the file of main: {line}" for line in lines_of([run for run in broken if not of_main(run)], start)]
    named += [f"A changed base was not held, because this run of Stack results failed: {run['html_url']}" for run in runs
              if run["path"].endswith("/stack-results.yml") and run["display_title"] == HOLD and run["conclusion"] == "failure"]
    return start, lines_of([run for run in broken if of_main(run)], start), named


def main(arguments: list[str]) -> int:
    if arguments:
        print("Usage: scripts/check_startups.py", file=sys.stderr)
        return 2
    on_main = os.environ.get("GITHUB_REF_NAME") == MAIN
    github = GitHub(os.environ["GITHUB_REPOSITORY"], float(os.environ.get("DECISION_WAIT_SECONDS", "5")))
    try:
        start, lines, named = check(github, int(os.environ.get("GITHUB_RUN_ID", "0")), datetime.datetime.now(datetime.timezone.utc))
    except Exception as error:  # Runs that cannot be read are no proof that every workflow started.
        print(f"::error title={TITLE}::The runs could not be read: {type(error).__name__}: {error}")
        return 1
    text = "\n".join(f"- {line}" for line in lines + named) or f"Every workflow started since {start}."
    print(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
            summary.write(f"### Workflows that did not start\n\n{text}\n")
    for line in lines:
        print(f"::{'error' if on_main else 'notice'} title={TITLE}::{line}")
    for line in named:
        print(f"::warning title=Run to look at::{line}")
    return 1 if lines and on_main else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
