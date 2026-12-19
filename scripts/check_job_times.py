#!/usr/bin/env python3
"""Fails when a job of the checks, or the whole check, took longer than its time budget, and lists the time of every job and step.

The budgets are in .github/time-budgets.json: check_minutes for the whole check and job_minutes for each job, from its start to its end, by its
name. A name may hold * for any text, such as the Android version. A job without a budget fails the check, so that each new job gets one.

Time that a job waits for a free runner is not counted, because it depends on the other runs of the account and not on the check. GitHub
creates a job when the jobs that it needs have ended, so the whole check is the longest chain of jobs, each from its creation to its end
without its wait for a runner. When only the failed jobs of a run are started again, GitHub lists the other jobs with their old times and a new
creation. Such a run has no time of the whole check, so only the budget of each job counts.

Usage: scripts/check_job_times.py [JOBS] [BUDGETS]
JOBS is a file with the jobs of the run, one JSON object a line, as the GitHub API gives them. Without it the jobs of this attempt of the run are
read from GitHub with the gh tool, through GITHUB_REPOSITORY, GITHUB_RUN_ID and GITHUB_RUN_ATTEMPT. The job that runs this script is left out by
its name, Time budgets, because it has not ended.
"""
import datetime
import fnmatch
import json
import os
import pathlib
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
SELF = "Time budgets"


def seconds(start: str | None, end: str | None) -> float | None:
    if not start or not end:
        return None
    parse = lambda text: datetime.datetime.fromisoformat(text.replace("Z", "+00:00"))  # noqa: E731
    return (parse(end) - parse(start)).total_seconds()


def work_time(jobs: list[dict]) -> float:
    """The seconds of the longest chain of jobs without their waits for runners. A job created after the first ones waited for the jobs that
    ended before its creation, so it starts in the chain when the last of them ends there."""
    parse = lambda text: datetime.datetime.fromisoformat(text.replace("Z", "+00:00"))  # noqa: E731
    created = {id(job): parse(job.get("created_at") or job["started_at"]) for job in jobs}
    first = min(created.values())
    ends: dict[int, float] = {}
    for job in sorted(jobs, key=lambda job: created[id(job)]):
        before = [ends[id(other)] for other in jobs if id(other) in ends and parse(other["completed_at"]) <= created[id(job)]]
        start = max(before) if before else (created[id(job)] - first).total_seconds()
        ends[id(job)] = start + seconds(job["started_at"], job["completed_at"])
    return max(ends.values())


def carried_over(job: dict) -> bool:
    """Whether the job ran in an earlier attempt of the run: GitHub creates it anew for the list of this attempt, after it had started."""
    waited = seconds(job.get("created_at"), job.get("started_at"))
    # The two times can be a second or two apart in the wrong order for a job that got its runner at once.
    return waited is not None and waited < -60


def own_name(name: str) -> str:
    """The name of a job without the name of the workflow that called the checks, which GitHub puts in front with a slash."""
    return name.rsplit(" / ", 1)[-1]


def budget_of(name: str, budgets: dict) -> float | None:
    for pattern, minutes in budgets["job_minutes"].items():
        if fnmatch.fnmatchcase(own_name(name), pattern):
            return float(minutes)
    return None


def read_jobs(path: str | None) -> list[dict]:
    if path:
        text = pathlib.Path(path).read_text()
    else:
        address = f"repos/{os.environ['GITHUB_REPOSITORY']}/actions/runs/{os.environ['GITHUB_RUN_ID']}/attempts/{os.environ['GITHUB_RUN_ATTEMPT']}/jobs?per_page=100"
        text = subprocess.run(["gh", "api", address, "--paginate", "--jq", ".jobs[] | @json"], check=True, capture_output=True, text=True).stdout
    return [json.loads(line) for line in text.splitlines() if line.strip()]


def main(arguments: list[str]) -> int:
    if len(arguments) > 2:
        print("Usage: scripts/check_job_times.py [JOBS] [BUDGETS]", file=sys.stderr)
        return 2
    budgets = json.loads(pathlib.Path(arguments[1] if len(arguments) == 2 else ROOT / ".github" / "time-budgets.json").read_text())
    jobs = [job for job in read_jobs(arguments[0] if arguments else None) if own_name(job["name"]) != SELF]
    # A skipped job did not run. A job that has not ended is reported and left out of the sums.
    ran = [job for job in jobs if job.get("conclusion") != "skipped" and job.get("status") == "completed" and seconds(job.get("started_at"), job.get("completed_at")) is not None]
    errors = [f"{job['name']} has not ended" for job in jobs if job.get("status") != "completed"]
    if not ran:
        print("No job of this run has ended, so the times cannot be checked.", file=sys.stderr)
        return 1
    lines = ["| Job or step | Time | Budget |", "| --- | ---: | ---: |"]
    for job in sorted(ran, key=lambda job: -seconds(job["started_at"], job["completed_at"])):
        took = seconds(job["started_at"], job["completed_at"])
        limit = budget_of(job["name"], budgets)
        lines.append(f"| **{job['name']}** | {took / 60:.1f} min | {f'{limit:.0f} min' if limit is not None else 'none'} |")
        for step in job.get("steps") or []:
            step_took = seconds(step.get("started_at"), step.get("completed_at"))
            if step_took is not None and step_took >= 1:
                lines.append(f"| &nbsp;&nbsp;{step['name']} | {step_took:.0f} s | |")
        if limit is None:
            errors.append(f"{job['name']} has no time budget in .github/time-budgets.json")
        elif took > limit * 60:
            errors.append(f"{job['name']} took {took / 60:.1f} min, over its budget of {limit:.0f} min")
    span = seconds(min(job.get("created_at") or job["started_at"] for job in ran), max(job["completed_at"] for job in ran))
    whole = work_time(ran)
    partial = any(carried_over(job) for job in ran)
    if partial:
        print("Only some jobs of this run were started again, so the time of the whole check is not measured.")
    elif whole > budgets["check_minutes"] * 60:
        errors.append(f"The check took {whole / 60:.1f} min without its waits for runners, over its budget of {budgets['check_minutes']} min")
    report = ("" if partial else f"The check took {whole / 60:.1f} min without its waits for runners, and {span / 60:.1f} min from its start to its end. "
              f"Its budget is {budgets['check_minutes']} min.\n\n") + "\n".join(lines) + "\n"
    print(report)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
            summary.write("### Job times\n\n" + report + "\n")
    for error in errors:
        print(f"::error::{error}")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
