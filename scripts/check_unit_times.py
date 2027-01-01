#!/usr/bin/env python3
"""Fails when the unit tests of the app take a job of the checks longer than its limit allows, and names the classes and tests that grew.

The job Time budgets lists the time of each job and fails no time, because one runner can be much slower than another. This check takes the speed of the runners
out, so that it can fail. Each of the three jobs that run the tests of the app has a runner of its own: the check compares the time of each class of the job with
its time in scripts/unit_class_seconds.tsv, and the middle of these ratios is the speed of that runner. Every time of the job is divided by it. The tests of
each job, counted this way, may take unit_tests.part_seconds of .github/time-budgets.json, which leaves the job within its budget of minutes. A change that takes more fails its own pull request, which names the classes that grew the most, each with its
slowest test. A class that is new or grew much is named also while the job is within its limit, so that a slow test is seen at once.

A run in which every class is slower is a slow runner up to SLOWEST_RUNNER times the times of the record. Above that the rest counts as time of the tests.

To write the record again, from the reports of one or more runs of the checks:
    gh run download RUN_ID -p 'unit-test-results-part-*' -D /tmp/results/RUN_ID
    scripts/check_unit_times.py --write /tmp/results/RUN_ID
A new record changes no limit.

Usage: scripts/check_unit_times.py FOLDER...
       scripts/check_unit_times.py --write FOLDER...
Each FOLDER holds the reports that the jobs of the unit tests uploaded.
"""
import html
import json
import os
import pathlib
import re
import statistics
import sys

import split_unit_tests

ROOT = pathlib.Path(__file__).resolve().parent.parent
RECORD = ROOT / "scripts" / "unit_class_seconds.tsv"
BUDGETS = ROOT / ".github" / "time-budgets.json"
PARTS_OF_THE_TESTS = ROOT / "app" / "unit-test-parts.txt"
# A class below these seconds in the record says nothing about the speed of the runner, and a middle of fewer classes says too little.
TELLS_SPEED, CLASSES_FOR_SPEED = 1.0, 30
FASTEST_RUNNER, SLOWEST_RUNNER = 0.5, 1.5
# A class is named when it took this much more than the record, in seconds and times over.
# The first class of each process loads Android for it, which takes up to seven seconds, so less than this says nothing.
GREW_SECONDS, GREW_TIMES, NEW_SECONDS = 8.0, 1.5, 8.0
# In a job over its limit, the classes that grew by at least these seconds are named, the ones that grew the most first.
WORTH_NAMING = 1.0
NAMED = 5
PREFIX = "io.github.yyan115.opentune."
# A row of the list of the tests in the report of one class: the name of the test and its time in milliseconds.
TEST_ROW = re.compile(r'<td class="path" hidden="">([^<]+)</td>\s*<td>\d+</td>\s*<td>\d+</td>\s*<td>\d+</td>\s*<td data-sort-value="(\d+)"')


def read_record(path: pathlib.Path) -> dict[str, float]:
    rows = [line.split("\t") for line in path.read_text(encoding="utf-8").splitlines() if line and not line.startswith("#")]
    return {name: float(seconds) for name, seconds in rows[1:]}


def written(times: dict[str, float]) -> str:
    head = ("# The seconds of each class of the unit tests of the app in a run of the checks, from which scripts/check_unit_times.py takes the speed of a runner.",
            "# Written by scripts/check_unit_times.py --write.", "class\tseconds")
    return "\n".join([*head, *(f"{name}\t{seconds:.1f}" for name, seconds in sorted(times.items()))]) + "\n"


def speed(times: dict[str, float], record: dict[str, float]) -> float:
    """How many times longer the runner took than the one of the record, or for which the record has too few classes an error."""
    ratios = [times[name] / seconds for name, seconds in record.items() if seconds >= TELLS_SPEED and name in times]
    if len(ratios) < CLASSES_FOR_SPEED:
        raise SystemExit(f"::error::{RECORD.name} names only {len(ratios)} classes of this run that tell the speed of the runner, so it has to be written again.")
    return min(SLOWEST_RUNNER, max(FASTEST_RUNNER, statistics.median(ratios)))


def slowest_test(folders: list[pathlib.Path], name: str) -> str:
    """The slowest test of a class with its seconds, from the report of the class, or nothing when the report has no list of its tests."""
    for folder in folders:
        for page in folder.rglob(f"testDebugUnitTest/{name}/index.html"):
            rows = TEST_ROW.findall(page.read_text(encoding="utf-8"))
            if rows:
                test, milliseconds = max(rows, key=lambda row: int(row[1]))
                return f"{html.unescape(test)} {int(milliseconds) / 1000:.1f} s"
    return ""


def judge(times: dict[str, float], record: dict[str, float], job_of: dict[str, int], limit: float) -> tuple[list[str], list[tuple[str, float, float, int]], list[int]]:
    """The lines of the summary, the classes to name as their name, seconds, seconds of the record and job, and the jobs over the limit. The named classes
    are the ones that grew the most in a job over the limit, and every class that is new and slow or grew much."""
    first = split_unit_tests.PARTS[0]
    parts = {part: {name: seconds for name, seconds in times.items() if job_of.get(name, first) == part} for part in split_unit_tests.PARTS}
    factors = {part: speed(of, record) for part, of in parts.items() if of}
    adjusted = {name: seconds / factors[part] for part, of in parts.items() for name, seconds in of.items()}
    totals = {part: sum(adjusted[name] for name in of) for part, of in parts.items()}
    lines = ["With the speed of its runner taken out of the times of each job:", "", "| Job | Times of the record | Seconds of the tests | Limit |",
             "| --- | ---: | ---: | ---: |",
             *(f"| part {part} of 4 | {factors[part]:.2f} | {totals[part]:.0f} | {limit:.0f} |" for part in factors)]
    named: dict[str, tuple[str, float, float, int]] = {}
    grown = sorted(adjusted, key=lambda name: (record.get(name, 0.0) - adjusted[name], name))
    for part in parts:
        if totals[part] > limit:
            for name in [name for name in grown if job_of.get(name, first) == part and adjusted[name] - record.get(name, 0.0) >= WORTH_NAMING][:NAMED]:
                named[name] = (name, adjusted[name], record.get(name, 0.0), part)
    for name in grown:
        before, now = record.get(name), adjusted[name]
        if (before is None and now > NEW_SECONDS) or (before is not None and now - before > GREW_SECONDS and now > GREW_TIMES * before):
            named[name] = (name, now, before or 0.0, job_of.get(name, first))
    return lines, list(named.values()), [part for part in parts if totals[part] > limit]


def main(arguments: list[str]) -> int:
    write = arguments[:1] == ["--write"]
    folders = [pathlib.Path(argument) for argument in arguments[write:]]
    if not folders:
        print(__doc__.strip().splitlines()[-3], file=sys.stderr)
        return 2
    times = split_unit_tests.read_times(folders)
    if not times:
        print("::error::No report of the unit tests of the app was found, so their time is not known.")
        return 1
    if write:
        RECORD.write_text(written(times), encoding="utf-8")
        print(f"{RECORD.name}: {len(times)} classes")
        return 0
    limit = float(json.loads(BUDGETS.read_text(encoding="utf-8"))["unit_tests"]["part_seconds"])
    lines, named, over = judge(times, read_record(RECORD), split_unit_tests.read_parts(PARTS_OF_THE_TESTS), limit)
    level = "error" if over else "warning"
    if named:
        lines += ["", "| Class | Seconds now | In the record | Job | Slowest test |", "| --- | ---: | ---: | --- | --- |"]
        for name, now, before, part in named:
            slowest = slowest_test(folders, name)
            short = name.removeprefix(PREFIX)
            lines.append(f"| {short} | {now:.1f} | {before:.1f} | {part} | {slowest} |")
            print(f"::{level} title=Time of the unit tests::{short} took {now:.1f} s and {before:.1f} s in the record. Slowest test: {slowest or 'not listed'}.")
    for part in over:
        print(f"::error title=Time of the unit tests::The unit tests of the app in part {part} of 4 take more than the {limit:.0f} s that their job has for them. "
              "Make the named tests faster. When the tests are as fast as they can be, share the classes anew with scripts/split_unit_tests.py.")
    text = "\n".join(lines)
    print(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
            summary.write("### Time of the unit tests of the app\n\n" + text + "\n")
    return 1 if over else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
