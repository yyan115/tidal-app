#!/usr/bin/env python3
"""Decides the result of the job "New tests, many runs" from the results of the jobs that it waits for.

The parts of the many runs are jobs that exist only when the pull request adds or changes tests of their kind, and GitHub counts a job that was
skipped as passed. So this job always runs, and it fails unless every part that had to run passed. The ruleset waits for this job and not for the
parts, so that the number of the parts can change from one pull request to the next.

Usage: scripts/new_tests_result.py LIST UNIT DEVICE ONCE UNIT_COUNT DEVICE_COUNT ONCE_COUNT [NEW_TESTS]
LIST, UNIT, DEVICE and ONCE are the results of the jobs (success, failure, cancelled or skipped). ONCE is the job that runs the device tests once on the
other Android versions. UNIT_COUNT and DEVICE_COUNT are the numbers of tests that the list gave, and ONCE_COUNT is the number of the jobs of ONCE. A count
that is no number, such as the empty text of a list that did not run, fails the job. NEW_TESTS is skip in a pull request that left the
runs to the top of its stack, and on main when the pull requests ran the tests (scripts/stack_run.py). It may be empty.
"""
import sys


def decide(listing: str, unit: str, device: str, once: str, unit_count: str, device_count: str, once_count: str, new_tests: str = "") -> tuple[bool, str]:
    if listing != "success":
        return False, f"The tests that are new or changed could not be listed: the job that lists them ended with {listing}."
    if new_tests == "skip":
        return True, ("No test ran here. The new and changed tests of a pull request run at the top of its stack, and the check 'New tests, many runs' comes from there. "
                      "After a push to main, the pull requests ran them.")
    if not (unit_count.isdigit() and device_count.isdigit() and once_count.isdigit()):
        return False, (f"The list gave no number of tests (unit tests: '{unit_count}', device tests: '{device_count}', "
                       f"jobs on the other Android versions: '{once_count}').")
    problems = []
    for kind, result, count in (("unit tests", unit, int(unit_count)), ("device tests", device, int(device_count))):
        if count and result != "success":
            problems.append(f"The runs of {count} {kind} ended with {result}, and every part has to pass.")
    if int(once_count) and once != "success":
        problems.append(f"The runs on the other Android versions, {once_count} jobs, ended with {once}, and every job has to pass.")
    if problems:
        return False, "\n".join(problems)
    if not int(unit_count) and not int(device_count):
        return True, "No test was added or changed, so no test ran again."
    others = " The device tests also ran once on each of the other Android versions." if int(once_count) else ""
    return True, f"{unit_count} unit tests and {device_count} device tests ran many times, and every run passed.{others}"


def main(arguments: list[str]) -> int:
    if len(arguments) not in (7, 8):
        print("Usage: scripts/new_tests_result.py LIST UNIT DEVICE ONCE UNIT_COUNT DEVICE_COUNT ONCE_COUNT [NEW_TESTS]", file=sys.stderr)
        return 2
    passed, text = decide(*arguments)
    # Each line is an error of its own, so that the checks of the pull request show every part that failed.
    print(text if passed else "\n".join(f"::error::{line}" for line in text.splitlines()))
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
