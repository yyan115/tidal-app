#!/usr/bin/env python3
"""Compares the times of a part of the many runs with what the plan counts for its tests, and prints the rows to write.

scripts/changed_tests.py divides the unit tests of a pull request into parts by the seconds that it counts for each of them. A test that takes much
longer makes its part longer than its job may, and a job that reaches its limit is cancelled without a word about the test. This check works out,
from the runs that were made, what all runs of each test take. One runner
of GitHub can be four times slower than another, and the times of one test differ by up to twice on the same kind of runner. A part that ends within its
time must not fail for that, so there are two answers.
A warning, when a test took more than twice what it is counted, and more than 30 seconds above that.
A failure
- when a test took more than eight times what it is counted, and more than 120 seconds above that, which no slow runner explains,
- when the tests of the part took more than a part may (UNIT_SECONDS_LIMIT), with every test of the part that took more than it is counted,
- when there is no time of a test, because the check would then see nothing.
The message names each test and the row of scripts/unit_test_seconds.tsv to write for it.

Usage: scripts/check_repeat_times.py unit RUNS TEST...
RUNS is the number of runs of each test. TEST is module:package.Class#method, with @SHARE of SHARES when the test is shared, as the parts name it.
Run it in the root of the repository. The times are read from the reports that Gradle wrote for each module.
"""
import collections
import math
import pathlib
import sys
import xml.etree.ElementTree as ET

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import changed_tests  # noqa: E402

RESULTS = {"core": "core/build/test-results/test", "app": "app/build/test-results/testDebugUnitTest",
           "lint-rules": "lint-rules/build/test-results/test"}
# The names and the seconds of every run of a method. A parameterized method has one name for each parameter.
Cases = dict[str, list[tuple[str, float]]]


def unit_reports(folder: pathlib.Path) -> Cases:
    """The runs in the reports of Gradle in a folder."""
    cases: Cases = collections.defaultdict(list)
    for path in folder.glob("TEST-*.xml"):
        for case in ET.parse(path).getroot().iter("testcase"):
            name = case.get("name", "")
            cases[f"{case.get('classname')}#{name.split('[')[0]}"].append((name, float(case.get("time", "0"))))
    return cases


def heavy_classes(module: str) -> set[str]:
    """The classes of the unit tests of a module that use Robolectric."""
    paths = [path for group in changed_tests.GROUPS if group.module == module for folder in group.sources for path in pathlib.Path(folder).rglob("*.kt")]
    return changed_tests.robolectric_classes([declaration for path in paths for declaration in
                                              changed_tests.kotlin_tests.parse(path.as_posix(), path.read_text(encoding="utf-8"))])


class Unit:
    """The times of the unit tests, which are read module by module."""
    limit, file = changed_tests.UNIT_SECONDS_LIMIT, "scripts/unit_test_seconds.tsv"

    def __init__(self):
        self.read: dict[str, tuple[Cases, set[str]]] = {}

    def cases_and_count(self, test: str) -> tuple[list[tuple[str, float]], int]:
        module, name = test.split(":", 1)
        if module not in self.read:
            self.read[module] = unit_reports(pathlib.Path(RESULTS[module])), heavy_classes(module)
        cases, heavy = self.read[module]
        return cases.get(name, []), changed_tests.counted_seconds(test, name.split("#")[0] in heavy)


def check(source: Unit, runs: int, entries: list[str]) -> tuple[list[str], list[str]]:
    """The faults and the warnings of a part, each a line of the message and the row to write. A part without a fault passes."""
    slow: dict[str, tuple[int, int]] = {}  # test -> the seconds of all runs and the counted ones
    untimed, total = [], 0.0
    for entry in entries:
        test, _, share = entry.partition("@")
        cases, counted = source.cases_and_count(test)
        if not cases:
            untimed.append(test)
            continue
        spent = sum(seconds for _, seconds in cases)
        total += spent
        # A share holds some of the runs, and the shares together hold all of them. A test that ran alone holds each parameter in each run, also
        # when the runs stopped early.
        seconds = spent * int(share.split("of")[1]) if share else spent / len(cases) * len({case for case, _ in cases}) * runs
        if math.ceil(seconds) > counted:
            slow[test] = math.ceil(seconds), counted
    faults, warnings = [f"There is no time of {', '.join(untimed)}."] if untimed else [], []
    long_part = total > source.limit
    if long_part:
        faults.append(f"The tests of this part took {total:.0f} s, and a part may take {source.limit} s.")
    for test, (seconds, counted) in sorted(slow.items(), key=lambda item: item[1][1] - item[1][0]):
        text = f"{test} took {seconds} s for {runs} runs, and the plan counts {counted} s. Its row for {source.file}:\n{test}\t{seconds}"
        if long_part or (seconds > 8 * counted and seconds - counted > 120):
            faults.append(text)
        elif seconds > 2 * counted and seconds - counted > 30:
            warnings.append(text)
    return faults, warnings


def main(arguments: list[str]) -> int:
    kinds = {"unit": Unit}
    if len(arguments) < 3 or arguments[0] not in kinds or not arguments[1].isdecimal():
        print(__doc__)
        return 2
    faults, warnings = check(kinds[arguments[0]](), int(arguments[1]), arguments[2:])
    for level, messages in (("error", faults), ("warning", warnings)):
        for message in messages:
            # A line break of an annotation is written as %0A.
            print(f"::{level} title=Time of the many runs::" + message.replace("\n", "%0A"))
    # The rows once more, each on a line of its own, to copy them.
    for message in faults + warnings:
        if "\n" in message:
            print(message.split("\n", 1)[1])
    return 1 if faults else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
