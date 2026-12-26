#!/usr/bin/env python3
"""Fails when a job of the checks, of the new tests or of the nightly run takes longer than its time budget in the middle of its last runs.

A single run does not tell how long the work takes. GitHub gives a job a faster or a slower machine, and the same job on nearly the same code took 5.2, 5.8 and
7.4 minutes in three runs that ran side by side. So a single run only shows its times (scripts/check_job_times.py), and this check judges the median of the newest
times of each job against its budget in .github/time-budgets.json: RUNS times for the checks and NIGHTS times for the nightly run, which runs once a day. A slow
machine does not move the median over the budget, and work that got slower does.

A job that was made faster again would stay over its budget until half of these times are new ones. So its newest time has to be over the budget as well: the
median of the newest NEWEST times for the checks, and for the nightly run the time in the run that this check is a part of. A night in which every job was fast
enough is not red for the nights before it. A job with fewer than MINIMUM times is shown and not judged, and a warning names it.

The runs that count, by the first attempt of each:
- For the checks, the finished runs on main and those of pull requests, together and the newest first. A job counts when it ran and passed. A run below the top
  of a stack skips the slow jobs, and a run of main often leaves the device tests out with proof, so neither of them has a time for these jobs. The branch of a
  pull request counts once for each job, with its newest time. Without that a branch that nobody merged could turn the night red with a few pushes, while main
  is fast.
- For the runs of the new tests, those of pull requests, in the same way. The number of parts follows the tests that a pull request changes, so a part has no time
  of its own to compare. The longest part of each run counts.
- For the nightly run, the run that this check is a part of, whose other jobs have ended, and the finished runs on main. A job of the night goes on after a test
  that failed, so there a job that failed counts as well. A job that the nightly run does not have any more is left out.
The time of the whole run, and in the night the time of all jobs together, comes from the runs that had the device tests. A job that is added to the night
changes nothing about that. The time from the start of a run to its end, with every wait for a runner, stands beside it. No budget holds it, because it
depends on the other runs.

The checks and the new tests are two workflows, and .github/time-budgets.json holds the budgets of their jobs together. Each workflow is held to the budgets of
the jobs that its own file has.

On another branch than main the check only shows the times. They are those of main, and a branch that makes a job faster again has to be able to pass.

Usage: scripts/check_middle_times.py
GITHUB_REPOSITORY and GH_TOKEN say where to ask, GITHUB_REF_NAME is the branch of the run, and GITHUB_RUN_ID is the nightly run itself.
"""
import itertools
import json
import os
import pathlib
import statistics
import sys
import time

import check_job_times
import limit_slack

ROOT = pathlib.Path(__file__).resolve().parent.parent
RUNS = 20
NEWEST = 3
# A nightly job that got slower is over its budget in the middle of seven nights on the fourth one. In the middle of twenty that takes eleven nights.
NIGHTS = 7
MINIMUM = 5
# GitHub refuses a question now and then. It is asked again, so that no night is red for that.
TRIES = 3
PAUSE = 5
# The most runs of pull requests that are looked at, and how many of all runs are read at a time. Only the runs of the top of a stack are full ones, and those of one
# branch give one time together. In stacks of ten whose pull requests had six runs each, 300 runs still hold five times. Each run that is read is a request, and
# GitHub answers 1000 of them in an hour. Most nights have their times after one or two batches. Each pull request has a run of the new tests of its own.
PULL_REQUESTS = 300
REPEATED = 100
BATCH = 40
# The device tests of the nightly run. A run by hand of the long download queues alone has none of them, so it says nothing about a whole night.
DEVICES = "Android *, *"
# The workflows whose runs belong to a pull request, by the title of their table. The title is the name under which the budgets hold the time of the whole run.
WORKFLOWS = {"Checks": "check.yml", "New tests": "new-tests.yml"}
ELAPSED = "Start to end, with the waits for runners"
UNJUDGED = ", not judged, too few runs"
WHOLE = {"check_minutes": "Whole run, without the waits for runners", "machine_minutes": "All jobs together"}


def again(question, enough=bool):
    """The answer of GitHub to a question, which is asked again while the answer is not enough."""
    for left in reversed(range(TRIES)):
        answer = question()
        if enough(answer) or not left:
            return answer
        time.sleep(PAUSE)


def ended(jobs: list[dict]) -> bool:
    """Whether GitHub lists every job of this run as ended but the one that asks. It can need a moment for the last one."""
    return bool(jobs) and sum(job["status"] != "completed" for job in jobs) <= 1


def part_of(budgets: dict, title: str) -> dict:
    """The budgets of the jobs that the file of a workflow has, with the budget of its whole run. No run of it has a job of the other workflow."""
    names = [job["name"] for job in check_job_times.jobs_in(ROOT / ".github" / "workflows" / WORKFLOWS[title]).values()]
    own = {key: {pattern: value for pattern, value in (budgets.get(key) or {}).items() if any(check_job_times.fnmatch.fnmatchcase(name, pattern) for name in names)}
           for key in ("job_minutes", "waits_for")}
    return {**budgets, **own, "check_minutes": (budgets.get("workflows") or {}).get(title, budgets)["check_minutes"]}


def complete(jobs: list[dict], budgets: dict) -> bool:
    """Whether a run had the device tests, which make it as long as it is."""
    needed = budgets.get("waits_for") or [DEVICES]
    return all(any(limit_slack.fits(job, pattern) and job["conclusion"] != "skipped" for job in jobs) for pattern in needed)


def elapsed(jobs: list[dict]) -> float:
    """The minutes from the creation of the first job to the end of the last one."""
    ran = [job for job in jobs if job["conclusion"] != "skipped" and job.get("completed_at")]
    return check_job_times.seconds(min(job.get("created_at") or job["started_at"] for job in ran), max(job["completed_at"] for job in ran)) / 60


def branch_of(run: dict) -> tuple[str, str] | None:
    """The branch of the pull request that a run belongs to, with its repository, which GitHub does not name after a fork was deleted. None for a run on main."""
    if run["event"] != "pull_request":
        return None
    return (run["head_repository"] or {}).get("full_name", ""), run["head_branch"]


def read(repository: str, runs: list[dict]):
    """The branch and the jobs of each run. They are read a batch at a time, and only as many batches as the times need."""
    for start in range(0, len(runs), BATCH):
        batch = runs[start:start + BATCH]
        yield from zip(map(branch_of, batch), limit_slack.side_by_side(lambda run: limit_slack.jobs_of(repository, run["id"]), batch))


def history(repository: str, lists, budgets: dict, count: int, by_job: bool = True) -> dict[str, list[float]]:
    """The newest COUNT minutes of each job by its name, and those of the whole runs by the key of their budget, from the branch and the jobs of each run, the
    newest run first. Without by_job the longest job of each budget counts in each run, by the name of the budget."""
    found: dict[str, list[float]] = {}
    counted: set[tuple[tuple[str, str], str]] = set()
    for branch, jobs in lists:
        each, whole = limit_slack.times(repository, jobs, budgets, by_job)
        each = each if by_job else {name: [max(minutes)] for name, minutes in each.items()}
        if whole and complete(jobs, budgets):
            each |= {key: [minutes] for key, minutes in whole.items() if key in budgets}
            if "machine_minutes" not in budgets:
                each[ELAPSED] = [elapsed(jobs)]
        for name, minutes in each.items():
            if branch:
                if (branch, name) in counted:
                    continue
                counted.add((branch, name))
            found.setdefault(name, []).extend(minutes)
        # A whole run has every job that a run can have, so each of them has its times when the whole runs have theirs.
        if len(found.get("check_minutes", [])) >= count:
            break
    return {name: minutes[:count] for name, minutes in found.items()}


def still_there(times: dict[str, list[float]], jobs: list[dict]) -> dict[str, list[float]]:
    """The times without those of a job that the run does not have. The job that lists the times at the end has not begun, so GitHub does not list it yet."""
    names = {check_job_times.own_name(job["name"]) for job in jobs}
    return {name: minutes for name, minutes in times.items() if name in WHOLE or name in names or name.startswith(check_job_times.SELF)}


def judge(title: str, times: dict[str, list[float]], budgets: dict, last: int) -> tuple[list[str], list[str]]:
    """The table of a workflow, with the slowest job of each budget, and the jobs that are over theirs in the middle of all times and of the LAST newest ones."""
    rows: dict[str, tuple[float, str]] = {}
    errors, late = [], f"middle of the newest {last}" if last > 1 else "newest one"
    for name, minutes in times.items():
        limit = budgets.get(name) if name in WHOLE else check_job_times.budget_of(name, budgets)
        shown, whole, newest = WHOLE.get(name, name), statistics.median(minutes), statistics.median(minutes[:last])
        judged = limit is not None and len(minutes) >= MINIMUM
        if judged and min(whole, newest) > limit:
            errors.append(f"{shown} took {whole:.1f} min in the middle of its last {len(minutes)} runs and {newest:.1f} min in the {late}, over its budget of {limit:g} min")
        budget = "none" if limit is None else f"{limit:g} min" if judged else f"{limit:g} min{UNJUDGED}"
        row = f"| {shown} | {len(minutes)} | {whole:.1f} min | {newest:.1f} min | {max(minutes):.1f} min | {budget} |"
        # The parts of the device tests share a budget, and the one with the longest middle stands for them.
        pattern = next((key for key in budgets["job_minutes"] if check_job_times.fnmatch.fnmatchcase(name, key)), name)
        rows[pattern] = max(rows.get(pattern, (-1.0, "")), (whole, row))
    # A budget that no run has a time for holds nothing, and the table shows that.
    for key, limit in ({key: budgets[key] for key in WHOLE if key in budgets} | budgets["job_minutes"]).items():
        rows.setdefault(key, (-1.0, f"| {WHOLE.get(key, key)} | 0 | | | | {limit:g} min{UNJUDGED} |"))
    head = [f"#### {title}", "", f"| Slowest job of each budget | Runs | Middle | {late.capitalize()} | Longest | Budget |", "| --- | ---: | ---: | ---: | ---: | --- |"]
    return [*head, *(row for _, row in sorted(rows.values(), reverse=True)), ""], errors


def main(arguments: list[str]) -> int:
    if arguments:
        print("Usage: scripts/check_middle_times.py", file=sys.stderr)
        return 2
    repository, on_main = os.environ["GITHUB_REPOSITORY"], os.environ.get("GITHUB_REF_NAME") == "main"
    budgets = json.loads((ROOT / ".github" / "time-budgets.json").read_text(encoding="utf-8"))
    finished = lambda workflow, which, count: again(lambda: limit_slack.finished(repository, workflow, which, count))  # noqa: E731
    checks = [*finished("check.yml", "branch=main&event=push", RUNS), *finished("check.yml", "event=pull_request", PULL_REQUESTS),
              # Most weeks have no run by hand, so no answer is an answer here.
              *limit_slack.finished(repository, "check.yml", "branch=main&event=workflow_dispatch", RUNS)]
    checks.sort(key=lambda run: run["created_at"], reverse=True)
    repeated = finished("new-tests.yml", "event=pull_request", REPEATED)
    nights = finished("nightly.yml", "branch=main", RUNS)
    tonight = again(lambda: limit_slack.jobs_of(repository, os.environ["GITHUB_RUN_ID"]), ended) if on_main else []
    lines, errors = [], []
    if on_main and not tonight:
        errors.append("No time of this nightly run could be read from GitHub")
    parts = {**{title: part_of(budgets, title) for title in WORKFLOWS}, "Nightly run": budgets["nightly"]}
    times = {"Checks": history(repository, read(repository, checks), parts["Checks"], RUNS),
             "New tests": history(repository, read(repository, repeated), parts["New tests"], RUNS, by_job=False),
             "Nightly run": history(repository, itertools.chain([(None, tonight)] if tonight else [], read(repository, nights)), budgets["nightly"], NIGHTS)}
    if tonight:
        times["Nightly run"] = still_there(times["Nightly run"], tonight)
    for title, part in parts.items():
        if not times[title]:
            # The budgets would hold nothing without the times, and nobody would see it.
            errors.append(f"No time of {title} could be read from GitHub")
            continue
        table, over = judge(title, times[title], part, 1 if title == "Nightly run" else NEWEST)
        lines += table
        errors += over
        if loose := [row.split(" | ")[0].removeprefix("| ") for row in table if UNJUDGED in row]:
            # The night is green without these budgets, so the page of the run says which ones hold nothing.
            print(f"::warning title=Time budget::{title}: fewer than {MINIMUM} runs have a time for {'; '.join(loose)}")
    text = "\n".join(lines)
    print(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
            summary.write("### Times of the last runs\n\n" + text + "\n" + "".join(f"- {error}\n" for error in errors))
    for error in errors:
        print(f"::{'error' if on_main else 'notice'} title=Time budget::{error}")
    return 1 if errors and on_main else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
