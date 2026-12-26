#!/usr/bin/env python3
"""Lists the time of every job and step of a run, and names each job, and the whole check, that took longer than its time budget.

A time over a budget fails nothing here. A single run does not tell how long the work takes, because GitHub gives a job a faster or a slower machine. The nightly
run judges the middle of the last runs against the same budgets (scripts/check_middle_times.py). A job without a budget fails this check.

The budgets are in .github/time-budgets.json: check_minutes for the whole check and job_minutes for each job, from its start to its end, by its
name. A name may hold * for any text, such as the Android version. The smallest budget counts when more than one name fits a job, so that a name
that is added for another job gives no job more time. Each new job gets a budget, because the check fails without it.

Another workflow can measure its own jobs in the same way. The job that runs the script names itself in TIMES_JOB, and the budgets are in one of two
places:
- The workflow that runs new tests many times runs for a pull request too, so its jobs are in job_minutes with those of the checks. The budget of its
  whole run is the one that the budgets file gives for its workflow, by the name that GITHUB_WORKFLOW has, under "workflows". A workflow without an
  entry there has check_minutes.
- TIMES_SECTION names the part of the budgets file that holds all budgets of a workflow, such as nightly. There, check_minutes is the budget of the
  whole run, and machine_minutes is the budget of all its jobs together. A run with more jobs than the account has runners takes as long as this sum
  divided by the runners, whatever its longest job is, so a job that is added to such a run makes it longer even when the job itself is short.

Time that a job waits for a free runner is not counted, because it depends on the other runs of the account and not on the check. GitHub
creates a job when the jobs that it needs have ended, so the whole check is the longest chain of jobs that need each other, each from its start
to its end. The workflow file of the run, which GITHUB_WORKFLOW_REF names, tells the needs, with the workflows of the repository that its jobs
call. A job is found there by its name, with * for each ${{ }} of the name. When a job of the run is not found exactly once, the needs are not
known. Each job then counts as one that waited for every job that ended before its creation. That is never less than the chain of the needs,
and it is more when a job ended while a job of the chain waited for its runner.

When only the failed jobs of a run are started again, GitHub lists the other jobs with their old times and a new creation. Such a run has no
time of the whole check, so only the budget of each job counts.

A job can take the build of another job without needing it: a device job starts its emulator while the build job builds the app. While the build
job still waits for its runner, the device job waits with it, and that part of its time is a wait for a runner too. waits_for in the budgets
names such jobs, by the pattern of their name, and the job that they take from. Such a job says in a notice how long it waited for the build and
from when (scripts/apps_handoff.py), and the part of that wait in which the other job had no runner is not counted. A job that stopped
waiting and built the app itself keeps that time, and a job without a notice keeps all of its time.

When only the failed jobs of a run are started again, the creation time and the number of a job that ran before are read from the attempt
that ran it, so that its wait is known in every attempt.

What a person waits for is the time from the start of a run to its end, with every wait for a runner. No budget holds it, because it depends on what
else the account runs. The summary gives it lines of its own: the time from the first job of this attempt to the job that reads the times, the
longest wait of a job for its runner, and the waits of all jobs together.

A job that was over its budget and is started again can be faster on another runner. The list is about the last attempt, and it names every job that was
over its budget in an earlier attempt of the run, in the summary and in a warning, so that a slow attempt is seen.

Usage: scripts/check_job_times.py [JOBS] [BUDGETS]
JOBS is a file with the jobs of the run, one JSON object a line, as the GitHub API gives them. A job in it can carry its wait as build_wait, with
the fields from and seconds. Without the file the jobs of this attempt of the run are read from GitHub with the gh tool, through
GITHUB_REPOSITORY, GITHUB_RUN_ID and GITHUB_RUN_ATTEMPT, and the waits from the notices of the jobs. The job that runs this script is left out
by its name, Time budgets or the one in TIMES_JOB, because it has not ended.
"""
import datetime
import fnmatch
import functools
import json
import os
import pathlib
import re
import subprocess
import sys

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
SELF = "Time budgets"
# The notice of scripts/apps_handoff.py.
WAITED = re.compile(r"Waited (\d+) seconds for the build, from (\S+?)\.?$")


def own_job() -> str:
    """The name of the job that runs this script. It has not ended, so it is left out."""
    return os.environ.get("TIMES_JOB") or SELF


def read_budgets(path: pathlib.Path) -> dict:
    """The budgets of the checks, or those of the workflow that TIMES_SECTION names."""
    budgets = json.loads(path.read_text())
    section = os.environ.get("TIMES_SECTION")
    return budgets[section] if section else budgets


def check_minutes(budgets: dict) -> float:
    """The budget of the whole run, which the budgets file gives for the workflow that the script runs in, or else for the checks."""
    named = (budgets.get("workflows") or {}).get(os.environ.get("GITHUB_WORKFLOW", ""), {})
    return float(named.get("check_minutes", budgets["check_minutes"]))


def seconds(start: str | None, end: str | None) -> float | None:
    if not start or not end:
        return None
    parse = lambda text: datetime.datetime.fromisoformat(text.replace("Z", "+00:00"))  # noqa: E731
    return (parse(end) - parse(start)).total_seconds()


def moment(text: str) -> datetime.datetime:
    return datetime.datetime.fromisoformat(text.replace("Z", "+00:00"))


def work_time(jobs: list[dict], waits: dict[int, float] | None = None, needed: dict[int, list[dict]] | None = None) -> float:
    """The seconds of the longest chain of jobs without their waits for runners. A job starts in the chain when the last of the jobs that it needs
    ends there. needed holds those jobs for each job, by its id. Without it, a job created after the first ones waited for the jobs that ended
    before its creation."""
    parse = lambda text: datetime.datetime.fromisoformat(text.replace("Z", "+00:00"))  # noqa: E731
    created = {id(job): parse(job.get("created_at") or job["started_at"]) for job in jobs}
    first = min(created.values())
    ends: dict[int, float] = {}
    for job in sorted(jobs, key=lambda job: created[id(job)]):
        waited_for = needed[id(job)] if needed is not None else [other for other in jobs if parse(other["completed_at"]) <= created[id(job)]]
        before = [ends[id(other)] for other in waited_for if id(other) in ends]
        start = max(before) if before else (created[id(job)] - first).total_seconds()
        ends[id(job)] = start + seconds(job["started_at"], job["completed_at"]) - (waits or {}).get(id(job), 0.0)
    return max(ends.values())


def carried_over(job: dict) -> bool:
    """Whether the job ran in an earlier attempt of the run: GitHub creates it anew for the list of this attempt, after it had started."""
    waited = seconds(job.get("created_at"), job.get("started_at"))
    # The two times can be a second or two apart in the wrong order for a job that got its runner at once.
    return waited is not None and waited < -60


def waiting(jobs: list[dict]) -> list[str]:
    """The lines of the summary about the time that a person waits for this attempt of the run. The job that reads the times has not ended, and its
    start is the end that can be known. A job that an earlier attempt ran took no time in this one."""
    ran = [job for job in jobs if job.get("conclusion") != "skipped" and job.get("started_at") and not carried_over(job) and not job.get("earlier_attempt")]
    if not ran:
        return []
    own = [job["started_at"] for job in ran if own_name(job["name"]) == own_job()]
    span = seconds(min(job.get("created_at") or job["started_at"] for job in ran), own[0] if own else max(job.get("completed_at") or job["started_at"] for job in ran))
    waits = {id(job): max(0.0, seconds(job.get("created_at"), job["started_at"]) or 0.0) for job in ran}
    longest = max(ran, key=lambda job: waits[id(job)])
    return [
        "| Elapsed time | |", "| --- | --- |",
        f"| Start to end | {span / 60:.1f} min |",
        f"| Longest wait for a runner | {waits[id(longest)] / 60:.1f} min, {longest['name']} |",
        f"| Waits for runners, all jobs | {sum(waits.values()) / 60:.1f} min, {len(ran)} jobs |",
    ]


def wait_for_the_runner_of_another_job(job: dict, jobs: list[dict], budgets: dict) -> float:
    """The seconds that the job waited for the build of another job while that job still waited for a runner. The job says how long it waited and
    from when. Nothing is taken off for a job that says nothing, and nothing when the creation of the other job is not known."""
    report = job.get("build_wait")
    if not report:
        return 0.0
    for pattern, source in (budgets.get("waits_for") or {}).items():
        if not fnmatch.fnmatchcase(own_name(job["name"]), pattern):
            continue
        for other in jobs:
            if own_name(other["name"]) != source or carried_over(other):
                continue
            began = moment(report["from"])
            start = max(began, moment(other.get("created_at") or other["started_at"]))
            end = min(began + datetime.timedelta(seconds=float(report["seconds"])), moment(other["started_at"]))
            return max(0.0, (end - start).total_seconds())
    return 0.0


def first_runs(jobs: list[dict], earlier: list[dict]) -> None:
    """Puts back the creation time and the number of each job that an earlier attempt ran. GitHub lists such a job with a new creation and a new
    number, and its notices stay with the number of the attempt that ran it. earlier holds the jobs of the attempts before, the newest first."""
    for job in jobs:
        if not carried_over(job):
            continue
        for old in earlier:
            if old["name"] == job["name"] and old.get("started_at") == job.get("started_at") and not carried_over(old):
                job.update(created_at=old["created_at"], id=old["id"], earlier_attempt=True)
                break


def wait_in(notices: list[dict]) -> dict | None:
    """The wait for the build that the notices of a job tell, as its start and its seconds."""
    for notice in notices:
        found = WAITED.search(str(notice.get("message") or "").strip())
        if found:
            return {"from": found.group(2), "seconds": float(found.group(1))}
    return None


def own_name(name: str) -> str:
    """The name of a job without the name of the workflow that called the checks, which GitHub puts in front with a slash."""
    return name.rsplit(" / ", 1)[-1]


def budget_of(name: str, budgets: dict) -> float | None:
    """The smallest budget whose name fits the job."""
    return min((float(minutes) for pattern, minutes in budgets["job_minutes"].items() if fnmatch.fnmatchcase(own_name(name), pattern)), default=None)


@functools.lru_cache(maxsize=None)
def jobs_in(workflow: pathlib.Path) -> dict[str, dict]:
    """The jobs of a workflow file by their key. Each has its name with * for each ${{ }}, the keys of the jobs that it needs, and the workflow
    file of the repository that it calls."""
    read = {}
    for key, job in ((yaml.safe_load(workflow.read_text(encoding="utf-8")) or {}).get("jobs") or {}).items():
        needs, uses = job.get("needs") or [], str(job.get("uses") or "")
        read[key] = {"name": re.sub(r"\$\{\{.*?\}\}", "*", str(job.get("name") or key)), "needs": [needs] if isinstance(needs, str) else list(needs),
                     "calls": ROOT / uses[2:] if uses.startswith("./") else None}
    return read


def place_of(name: str, workflow: pathlib.Path) -> list[tuple[pathlib.Path, str]] | None:
    """Where a job of a run stands: its workflow file and its key there, after the same for each job that called a workflow on the way to it.
    GitHub puts the names of those jobs in front of the name of the job, each with a slash. None when a name does not fit one job."""
    place, parts = [], name.split(" / ")
    for index, part in enumerate(parts):
        calls = index < len(parts) - 1
        fits = [key for key, job in jobs_in(workflow).items() if (job["calls"] is not None) == calls and fnmatch.fnmatchcase(part, job["name"])]
        if len(fits) != 1:
            return None
        place.append((workflow, fits[0]))
        if calls:
            workflow = jobs_in(workflow)[fits[0]]["calls"]
    return place


def needed_jobs(jobs: list[dict]) -> dict[int, list[dict]] | None:
    """The jobs that each job of the run needs, by its id. A job of a called workflow that needs no job there needs what the job that called the
    workflow needs. None when the workflow file of the run is not known, or when a job of the run is not found in it exactly once."""
    named = re.search(r"/(\.github/workflows/[^@/]+)@", os.environ.get("GITHUB_WORKFLOW_REF", ""))
    if not named:
        return None
    try:
        places = {id(job): place_of(job["name"], ROOT / named.group(1)) for job in jobs}
    except (OSError, yaml.YAMLError, AttributeError, TypeError) as error:
        print(f"The workflow file of the run could not be read: {error}")
        places = {0: None}
    if any(place is None for place in places.values()):
        print("The workflow file does not tell the needs of every job of this run, so each job counts as one that waited for every job that ended "
              "before its creation.")
        return None
    names = {id(job): job["name"].split(" / ") for job in jobs}

    def needed(place: list[tuple[pathlib.Path, str]], callers: list[str]) -> list[dict]:
        depth, (workflow, key) = len(place) - 1, place[-1]
        needs = jobs_in(workflow)[key]["needs"]
        if not needs:
            return needed(place[:-1], callers) if depth else []
        # A job that calls a workflow stands in the place of every job of that workflow, so a job that needs it needs all of them.
        return [other for other in jobs if names[id(other)][:depth] == callers[:depth] and len(places[id(other)]) > depth
                and places[id(other)][depth][0] == workflow and places[id(other)][depth][1] in needs]

    return {id(job): needed(places[id(job)], names[id(job)]) for job in jobs}


def listed(repository: str, run: str, attempt: int) -> list[dict]:
    """The jobs of one attempt of a run, as GitHub lists them."""
    address = f"repos/{repository}/actions/runs/{run}/attempts/{attempt}/jobs?per_page=100"
    text = subprocess.run(["gh", "api", address, "--paginate", "--jq", ".jobs[] | @json"], check=True, capture_output=True, text=True).stdout
    return [json.loads(line) for line in text.splitlines() if line.strip()]


def notices(repository: str, job: dict) -> list[dict]:
    """The notices of a job. A list that cannot be read is an empty one, so that the job keeps all of its time."""
    done = subprocess.run(["gh", "api", f"repos/{repository}/check-runs/{job['id']}/annotations?per_page=100"], capture_output=True, text=True)
    try:
        if done.returncode != 0:
            raise ValueError((done.stderr or done.stdout).strip())
        return list(json.loads(done.stdout))
    except ValueError as error:
        print(f"The notices of {job['name']} could not be read, so its wait for the build is counted: {error}")
        return []


def read_jobs(path: str | None, budgets: dict) -> list[dict]:
    if path:
        return [json.loads(line) for line in pathlib.Path(path).read_text().splitlines() if line.strip()]
    repository, run, attempt = os.environ["GITHUB_REPOSITORY"], os.environ["GITHUB_RUN_ID"], int(os.environ["GITHUB_RUN_ATTEMPT"])
    jobs = listed(repository, run, attempt)
    if any(carried_over(job) for job in jobs):
        first_runs(jobs, [job for number in range(attempt - 1, 0, -1) for job in listed(repository, run, number)])
    for job in jobs:
        read_wait(repository, job, budgets)
    return jobs


def read_wait(repository: str, job: dict, budgets: dict) -> None:
    """Gives a job that takes the build of another job the wait that its notice tells."""
    if any(fnmatch.fnmatchcase(own_name(job["name"]), pattern) for pattern in budgets.get("waits_for") or {}):
        report = wait_in(notices(repository, job))
        if report:
            job["build_wait"] = report


def earlier_overruns(budgets: dict) -> list[str]:
    """The jobs that were over their budget in the earlier attempts of this run, each with its attempt, its time and its budget."""
    repository, run, attempt = os.environ["GITHUB_REPOSITORY"], os.environ["GITHUB_RUN_ID"], int(os.environ["GITHUB_RUN_ATTEMPT"])
    found = []
    for number in range(1, attempt):
        jobs = [job for job in listed(repository, run, number) if own_name(job["name"]) != own_job() and job.get("conclusion") != "skipped"]
        for job in jobs:
            limit, took = budget_of(job["name"], budgets), seconds(job.get("started_at"), job.get("completed_at"))
            # A job that an even earlier attempt ran is named with that attempt.
            if limit is None or took is None or took <= limit * 60 or carried_over(job):
                continue
            read_wait(repository, job, budgets)
            took -= wait_for_the_runner_of_another_job(job, jobs, budgets)
            if took > limit * 60:
                found.append(f"{job['name']} took {took / 60:.1f} min in attempt {number}, over its budget of {limit:.0f} min")
    return found


def main(arguments: list[str]) -> int:
    if len(arguments) > 2:
        print("Usage: scripts/check_job_times.py [JOBS] [BUDGETS]", file=sys.stderr)
        return 2
    budgets = read_budgets(pathlib.Path(arguments[1] if len(arguments) == 2 else ROOT / ".github" / "time-budgets.json"))
    try:
        listed_jobs = read_jobs(arguments[0] if arguments else None, budgets)
        before = [] if arguments else earlier_overruns(budgets)
    except subprocess.CalledProcessError as error:
        # The times are only shown, and a refusal of GitHub, such as too many requests in an hour, says nothing about the change.
        print(f"::warning title=Job times::GitHub did not give the jobs of this run, so their times are not shown: {(error.stderr or '').strip()[:300]}")
        return 0
    jobs = [job for job in listed_jobs if own_name(job["name"]) != own_job()]
    # A skipped job did not run. A job that has not ended is reported and left out of the sums.
    ran = [job for job in jobs if job.get("conclusion") != "skipped" and job.get("status") == "completed" and seconds(job.get("started_at"), job.get("completed_at")) is not None]
    errors, over = [f"{job['name']} has not ended" for job in jobs if job.get("status") != "completed"], []
    if not ran:
        print("No job of this run has ended, so the times cannot be checked.", file=sys.stderr)
        return 1
    lines = ["| Job or step | Time | Budget |", "| --- | ---: | ---: |"]
    waits = {id(job): wait_for_the_runner_of_another_job(job, ran, budgets) for job in ran}
    for job in sorted(ran, key=lambda job: waits[id(job)] - seconds(job["started_at"], job["completed_at"])):
        took = seconds(job["started_at"], job["completed_at"]) - waits[id(job)]
        limit = budget_of(job["name"], budgets)
        lines.append(f"| **{job['name']}** | {took / 60:.1f} min | {f'{limit:.0f} min' if limit is not None else 'none'} |")
        if waits[id(job)] >= 1:
            lines.append(f"| &nbsp;&nbsp;Wait for the build while the job that builds had no runner, not counted | {waits[id(job)]:.0f} s | |")
        for step in job.get("steps") or []:
            step_took = seconds(step.get("started_at"), step.get("completed_at"))
            if step_took is not None and step_took >= 1:
                lines.append(f"| &nbsp;&nbsp;{step['name']} | {step_took:.0f} s | |")
        if limit is None:
            errors.append(f"{job['name']} has no time budget in .github/time-budgets.json")
        elif took > limit * 60:
            over.append(f"{job['name']} took {took / 60:.1f} min, over its budget of {limit:.0f} min")
    span = seconds(min(job.get("created_at") or job["started_at"] for job in ran), max(job["completed_at"] for job in ran))
    whole = work_time(ran, waits, needed_jobs(ran))
    partial = any(carried_over(job) or job.get("earlier_attempt") for job in ran)
    if partial:
        print("Only some jobs of this run were started again, so the time of the whole check is not measured.")
    elif whole > check_minutes(budgets) * 60:
        over.append(f"The check took {whole / 60:.1f} min without its waits for runners, over its budget of {check_minutes(budgets):.0f} min")
    together = sum(seconds(job["started_at"], job["completed_at"]) - waits[id(job)] for job in ran)
    if "machine_minutes" in budgets:
        lines.insert(2, f"| **All jobs together** | {together / 60:.0f} min | {budgets['machine_minutes']} min |")
        if together > budgets["machine_minutes"] * 60:
            over.append(f"All jobs together took {together / 60:.0f} min, over their budget of {budgets['machine_minutes']} min")
    report = ("" if partial else f"The check took {whole / 60:.1f} min without its waits for runners, and {span / 60:.1f} min from its start to its end. "
              f"Its budget is {check_minutes(budgets):.0f} min.\n\n") + "\n".join(lines) + "\n"
    report = "\n".join(waiting(listed_jobs)) + "\n\n" + report
    if over:
        report += "\nOver the budget in this run. The middle of the last runs is judged in the nightly run:\n\n" + "".join(f"- {text}\n" for text in over)
    if before:
        report += "\nOver the budget in an earlier attempt of this run:\n\n" + "".join(f"- {text}\n" for text in before)
    print(report)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
            summary.write("### Job times\n\n" + report + "\n")
    for text in before:
        print(f"::warning title=Over the budget before::{text}")
    for text in over:
        print(f"::notice title=Over the budget in this run::{text}")
    for error in errors:
        print(f"::error::{error}")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
