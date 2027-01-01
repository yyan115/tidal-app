#!/usr/bin/env python3
"""Gives each class of the unit tests of the app to one of the jobs of the checks, so that the jobs take about the same time.

The checks of a pull request run the unit tests of the app in three jobs, each on its own machine. app/unit-test-parts.txt names the classes of the second
and of the third one, each with its number, and the first job runs every other class (app/build.gradle.kts). A class that the file does not know, such as a
new one, therefore runs in the first job. This script writes the file from the reports of the unit tests of one or more runs. It takes the classes from the
longest to the shortest and gives each one to the job that has the least time so far.

To write the file again, when one of the jobs comes near its time budget:
    gh run download RUN_ID -p 'unit-test-results-part-*' -D /tmp/results/RUN_ID
    scripts/split_unit_tests.py /tmp/results/RUN_ID > app/unit-test-parts.txt

Usage: scripts/split_unit_tests.py FOLDER...
Each FOLDER holds the reports that Gradle writes for the unit tests, with the index.html of the task testDebugUnitTest somewhere below it.
"""
import collections
import pathlib
import re
import sys

# The jobs that run the tests of the app.
PARTS = (1, 2, 3)
# A row of the list of the classes in the report of Gradle: the name of the class and its time in milliseconds.
ROW = re.compile(r'<td class="path">(io\.github\.yyan115\.opentune\.[\w.]+)</td>\s*<td>\d+</td>\s*<td>\d+</td>\s*<td>\d+</td>\s*<td data-sort-value="(\d+)"')
HEAD = ("# The classes of the unit tests of the app that the second and the third job of the checks run, each with the number of its job.",
        "# Every other class runs in the first job. Written by scripts/split_unit_tests.py.")


def read_times(folders: list[pathlib.Path]) -> dict[str, float]:
    """The seconds of each class. A class that several reports hold takes the mean of them, because the machines are not equally fast."""
    found: dict[str, list[float]] = collections.defaultdict(list)
    for folder in folders:
        for index in sorted(folder.rglob("index.html")):
            if index.parent.name == "testDebugUnitTest":
                for name, milliseconds in ROW.findall(index.read_text(encoding="utf-8")):
                    # The runner of the many runs is in the report of every run and runs no test of its own.
                    if not name.endswith(".RepeatedUnitTests"):
                        found[name].append(int(milliseconds) / 1000)
    return {name: sum(values) / len(values) for name, values in found.items()}


def split(times: dict[str, float]) -> dict[str, int]:
    """The job of each class. Equal times are ordered by name, so the result is always the same."""
    totals = dict.fromkeys(PARTS, 0.0)
    chosen = {}
    for name, seconds in sorted(times.items(), key=lambda item: (-item[1], item[0])):
        job = min(PARTS, key=lambda number: (totals[number], number))
        totals[job] += seconds
        chosen[name] = job
    return chosen


def listed(parts: dict[str, int]) -> list[str]:
    """The lines of the file: the classes of every job but the first, in the order of their job and their name."""
    return [f"{job} {name}" for job, name in sorted((job, name) for name, job in parts.items() if job != PARTS[0])]


def read_parts(path: pathlib.Path) -> dict[str, int]:
    """The job of each class that the file names."""
    lines = (line for line in path.read_text(encoding="utf-8").splitlines() if line and not line.startswith("#"))
    return {name: int(job) for job, name in (line.split(" ", 1) for line in lines)}


def main(arguments: list[str]) -> int:
    if not arguments:
        print(__doc__.strip().splitlines()[-2], file=sys.stderr)
        return 2
    times = read_times([pathlib.Path(argument) for argument in arguments])
    if not times:
        print("No report of the unit tests of the app was found.", file=sys.stderr)
        return 1
    print("\n".join([*HEAD, *listed(split(times))]))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
