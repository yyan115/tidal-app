#!/usr/bin/env python3
"""Writes the measured seconds of the unit tests into scripts/unit_test_seconds.tsv, from the reports of runs of main.

Usage: scripts/write_unit_test_seconds.py [--file FILE] FOLDER...
Each FOLDER holds what one job of a run uploaded, as gh run download gives it: the reports of the job "Unit tests", which runs each test once, or those
of a part of the job "New tests, many runs", which runs a test many times. Run it in the root of the repository, at the commit of the runs.

A test counts what fifty runs of it took, and the longest of them when more than one run measured it, also against the row that it has. A test that
never ran many times keeps its row, or else counts fifty times the middle one of its single runs. A row stands for a test whose seconds differ from
the guess of its kind (scripts/changed_tests.py), and the row of a test that is gone leaves.
"""
import argparse
import collections
import math
import pathlib
import re
import statistics
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import changed_tests  # noqa: E402
import check_repeat_times  # noqa: E402

# A row of the page of a class in the report of Gradle of a single run: the test, its runs, failures and skips, and its milliseconds.
ROW = re.compile(r'<td class="path" hidden="">([^<]*)</td>\s*<td>(\d+)</td>\s*<td>\d+</td>\s*<td>(\d+)</td>\s*<td data-sort-value="(\d+)">')
Times = dict[str, list[float]]


def many_runs(folder: pathlib.Path, module: str) -> dict[str, float]:
    """The seconds of fifty runs of each test that the results of the folder ran, when they are there."""
    found = {}
    for test, cases in check_repeat_times.unit_reports(folder / check_repeat_times.RESULTS[module]).items():
        # A share of a long test stands in the report under the class of the many runs, and its test has a row already.
        if not test.startswith(f"{check_repeat_times.MANY_RUNS}#"):
            per_run = sum(seconds for _, seconds in cases) / len(cases)
            found[f"{module}:{test}"] = per_run * len({name for name, _ in cases}) * changed_tests.UNIT_RUNS
    return found


def single_runs(folder: pathlib.Path, module: str) -> dict[str, float]:
    """The seconds of fifty times one run of each test, from the pages of the report."""
    task = check_repeat_times.RESULTS[module].rsplit("/", 1)[1]
    found: dict[str, float] = collections.defaultdict(float)
    for page in folder.glob(f"{module}/build/reports/tests/{task}/*/index.html"):
        for name, runs, skipped, milliseconds in ROW.findall(page.read_text(encoding="utf-8")):
            if runs == "1" and skipped == "0":
                found[f"{module}:{page.parent.name}#{name.split('[')[0]}"] += int(milliseconds) / 1000 * changed_tests.UNIT_RUNS
    return found


def measured(folders: list[pathlib.Path]) -> tuple[Times, Times]:
    """What the runs of many times and the single runs took, for each test."""
    many, single = collections.defaultdict(list), collections.defaultdict(list)
    for folder in folders:
        for module in check_repeat_times.RESULTS:
            results = many_runs(folder, module)
            for times, found in ((many, results), (single, {} if results else single_runs(folder, module))):
                for test, seconds in found.items():
                    times[test].append(seconds)
    return many, single


def guesses() -> dict[str, int]:
    """The guess for each unit test of the repository that the many runs can list."""
    found = {}
    for group in changed_tests.GROUPS:
        if group.kind != "unit":
            continue
        paths = [path for folder in group.sources for path in pathlib.Path(folder).rglob("*.kt")]
        declarations = [declaration for path in paths for declaration in
                        changed_tests.kotlin_tests.parse(path.as_posix(), path.read_text(encoding="utf-8"))]
        heavy = changed_tests.robolectric_classes(declarations)
        for name, methods in changed_tests.test_classes(declarations).items():
            if not name.startswith((changed_tests.THREAD_CHECKS, changed_tests.PICTURE_TESTS)):
                for method in methods:
                    entry = f"{group.module}:{name}#{method}"
                    found[entry] = changed_tests.guessed_seconds(entry, name in heavy)
    return found


def rows(old: dict[str, int], many: Times, single: Times, known: dict[str, int]) -> dict[str, int]:
    found = {}
    for test, guess in known.items():
        if test in many:
            seconds = max(old.get(test, 0), *many[test])
        elif test in old:
            seconds = old[test]
        elif test in single:
            seconds = statistics.median(single[test])
        else:
            continue
        # The times of the reports have three digits, and a sum of them must not round a whole second up.
        whole = max(1, math.ceil(round(seconds, 3)))
        if whole != guess:
            found[test] = whole
    return found


def main(arguments: list[str]) -> int:
    parser = argparse.ArgumentParser(description="Writes the measured seconds of the unit tests.")
    parser.add_argument("folders", nargs="+", type=pathlib.Path)
    parser.add_argument("--file", type=pathlib.Path, default=changed_tests.UNIT_TEST_TIMES)
    options = parser.parse_args(arguments)
    many, single = measured(options.folders)
    if not many and not single:
        print("::error::The folders hold no time of a unit test.")
        return 1
    text = options.file.read_text(encoding="utf-8").splitlines()
    head = [line for line in text if line.startswith("#")] + ["test\tseconds"]
    found = rows(changed_tests.read_seconds(options.file), many, single, guesses())
    options.file.write_text("".join(f"{line}\n" for line in head + [f"{test}\t{found[test]}" for test in sorted(found)]), encoding="utf-8")
    print(f"{len(found)} rows, {len(many)} tests ran many times and {len(single)} ran once.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
