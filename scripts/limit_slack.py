#!/usr/bin/env python3
"""Says how far each limit of the project is from what the code and the checks reach, and which tighter value holds.

A limit only gets tighter, but nothing tightens it when the work gets better, and the room between the limit and the work is room to get worse. This
script reads the limits from .github/limits.json and gives the measured value next to each.

Usage:
  scripts/limit_slack.py measure mutation FILE           the score from the mutations.xml of PIT
  scripts/limit_slack.py measure coverage FILE FILE      the line coverage from the reports of Kover, the core module first and the app second
  scripts/limit_slack.py measure detekt FOLDER           the largest values from the reports of the task detektMeasure
A job of the checks runs one of these after its own work. Each value is a line of the log, which the two calls below read.
  scripts/limit_slack.py report                          in the job Time budgets: the slack of every limit in this run, in the summary of the job
  scripts/limit_slack.py propose [RUNS] [--write]        the same from the newest finished runs on GitHub, and --write puts the tighter values in
RUNS is the number of runs on main whose job times are read, 50 when it is not given. As many runs of pull requests are read, because a pull request
also draws the pictures of its base and runs the fix tests. The requests of a job on GitHub are limited to 1000 an hour for the whole repository, so
report reads its own run only and gives no value for a time.

The value that is proposed:
- A threshold of detekt is the first value that fails, so it is one above the largest value of the code. The most return or throw statements of a
  function are the largest value itself. For these two detekt does not tell the value, so they go down one step at a time.
- A floor is the lowest measured share of the newest MINIMUM_RUNS runs on main, rounded down to a whole percent. PIT rounds its score to a whole percent before
  it compares, and the score of the same code moves between runs, because a change that makes the tests run into their time limit counts as noticed. A
  single run, and fewer runs, give no proposal.
- A time budget is the longest time of a job, or of a test, that passed in the runs, with a fifth on top and rounded up. The same work takes a
  fifth to a third longer on a slow runner than in the median, and without a margin one run in a hundred is over the longest time of the hundred
  runs before it. Fewer than MINIMUM_RUNS runs give no proposal, and for the nightly run fewer than MINIMUM_NIGHTS of the newest ten nights. The
  slowest device tests are read from the newest DEVICE_RUNS runs on main.
- A number of rows or of gaps that a table counts is its own measure and has no slack.
A value that would loosen the limit is never proposed. The report only tells and fails nothing.
"""
import concurrent.futures
import itertools
import json
import math
import os
import pathlib
import re
import statistics
import subprocess
import sys
import xml.etree.ElementTree as ET

import check_job_times
import check_limits

ROOT = pathlib.Path(__file__).resolve().parent.parent
MARGIN = 1.2
MINIMUM_RUNS = 20
MINIMUM_NIGHTS = 7
DEVICE_RUNS = 3
MARK = "Measured limit: "
MUTATION, UNIT, BUILD = "Mutation tests", "Unit tests, part 4 of 4", "Build and lint"
# The rule and the setting that a pattern of the registry looks for in a configuration of detekt.
SETTING = re.compile(r"\\n  (\w+):.*?    (\w+): \(")
RUNS_OF_DETEKT = {"main.yml": "Main", "composables.yml": "Composables", "tests.yml": "Tests"}
KINDS = {"files": "thresholdInFiles", "classes": "thresholdInClasses", "interfaces": "thresholdInInterfaces", "objects": "thresholdInObjects", "enums": "thresholdInEnums"}
SLOWEST = re.compile(r"\| ([\w.]+#[^|]+) \| ([\d.]+) s \| \d+ s \|")


class Files(check_limits.Tree):
    """The files of the working folder in the place of the files of a commit."""

    def __init__(self, root: pathlib.Path):
        super().__init__("")
        self.root = root

    def read(self, path: str) -> str | None:
        file = self.root / path
        return file.read_text(encoding="utf-8") if file.is_file() else None


def limits(root: pathlib.Path) -> list[tuple[dict, tuple[str, ...], float]]:
    """Every value of the registry, as its entry, its keys and the value."""
    tree = Files(root)
    entries, problems = check_limits.load(tree, strict=True)
    if problems:
        raise check_limits.Unusable(" ".join(problems))
    return [(entry, keys, value) for entry in entries.values() for keys, value in check_limits.values(entry, tree.read(entry["file"]) or "").items()]


# What the jobs measure


def mutation(path: pathlib.Path) -> float:
    """The share of changes that the tests notice, as the whole percent that PIT prints and compares."""
    noticed = [change.get("detected") == "true" for change in ET.parse(path).getroot().iter("mutation")]
    # PIT gives 100 only when every change is noticed.
    return min(math.floor(100 * sum(noticed) / len(noticed) + 0.5), 100 if all(noticed) else 99)


def coverage(path: pathlib.Path) -> float:
    counter = next(item for item in ET.parse(path).getroot().findall("counter") if item.get("type") == "LINE")
    covered, missed = int(counter.get("covered")), int(counter.get("missed"))
    return 100 * covered / (covered + missed)


def detekt(folder: pathlib.Path, run: str) -> dict[str, float]:
    """The largest value for each rule and setting, such as LongMethod.threshold, from the two reports of a run. The text has the values and the XML
    has the messages, which say whether a finding is about a file or a class and about a function or a constructor."""
    messages: dict[tuple[str, ...], list[str]] = {}
    for file in ET.parse(folder / f"{run}.xml").getroot().iter("file"):
        for error in file.iter("error"):
            messages.setdefault((file.get("name"), error.get("line"), error.get("column"), error.get("source").removeprefix("detekt.")), []).append(error.get("message"))
    largest: dict[str, float] = {}
    for line in (folder / f"{run}.txt").read_text(encoding="utf-8", errors="replace").splitlines():
        found = re.match(r"(\w+) - (?:(\d+)/\d+ - )?\[.*?\] at (/.*?):(\d+):(\d+)(?: |$)", line)
        if not found:
            continue
        rule, value = found.group(1), float(found.group(2) or 0)
        for message in messages.get((*found.group(3, 4, 5), rule), [""]):
            setting = "threshold"
            if rule == "TooManyFunctions":
                told = re.search(r"with '(\d+)' .*threshold inside (\w+) is", message)
                if not told:
                    continue
                value, setting = float(told.group(1)), KINDS[told.group(2)]
            elif rule == "LongParameterList":
                setting = "constructorThreshold" if message.startswith("The constructor") else "functionThreshold"
            elif rule in ("ReturnCount", "ThrowsCount"):
                # The run looks for more than one below the limit, so a finding has the value of the limit.
                setting = "max"
            largest[f"{rule}.{setting}"] = max(value, largest.get(f"{rule}.{setting}", 0.0))
    return largest


def measure(root: pathlib.Path, kind: str, paths: list[pathlib.Path]) -> dict[str, float]:
    """The measured value of each limit of a kind, by its name in the registry."""
    found: dict[str, float] = {}
    reports: dict[str, dict[str, float]] = {}
    for entry, keys, value in limits(root):
        pattern, file = entry.get("pattern", ""), entry["file"]
        if kind == "mutation" and "--mutationThreshold" in pattern:
            found[entry["name"]] = mutation(paths[0])
        elif kind == "coverage" and "minBound" in pattern:
            found[entry["name"]] = coverage(paths[0] if file.startswith("core/") else paths[1])
        elif kind == "detekt" and file.startswith("config/detekt/"):
            run = RUNS_OF_DETEKT[pathlib.PurePath(file).name]
            if run not in reports:
                reports[run] = detekt(paths[0], run)
            rule, setting = SETTING.search(pattern).groups()
            if setting == "max":
                found[entry["name"]] = value if f"{rule}.max" in reports[run] else value - 1
            else:
                found[entry["name"]] = reports[run].get(f"{rule}.{setting}", 0.0)
    return found


# What GitHub tells of the runs


def ask(address: str, *options: str) -> str | None:
    """An answer of the GitHub API, or None when there is none."""
    done = subprocess.run(["gh", "api", *options, address], capture_output=True, text=True, errors="replace")
    return done.stdout if done.returncode == 0 else None


def log_of(repository: str, job: dict) -> str:
    """The log of a job that has ended. A newer gh refuses a text with colours without the option, and an older one does not know it."""
    address = f"repos/{repository}/actions/jobs/{job['id']}/logs"
    return ask(address, "--allow-escape-sequences") or ask(address) or ""


def told(log: str) -> dict[str, float]:
    """The values that a job measured, from its log."""
    found = {}
    for line in log.splitlines():
        if MARK in line:
            try:
                item = json.loads(line.split(MARK, 1)[1])
                found[item["name"]] = float(item["value"])
            except (ValueError, KeyError, TypeError):
                continue
    return found


def side_by_side(work, items: list) -> list:
    with concurrent.futures.ThreadPoolExecutor(8) as pool:
        return list(pool.map(work, items))


def finished(repository: str, workflow: str, which: str, count: int) -> list[dict]:
    """The newest finished runs of a workflow for an event or a branch, without the ones that were cancelled. GitHub gives at most a hundred on a page. Without
    an answer for one of the pages there are none, so that a part of them never stands for all."""
    runs: list[dict] = []
    size = min(100, 2 * count)
    for page in itertools.count(1):
        text = ask(f"repos/{repository}/actions/workflows/{workflow}/runs?{which}&status=completed&per_page={size}&page={page}")
        if not text:
            return []
        listed = json.loads(text)["workflow_runs"]
        runs += [run for run in listed if run["conclusion"] not in ("cancelled", "skipped")]
        if len(runs) >= count or len(listed) < size:
            return runs[:count]


def jobs_of(repository: str, run: int | str, attempt: int = 1) -> list[dict]:
    """The jobs of an attempt of a run, and none when they cannot be read. A second attempt can be of a few jobs, and it runs them with a warm cache,
    so the first one counts for the times."""
    try:
        return check_job_times.listed(repository, str(run), attempt)
    except (subprocess.CalledProcessError, ValueError) as error:
        print(f"The jobs of the run {run} could not be read: {error}")
        return []


def times(repository: str, jobs: list[dict], budgets: dict, by_job: bool = False) -> tuple[dict[str, list[float]], dict[str, float]]:
    """The minutes of each job that passed, by the name of its budget or by its own name, and those of the whole run when every job passed. In a run of the
    night most jobs run hundreds of tests and go on after a test that failed, so there a job that failed counts as well."""
    ran = [job for job in jobs if job.get("status") == "completed" and job.get("conclusion") != "skipped"
           and check_job_times.seconds(job.get("started_at"), job.get("completed_at")) is not None]
    # A job that started before the job that builds for it can have waited for its runner. The other waits are short, and the log of every job is too much. A job
    # that takes what several others have at their end waits for them in every run.
    late = []
    for job in ran:
        pattern = check_job_times.source_of(job, budgets)
        sources = [other for other in ran if pattern and not fits(job, pattern) and fits(other, pattern)]
        if len(sources) > 1 or any(other["started_at"] > job["started_at"] for other in sources):
            late.append(job)
    check_job_times.read_moments(repository, late, budgets)
    lost = {id(job): sum(check_job_times.not_counted(job, budgets).values()) for job in ran}
    ended = ("success", "failure") if "machine_minutes" in budgets else ("success",)
    found: dict[str, list[float]] = {}
    for job in ran:
        name = next((pattern for pattern in budgets["job_minutes"] if fits(job, pattern)), None)
        if name and job["conclusion"] in ended:
            name = check_job_times.own_name(job["name"]) if by_job else name
            found.setdefault(name, []).append((check_job_times.seconds(job["started_at"], job["completed_at"]) - lost[id(job)]) / 60)
    measured = [job for job in ran if not check_job_times.own_name(job["name"]).startswith(check_job_times.SELF)]
    if not measured or any(job["conclusion"] not in ended for job in measured):
        return found, {}
    together = sum(check_job_times.seconds(job["started_at"], job["completed_at"]) - lost[id(job)] for job in measured)
    whole = check_job_times.work_time(measured, lost, check_job_times.follow_ups(measured, budgets))
    return found, {"check_minutes": whole / 60, "machine_minutes": together / 60}


def fits(job: dict, pattern: str) -> bool:
    return check_job_times.fnmatch.fnmatchcase(check_job_times.own_name(job["name"]), pattern)


# The slack


def proposal(entry: dict, value: float, measured: float) -> float | None:
    """The tighter value that holds for the measured one, or None when the limit has it already."""
    if entry["file"].startswith("config/detekt/"):
        wanted = measured if SETTING.search(entry["pattern"]).group(2) == "max" else measured + 1
    elif entry["direction"] == "up":
        wanted = math.floor(measured)
    else:
        # The product of a time and the margin is not exact, so a hair above a whole number is that number.
        wanted = math.ceil(measured * MARGIN - 1e-9)
    return wanted if check_limits.looser(entry, value, wanted) else None


def is_floor(entry: dict) -> bool:
    return entry["direction"] == "up"


def describe(value: float) -> str:
    return check_limits.number(round(value, 2))


def rows(root: pathlib.Path, measured: dict[str, float], history: dict[str, tuple[list[float], bool]], shares: dict[str, list[float]]) -> list[dict]:
    """Every limit with what was measured for it. history holds the times by the name of the limit and the key of the job, and whether they come from
    enough runs for a tighter value. shares holds the measured shares of the newest runs on main by the name of the floor."""
    found = []
    for entry, keys, value in limits(root):
        label = check_limits.label(entry, keys)
        row = {"entry": entry, "keys": keys, "label": label, "value": value, "measured": "not measured in this run", "wanted": None}
        if label in history:
            taken, enough = sorted(history[label][0]), history[label][1]
            row["measured"] = f"longest {describe(taken[-1])}"
            if len(taken) > 1:
                row["measured"] = f"median {describe(statistics.median(taken))}, 90th percentile {describe(taken[math.ceil(0.9 * len(taken)) - 1])}, longest {describe(taken[-1])}"
            row["wanted"] = proposal(entry, value, taken[-1]) if enough else None
        elif entry["name"] in measured and is_floor(entry):
            taken = shares.get(entry["name"], [])
            row["measured"] = describe(measured[entry["name"]]) + (f", lowest of {len(taken)} runs {describe(min(taken))}" if taken else "")
            row["wanted"] = proposal(entry, value, min(taken)) if len(taken) >= MINIMUM_RUNS else None
        elif entry["name"] in measured:
            row["measured"] = describe(measured[entry["name"]])
            row["wanted"] = proposal(entry, value, measured[entry["name"]])
        elif not entry["file"].startswith((".github/", "config/detekt/")) and not entry["file"].endswith("build.gradle.kts"):
            row["measured"] = "counted, no slack"
        found.append(row)
    return found


def table(found: list[dict]) -> str:
    """The limits that have slack in a table, and all others below it, folded."""
    def lines(part: list[dict]) -> str:
        body = [f"| {row['label']} | {describe(row['value'])} | {row['measured']} | {'' if row['wanted'] is None else describe(row['wanted'])} |" for row in part]
        return "\n".join(["| Limit | Value | Measured | Tighter value |", "| --- | ---: | --- | ---: |", *body]) + "\n"

    loose, tight = [row for row in found if row["wanted"] is not None], [row for row in found if row["wanted"] is None]
    head = f"{len(loose)} of {len(found)} limits can be tighter. scripts/limit_slack.py propose --write sets them.\n\n{lines(loose)}\n" if loose else ""
    return f"{head}<details><summary>{len(tight)} limits without a tighter value</summary>\n\n{lines(tight)}\n</details>\n"


def gather(root: pathlib.Path, repository: str, jobs: list[dict], runs: list[dict], nights: list[dict]) -> list[dict]:
    """The slack of every limit from the logs of the jobs of one run, the job times of that run or of the given ones, and those of the nights."""
    budgets = json.loads((root / ".github" / "time-budgets.json").read_text(encoding="utf-8"))
    names = {".".join(key for key in entry["path"] if key != "*"): entry["name"] for entry, _, _ in limits(root) if entry["file"].endswith("time-budgets.json")}
    passed = {check_job_times.own_name(job["name"]): job for job in jobs if job.get("conclusion") == "success"}
    measured: dict[str, float] = {}
    for log in side_by_side(lambda name: log_of(repository, passed[name]), [name for name in (MUTATION, UNIT, BUILD) if name in passed]):
        measured |= told(log)
    history: dict[str, tuple[list[float], bool]] = {}

    def add(section: str, part: dict, lists: list[list[dict]], needed: int) -> None:
        taken: dict[str, list[float]] = {}
        for found, whole in side_by_side(lambda listed: times(repository, listed, part), lists):
            for name, minutes in found.items():
                taken.setdefault(f"{names[section + 'job_minutes']}, {name}", []).extend(minutes)
            for key, minutes in whole.items():
                if section + key in names:
                    taken.setdefault(names[section + key], []).append(minutes)
        history.update({label: (minutes, min(len(lists), len(minutes)) >= needed) for label, minutes in taken.items()})

    lists = side_by_side(lambda run: jobs_of(repository, run["id"]), runs) if runs else [jobs]
    add("", budgets, lists, MINIMUM_RUNS)
    if nights:
        add("nightly.", budgets["nightly"], side_by_side(lambda run: jobs_of(repository, run["id"]), nights), MINIMUM_NIGHTS)
    if runs:
        newest = [listed for run, listed in zip(runs, lists) if run["event"] == "push"][:DEVICE_RUNS]
        device = [job for listed in newest for job in listed if any(fits(job, pattern) for pattern in budgets.get("waits_for") or {}) and job.get("conclusion") == "success"]
        slowest = [float(found.group(2)) for found in map(SLOWEST.search, side_by_side(lambda job: log_of(repository, job), device)) if found]
        history |= {names["test_seconds"]: (slowest, len(slowest) >= MINIMUM_RUNS)} if slowest else {}
    of_main = [listed for run, listed in zip(runs, lists) if run["event"] == "push"]
    shares: dict[str, list[float]] = {}
    for kind in (MUTATION, UNIT):
        jobs_of_kind = [job for listed in of_main for job in listed if check_job_times.own_name(job["name"]) == kind and job.get("conclusion") == "success"]
        for values in map(told, side_by_side(lambda job: log_of(repository, job), jobs_of_kind[:MINIMUM_RUNS])):
            for name, value in values.items():
                shares.setdefault(name, []).append(value)
    return rows(root, measured, history, shares)


def write(root: pathlib.Path, found: list[dict]) -> list[str]:
    """Puts the tighter values into their files. The names of the files that changed."""
    changed = {}
    for row in found:
        if row["wanted"] is None:
            continue
        entry, path = row["entry"], root / row["entry"]["file"]
        text = changed.get(path) or path.read_text(encoding="utf-8")
        new = describe(row["wanted"])
        if "pattern" in entry:
            place = re.search(entry["pattern"], text, re.MULTILINE)
            text = text[:place.start(1)] + new + text[place.end(1):]
        else:
            keys = iter(row["keys"])
            data = node = json.loads(text)
            path_of_keys = [next(keys) if key == "*" else key for key in entry["path"]]
            for key in path_of_keys[:-1]:
                node = node[key]
            node[path_of_keys[-1]] = int(row["wanted"])
            text = json.dumps(data, indent=1, ensure_ascii=False) + text[len(text.rstrip()):]
        changed[path] = text
    for path, text in changed.items():
        path.write_text(text, encoding="utf-8")
    return sorted(path.relative_to(root).as_posix() for path in changed)


def main(arguments: list[str], root: pathlib.Path = ROOT) -> int:
    words = [word for word in arguments if word != "--write"]
    if words[:1] == ["measure"] and len(words) == (4 if words[1:2] == ["coverage"] else 3) and words[1] in ("mutation", "coverage", "detekt"):
        for name, value in measure(root, words[1], [pathlib.Path(path) for path in words[2:]]).items():
            print(MARK + json.dumps({"name": name, "value": round(value, 3)}))
        return 0
    repository = os.environ.get("GITHUB_REPOSITORY", "yyan115/tidal-app")
    if arguments == ["report"]:
        found = gather(root, repository, jobs_of(repository, os.environ["GITHUB_RUN_ID"], int(os.environ["GITHUB_RUN_ATTEMPT"])), [], [])
    elif words[:1] == ["propose"] and len(words) <= 2 and all(re.fullmatch(r"[1-9]\d*", word) for word in words[1:]):
        count = int(words[1]) if len(words) == 2 else 50
        runs = finished(repository, "check.yml", "event=push&branch=main", count)
        found = gather(root, repository, jobs_of(repository, runs[0]["id"]) if runs else [],
                       runs + finished(repository, "check.yml", "event=pull_request", count), finished(repository, "nightly.yml", "branch=main", 10))
    else:
        print("Usage: scripts/limit_slack.py measure KIND PATH... | report | propose [RUNS] [--write]", file=sys.stderr)
        return 2
    text = table(found)
    print(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
            summary.write("### Slack of the limits\n\n" + text + "\n")
    if "--write" in arguments:
        print("Changed: " + (", ".join(write(root, found)) or "nothing"))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
