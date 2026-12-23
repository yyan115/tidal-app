#!/usr/bin/env python3
"""Fails when a device test took longer than its time budget in the checks of a pull request.

The budgets are in .github/time-budgets.json: test_seconds for every test, and a longer budget with its reason for a test that the file names.
A test is named by its class and method, as the result files give it, such as io.github.yyan115.opentune.HomeTopTest#homeOpensAtTheCardOfTheLastTrack.
The parameter of a parameterized test is part of the name, and a name without the parameter covers each parameter.

Usage: scripts/check_test_times.py FOLDER [BUDGETS]
FOLDER holds the result files of the run, such as shard-results. It prints the slowest tests, and writes them to the summary of the job on GitHub.
"""
import json
import os
import pathlib
import re
import sys
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parent.parent
PARAMETER = re.compile(r"\[[^\]]*\]$")


def read(folder: pathlib.Path) -> dict[str, float]:
    """The time of each test in seconds. A test that ran twice keeps its longest time."""
    times: dict[str, float] = {}
    for path in sorted(folder.rglob("*.xml")):
        try:
            cases = ET.parse(path).getroot().iter("testcase")
        except ET.ParseError:
            continue
        for case in cases:
            name = f"{case.get('classname')}#{case.get('name')}"
            times[name] = max(float(case.get("time") or 0), times.get(name, 0.0))
    return times


def budget_of(name: str, budgets: dict) -> float:
    """The smaller one of the budgets that name the test with and without its parameter, or the budget of every test when neither does."""
    tests = budgets.get("tests", {})
    return min((float(tests[key]["seconds"]) for key in {name, PARAMETER.sub("", name)} if key in tests), default=float(budgets["test_seconds"]))


def main(arguments: list[str]) -> int:
    if len(arguments) not in (1, 2):
        print("Usage: scripts/check_test_times.py FOLDER [BUDGETS]", file=sys.stderr)
        return 2
    folder = pathlib.Path(arguments[0])
    budgets = json.loads(pathlib.Path(arguments[1] if len(arguments) == 2 else ROOT / ".github" / "time-budgets.json").read_text())
    times = read(folder)
    if not times:
        print(f"No test results were found in {folder}, so the times of the tests cannot be checked.", file=sys.stderr)
        return 1
    over = [(seconds, name) for name, seconds in times.items() if seconds > budget_of(name, budgets)]
    lines = ["| Test | Time | Budget |", "| --- | ---: | ---: |"]
    for name, seconds in sorted(times.items(), key=lambda item: -item[1])[:15]:
        lines.append(f"| {name.removeprefix('io.github.yyan115.opentune.')} | {seconds:.1f} s | {budget_of(name, budgets):.0f} s |")
    report = f"Slowest of {len(times)} tests, {sum(times.values()):.0f} s in all\n\n" + "\n".join(lines) + "\n"
    print(report)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
            summary.write("### Test times\n\n" + report + "\n")
    for seconds, name in sorted(over, reverse=True):
        print(f"::error::{name} took {seconds:.1f} s, over its budget of {budget_of(name, budgets):.0f} s in .github/time-budgets.json")
    return 1 if over else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
