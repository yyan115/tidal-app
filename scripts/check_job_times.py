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

Time that a job loses to something that is no work of the change is not counted either. The summary names each part of it with its seconds:
- A job can take the build of another job without needing it: a device job starts its emulator while the build job builds the app. waits_for in the
  budgets names such jobs, by the pattern of their name, and the job that they take from. The time by which the wait for the build cache delayed the
  tests of such a job is not counted, however late the other job got its runner. The start of the emulator runs at the same time, so the part of
  the wait that delayed nothing stays. A job that stopped waiting and built the app itself keeps the time of its own build.
- A step can be the work of a service and not of the job, such as the restore of a cache or the download of the system image of an emulator. Such a
  step takes about the same time in every run and several times as long on a bad moment of the service. service_steps in the budgets gives
  counted_seconds for each of them, the time within which 95 of 100 such steps ended, and the time above it is not counted. The step has limits
  of its own, so that it cannot get slower unseen: no step may take more than its limit_seconds, and when more than half of the jobs of a run
  need more than counted_seconds, the step is slow by itself and the check fails.

The tests of a device job follow the build job, whoever got its runner first, so the time of the build job stays a part of the whole check. The chain
of a device job is at least the time of the build job and what the device job needed after it, and never more than the time of the device job.

A device job writes the moments that this needs into its log (scripts/apps_handoff.py, scripts/build_in_background.sh and the action
run-on-emulator). A job whose log cannot be read or tells no moments keeps all of its time.

When only the failed jobs of a run are started again, the creation time and the number of a job that ran before are read from the attempt
that ran it, so that its log is found in every attempt.

What a person waits for is the time from the start of a run to its end, with every wait for a runner. No budget holds it, because it depends on what
else the account runs. The summary gives it lines of its own: the time from the first job of this attempt to the job that reads the times, the
longest wait of a job for its runner, and the waits of all jobs together.

A job that was over its budget and is started again can be faster on another runner. The list is about the last attempt, and it names every job that was
over its budget in an earlier attempt of the run, in the summary and in a warning, so that a slow attempt is seen.

Usage: scripts/check_job_times.py [JOBS] [BUDGETS]
JOBS is a file with the jobs of the run, one JSON object a line, as the GitHub API gives them. A job in it can carry the moments of its log as moments,
with the time of each by its name. Without the file the jobs of this attempt of the run are read from GitHub with the gh tool, through
GITHUB_REPOSITORY, GITHUB_RUN_ID and GITHUB_RUN_ATTEMPT, and the moments from the logs of the jobs. The job that runs this script is left out
by its name, Time budgets or the one in TIMES_JOB, because it has not ended.
"""
import concurrent.futures
import datetime
import fnmatch
import functools
import json
import os
import pathlib
import re
import statistics
import subprocess
import sys
import time

import yaml

import ask_again

ROOT = pathlib.Path(__file__).resolve().parent.parent
SELF = "Time budgets"
# A line that a device job writes into its log, such as "Moment of the job: tests_ready 2026-12-22T05:24:35Z". The moments are:
# apps_asked                  the job began to wait for the build cache of the build job
# apps_came or apps_missed   the build cache was there, or the job stopped waiting and built the app itself
# coverage_asked               the job began to wait for the coverage of the other job of the unit tests
# coverage_came                the coverage was there
# build_ended                  the build of the job ended, which takes everything from the build cache when it came
# tests_ready                  the emulator was ready, so that the tests waited for nothing but the build
# emulator_install_began and emulator_installed
MOMENT = re.compile(r"Moment of the job: (\w+) (\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ)\s*$")
WAIT = "Wait for the build"
WAIT_FOR_COVERAGE = "Wait for the coverage of the other job"
# The log of a job can be missing for some seconds after the job ended, and never for ten minutes. A run of the night reads the logs of hundreds of earlier
# jobs, and the pauses for those without a log took minutes of it.
LOG_ARRIVES_SECONDS = 600
# GitHub can need a moment to list a job as ended, also one that this job needs. The jobs are listed again then, so many times and with this pause.
LISTINGS, LISTING_PAUSE = 6, 2 * ask_again.PAUSE
# The jobs in one page of a listing. GitHub takes a third less time with 100, and it refuses that page with a 502, every time, for some large runs whose
# failed parts were started again. Those are listed by 50.
PAGES_OF_JOBS = (100, 50)
# The one step of a service that GitHub does not list, because it is a part of the step that runs the tests.
INSTALL = "Install of the emulator and its system image"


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


def work_time(jobs: list[dict], lost: dict[int, float] | None = None, follows: dict[int, tuple[int, float]] | None = None,
              needed: dict[int, list[dict]] | None = None) -> float:
    """The seconds of the longest chain of jobs without their waits for runners. A job starts in the chain when the last of the jobs that it needs
    ends there. needed holds those jobs for each job, by its id. Without it, a job created after the first ones waited for the jobs that ended
    before its creation. lost holds the seconds of a job that are not counted, by the id of the job. follows holds the job that a job took its
    build from and the seconds that it needed after that build."""
    created = {id(job): moment(job.get("created_at") or job["started_at"]) for job in jobs}
    first = min(created.values())
    follows = {key: (source, after) for key, (source, after) in (follows or {}).items() if source in created}

    def order(job: dict) -> tuple:
        # A job comes after the job that it took its build from, also when GitHub created it first.
        source = follows.get(id(job), (id(job), 0.0))[0]
        return max(created[id(job)], created[source]), id(job) in follows

    ends: dict[int, float] = {}
    for job in sorted(jobs, key=order):
        waited_for = needed[id(job)] if needed is not None else [other for other in jobs if moment(other["completed_at"]) <= created[id(job)]]
        before = [ends[id(other)] for other in waited_for if id(other) in ends]
        start = max(before) if before else (created[id(job)] - first).total_seconds()
        took = seconds(job["started_at"], job["completed_at"])
        ends[id(job)] = start + took - (lost or {}).get(id(job), 0.0)
        if id(job) in follows:
            source, after = follows[id(job)]
            # A chain is never longer than the job was. A job that got its runner after the build had ended did not wait for it.
            ends[id(job)] = min(start + took, max(ends[id(job)], ends[source] + after))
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


def source_of(job: dict, budgets: dict) -> str | None:
    """The name of the job that this one takes its build from without needing it."""
    return next((source for pattern, source in (budgets.get("waits_for") or {}).items() if fnmatch.fnmatchcase(own_name(job["name"]), pattern)), None)


def service_times(job: dict, budgets: dict) -> dict[str, float]:
    """The seconds of each step of the job that is the work of a service."""
    services = budgets.get("service_steps") or {}
    times = {step["name"]: seconds(step.get("started_at"), step.get("completed_at")) for step in job.get("steps") or []
             if step["name"] in services and step.get("conclusion") != "skipped"}
    at = job.get("moments") or {}
    if INSTALL in services:
        times[INSTALL] = seconds(at.get("emulator_install_began"), at.get("emulator_installed"))
    return {name: took for name, took in times.items() if took is not None}


def not_counted(job: dict, budgets: dict) -> dict[str, float]:
    """The seconds of the job that are no work of the change, by what took them."""
    services = budgets.get("service_steps") or {}
    lost = {name: took - services[name]["counted_seconds"] for name, took in service_times(job, budgets).items()}
    at = {name: moment(text).timestamp() for name, text in (job.get("moments") or {}).items()}
    left = at.get("apps_came", at.get("apps_missed"))
    # The job did nothing while it waited, and what the other job took is counted there.
    if source_of(job, budgets) and {"coverage_asked", "coverage_came"} <= at.keys():
        lost[WAIT_FOR_COVERAGE] = at["coverage_came"] - at["coverage_asked"]
    if source_of(job, budgets) and left is not None and {"apps_asked", "build_ended", "tests_ready"} <= at.keys():
        # The tests started when the emulator was ready and the build had ended. Without the wait the build ends earlier, and with an install of the
        # usual length the emulator is ready earlier. What is lost is the time by which the later of the two moves.
        ready, built = at["tests_ready"], at["build_ended"]
        built_at_once = built - (left - at["apps_asked"])
        ready_as_usual = ready - lost.get(INSTALL, 0.0)
        lost[WAIT] = max(ready, built) - max(ready, built_at_once)
        lost[INSTALL] = max(ready, built_at_once) - max(ready_as_usual, built_at_once)
    return {name: value for name, value in lost.items() if value > 0}


def after_the_build(job: dict) -> float | None:
    """The seconds that a job needed after the build of the other job: its own build, which takes everything from the cache, and everything from the start of
    the tests. A job that built the app itself did the work of the other job a second time, so only the time from the start of its tests counts."""
    at = job.get("moments") or {}
    if "coverage_came" in at:
        return seconds(at["coverage_came"], job["completed_at"])
    if not {"build_ended", "tests_ready"} <= at.keys():
        return None
    return seconds(max(at["build_ended"], at["tests_ready"]), job["completed_at"]) + (seconds(at.get("apps_came"), at["build_ended"]) or 0.0)


def follow_ups(jobs: list[dict], budgets: dict) -> dict[int, tuple[int, float]]:
    """For each job that takes the build of another job: the id of that job and the seconds that the job needed after the build."""
    def source(job: dict) -> int | None:
        """The job that this one takes from. A pattern can name several, and then the one that ended last is the one that was waited for."""
        pattern = source_of(job, budgets)
        of = [other for other in jobs if pattern and other is not job and fnmatch.fnmatchcase(own_name(other["name"]), pattern)]
        return id(max(of, key=lambda other: other.get("completed_at") or "")) if of else None

    found = {id(job): (source(job), after_the_build(job)) for job in jobs}
    return {key: (source, after) for key, (source, after) in found.items() if source is not None and after is not None}


def slow_steps(jobs: list[dict], budgets: dict) -> tuple[list[str], list[str]]:
    """The lines of the summary about the steps that are the work of a service, and the steps that are over their limits."""
    lines, errors = [], []
    for name, limits in (budgets.get("service_steps") or {}).items():
        times = [(took, job["name"]) for job in jobs if (took := service_times(job, budgets).get(name)) is not None]
        if not times:
            continue
        counted, limit = limits["counted_seconds"], limits["limit_seconds"]
        middle = statistics.median(took for took, _ in times)
        lines.append(f"| {name} | {len(times)} | {middle:.0f} s | {max(times)[0]:.0f} s | {counted} s | {limit} s |")
        errors += [f"{name} took {took:.0f} s in {job}, over its limit of {limit} s" for took, job in times if took > limit]
        # One slow step, or two, is a bad moment of the service. The middle of three or more says that the step is slow.
        if len(times) >= 3 and middle > counted:
            errors.append(f"{name} took {middle:.0f} s in the median of {len(times)} jobs, over the {counted} s that it may take from a job")
    if lines:
        lines = ["", "| Step of a service | Jobs | Median | Longest | Counted up to | Limit |", "| --- | ---: | ---: | ---: | ---: | ---: |", *lines]
    return lines, errors


def first_runs(jobs: list[dict], earlier: list[dict]) -> None:
    """Puts back the creation time and the number of each job that an earlier attempt ran. GitHub lists such a job with a new creation and a new
    number, and its log stays with the number of the attempt that ran it. earlier holds the jobs of the attempts before, the newest first."""
    for job in jobs:
        if not carried_over(job):
            continue
        for old in earlier:
            if old["name"] == job["name"] and old.get("started_at") == job.get("started_at") and not carried_over(old):
                job.update(created_at=old["created_at"], id=old["id"], earlier_attempt=True)
                break


def moments_in(log: str) -> dict[str, str]:
    """The moments that a job wrote into its log, by their names. The first one of a name counts, because an emulator that did not come up is started
    again, and the second start writes its moments again."""
    found: dict[str, str] = {}
    for line in log.splitlines():
        told = MOMENT.search(line)
        if told:
            found.setdefault(told.group(1), told.group(2))
    return found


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
    for size in PAGES_OF_JOBS:
        address = f"repos/{repository}/actions/runs/{run}/attempts/{attempt}/jobs?per_page={size}"
        # A refusal of the large page is no moment of GitHub, so it is not asked again with that size.
        tries = 1 if size == PAGES_OF_JOBS[0] else ask_again.TRIES
        done = ask_again.ask(["gh", "api", address, "--paginate", "--jq", ".jobs[] | @json"], tries=tries)
        if done.returncode == 0:
            break
    done.check_returncode()
    text = done.stdout
    return [json.loads(line) for line in text.splitlines() if line.strip()]


def just_ended(job: dict) -> bool:
    """Whether GitHub can still be on its way with the log of this job."""
    ended = job.get("completed_at")
    return not ended or time.time() - moment(ended).timestamp() < LOG_ARRIVES_SECONDS


def log_of(repository: str, job: dict) -> str:
    """The log of a job that has ended. A newer gh refuses to print the colours of a log without the option, and an older one does not know the option. The
    log of a job that has just ended can be missing for some seconds, so it is asked again after a pause. The log of a job that ended longer ago does not
    come any more, such as one that GitHub has deleted. A log that cannot be read is empty, so that the job keeps all of its time."""
    address = f"repos/{repository}/actions/jobs/{job['id']}/logs"
    for pause in (0, 2, 5) if just_ended(job) else (0,):
        time.sleep(pause)
        for options in (["--allow-escape-sequences"], []):
            done = subprocess.run(["gh", "api", *options, address], capture_output=True, text=True, errors="replace")
            if done.returncode == 0 and done.stdout:
                return done.stdout
            # The log is not there, with the option or without it.
            if "HTTP 404" in done.stderr:
                break
    print(f"The log of {job['name']} could not be read, so all of its time is counted: {(done.stderr or done.stdout).strip()[:200]}")
    return ""


def read_moments(repository: str, jobs: list[dict], budgets: dict) -> None:
    """Gives each job that takes the build of another job the moments of its log."""
    waiting = [job for job in jobs if source_of(job, budgets) and job.get("status") == "completed" and job.get("conclusion") != "skipped"]
    with concurrent.futures.ThreadPoolExecutor(8) as pool:
        for job, log in zip(waiting, pool.map(lambda job: log_of(repository, job), waiting)):
            job["moments"] = moments_in(log)


def read_jobs(path: str | None, budgets: dict) -> list[dict]:
    if path:
        return [json.loads(line) for line in pathlib.Path(path).read_text().splitlines() if line.strip()]
    repository, run, attempt = os.environ["GITHUB_REPOSITORY"], os.environ["GITHUB_RUN_ID"], int(os.environ["GITHUB_RUN_ATTEMPT"])
    jobs = listed(repository, run, attempt)
    for _ in range(LISTINGS - 1):
        if all(job.get("status") == "completed" or own_name(job["name"]) == own_job() for job in jobs):
            break
        time.sleep(LISTING_PAUSE)
        jobs = listed(repository, run, attempt)
    if any(carried_over(job) for job in jobs):
        first_runs(jobs, [job for number in range(attempt - 1, 0, -1) for job in listed(repository, run, number)])
    read_moments(repository, jobs, budgets)
    return jobs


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
            read_moments(repository, [job], budgets)
            took -= sum(not_counted(job, budgets).values())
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
    parts = {id(job): not_counted(job, budgets) for job in ran}
    lost = {key: sum(part.values()) for key, part in parts.items()}
    for job in sorted(ran, key=lambda job: lost[id(job)] - seconds(job["started_at"], job["completed_at"])):
        took = seconds(job["started_at"], job["completed_at"]) - lost[id(job)]
        limit = budget_of(job["name"], budgets)
        lines.append(f"| **{job['name']}** | {took / 60:.1f} min | {f'{limit:.0f} min' if limit is not None else 'none'} |")
        lines += [f"| &nbsp;&nbsp;Not counted: {name} | {value:.0f} s | |" for name, value in parts[id(job)].items() if value >= 1]
        for step in job.get("steps") or []:
            step_took = seconds(step.get("started_at"), step.get("completed_at"))
            if step_took is not None and step_took >= 1:
                lines.append(f"| &nbsp;&nbsp;{step['name']} | {step_took:.0f} s | |")
        if limit is None:
            errors.append(f"{job['name']} has no time budget in .github/time-budgets.json")
        elif took > limit * 60:
            over.append(f"{job['name']} took {took / 60:.1f} min, over its budget of {limit:.0f} min")
    services, slow = slow_steps(ran, budgets)
    over += slow
    span = seconds(min(job.get("created_at") or job["started_at"] for job in ran), max(job["completed_at"] for job in ran))
    whole = work_time(ran, lost, follow_ups(ran, budgets), needed_jobs(ran))
    partial = any(carried_over(job) or job.get("earlier_attempt") for job in ran)
    if partial:
        print("Only some jobs of this run were started again, so the time of the whole check is not measured.")
    elif whole > check_minutes(budgets) * 60:
        over.append(f"The check took {whole / 60:.1f} min without its waits for runners, over its budget of {check_minutes(budgets):.0f} min")
    together = sum(seconds(job["started_at"], job["completed_at"]) - lost[id(job)] for job in ran)
    if "machine_minutes" in budgets:
        lines.insert(2, f"| **All jobs together** | {together / 60:.0f} min | {budgets['machine_minutes']} min |")
        if together > budgets["machine_minutes"] * 60:
            over.append(f"All jobs together took {together / 60:.0f} min, over their budget of {budgets['machine_minutes']} min")
    report = ("" if partial else f"The check took {whole / 60:.1f} min without its waits for runners, and {span / 60:.1f} min from its start to its end. "
              f"Its budget is {check_minutes(budgets):.0f} min.\n\n") + "\n".join([*lines, *services]) + "\n"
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
