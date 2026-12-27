#!/usr/bin/env python3
"""Prints the tests that failed at least once in the last nightly runs, from the records that the jobs of the nightly run keep (scripts/record_tests.py).

For each such test the table gives how often it failed, in how many runs, on which Android versions, and whether it also passed on a commit on which
it failed. A test that failed and also passed on the same commit is flaky: the code did not change, and the result did. A test that failed on every
commit on which it ran, and never passed on that commit, is broken. A test that is both, on different commits, is named so. The Android versions are
those of the failures, and "unit" is a unit test.

Usage: scripts/flaky_record.py [--runs N] [--current RUN] [--keep FOLDER] [--records FOLDER]
The nightly run keeps the records of all of its jobs a second time, in one artifact named night-records, which the script downloads for an earlier run
with one download. A night has about a hundred records, and the tokens of the jobs of a repository have 1,000 requests an hour together, which fourteen
nights of one download for each record would pass. A run without the artifact, such as one from before it, gives its records one by one.
--keep puts the records of the run of --current into FOLDER for that artifact, before an earlier run is asked for, so that a download that fails does not
lose the artifact of this run.
Without --records the script reads the records of the last N completed runs of the nightly workflow on main, 14 when N is left out, with the gh tool.
Runs that were cancelled do not count. --current adds a run that has not ended, such as the one that calls the script. With --records the script reads
the record files under FOLDER and asks GitHub for nothing. The table goes to the output and to GITHUB_STEP_SUMMARY when it is set.
"""
import argparse
import collections
import dataclasses
import json
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile

WORKFLOW = "nightly.yml"
BRANCH = "main"
PATTERN = "test-record-*"
TOGETHER = "night-records"
PACKAGE = "io.github.yyan115.opentune."


def repository() -> list[str]:
    return ["--repo", os.environ["GITHUB_REPOSITORY"]] if os.environ.get("GITHUB_REPOSITORY") else []


def gh(*arguments: str) -> str:
    done = subprocess.run(["gh", *arguments, *repository()], capture_output=True, text=True)
    if done.returncode:
        raise SystemExit(f"::error::gh {' '.join(arguments[:2])} failed: {(done.stderr or done.stdout).strip()}")
    return done.stdout


def last_runs(count: int) -> list[str]:
    """The numbers of the last completed runs of the nightly workflow on main that were not cancelled, the newest first."""
    listed = json.loads(gh("run", "list", "--workflow", WORKFLOW, "--branch", BRANCH, "--status", "completed", "--limit", str(count * 3),
                           "--json", "databaseId,conclusion"))
    return [str(run["databaseId"]) for run in listed if run["conclusion"] in ("success", "failure")][:count]


def download(run: str, folder: pathlib.Path, together: bool = True) -> None:
    """Downloads the records of a run, from the one artifact that holds all of them when together says so and the run has it. A run without records is no
    error: it is an older run, a run of only the download queues, or a run whose artifacts have expired."""
    for choice in ([["--name", TOGETHER]] if together else []) + [["--pattern", PATTERN]]:
        done = subprocess.run(["gh", "run", "download", run, *choice, "--dir", str(folder / run), *repository()], capture_output=True, text=True)
        if not done.returncode:
            return
        if not any(text in done.stderr + done.stdout for text in ("no artifact matches", "no valid artifacts")):
            raise SystemExit(f"::error::The records of run {run} could not be downloaded: {(done.stderr or done.stdout).strip()}")


def read_records(folder: pathlib.Path) -> list[dict]:
    records = []
    for path in sorted(folder.rglob("*.json")):
        try:
            found = json.loads(path.read_text(encoding="utf-8"))
        except ValueError:
            print(f"::warning::{path.name} is no JSON, so it is left out.")
            continue
        if isinstance(found, dict) and found.get("format") == 1 and isinstance(found.get("tests"), dict):
            records.append(found)
    return records


@dataclasses.dataclass(frozen=True)
class Result:
    run: str
    sha: str
    place: str  # the Android version, or unit
    status: str
    message: str


@dataclasses.dataclass(frozen=True)
class Row:
    name: str
    kind: str
    failed: int
    total: int
    runs: int
    places: list[str]
    last: Result


def analyze(records: list[dict]) -> list[Row]:
    """The tests that failed, the ones that failed most often first."""
    results: dict[str, list[Result]] = collections.defaultdict(list)
    for record in records:
        place = record.get("android") or "unit"
        for name, entry in record["tests"].items():
            results[name].append(Result(str(record.get("run")), str(record.get("sha")), place, entry[0], entry[2] if len(entry) > 2 else ""))
    rows = []
    for name, found in results.items():
        failed = [result for result in found if result.status == "failed"]
        if not failed:
            continue
        passed_on = {result.sha for result in found if result.status == "passed"}
        mixed = {result.sha for result in failed} & passed_on
        only_failed = {result.sha for result in failed} - passed_on
        kind = "flaky and broken" if mixed and only_failed else "flaky" if mixed else "broken"
        places = sorted({result.place for result in failed}, key=lambda place: (place == "unit", float(place) if place != "unit" else 0))
        rows.append(Row(name, kind, len(failed), len(found), len({result.run for result in failed}), places,
                        max(failed, key=lambda result: int(result.run) if result.run.isdigit() else 0)))
    return sorted(rows, key=lambda row: (-row.failed, row.name))


def render(rows: list[Row], runs: list[str], records: list[dict]) -> str:
    seen = sorted({str(record.get("run")) for record in records}, key=lambda run: int(run) if run.isdigit() else 0, reverse=True)
    head = f"{len(seen)} {'run' if len(seen) == 1 else 'runs'} with {len(records)} {'record' if len(records) == 1 else 'records'} of jobs: {', '.join(seen) if seen else 'none'}."
    if runs and len(runs) != len(seen):
        head += f" No record of the runs {', '.join(sorted(set(runs) - set(seen)))}."
    if not rows:
        return f"{head}\n\nNo test failed in these runs.\n"
    lines = [head, "", "| Test | Kind | Failed | Runs with a failure | Android | Last failure |", "| --- | --- | ---: | ---: | --- | --- |"]
    for row in rows:
        message = row.last.message.replace("|", "\\|")
        lines.append(f"| {row.name.removeprefix(PACKAGE)} | {row.kind} | {row.failed} of {row.total} | {row.runs} | {', '.join(row.places)} | "
                     f"run {row.last.run}: {message} |")
    return "\n".join(lines) + "\n"


def main(arguments: list[str]) -> int:
    parser = argparse.ArgumentParser(description="Prints the tests that failed in the last nightly runs.")
    parser.add_argument("--runs", type=int, default=14)
    parser.add_argument("--current")
    parser.add_argument("--keep", type=pathlib.Path)
    parser.add_argument("--records")
    options = parser.parse_args(arguments)
    runs: list[str] = []
    if options.records:
        records = read_records(pathlib.Path(options.records))
        title = "Failed and flaky tests"
    else:
        runs = ([options.current] if options.current else []) + [run for run in last_runs(options.runs) if run != options.current]
        with tempfile.TemporaryDirectory() as folder:
            for run in runs:
                # The run that calls the script may have an artifact from an earlier attempt, which lacks what ran again.
                download(run, pathlib.Path(folder), together=run != options.current)
                # The run that calls the script comes first.
                if options.keep and run == options.current and (pathlib.Path(folder) / run).is_dir():
                    shutil.copytree(pathlib.Path(folder) / run, options.keep, dirs_exist_ok=True)
            records = read_records(pathlib.Path(folder))
        title = f"Failed and flaky tests of the last {options.runs} nightly runs"
    text = render(analyze(records), runs, records)
    print(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
            summary.write(f"### {title}\n\n{text}\n")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
