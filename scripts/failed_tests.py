#!/usr/bin/env python3
"""Prints each device test that failed with the start of its failure, so that the log of a job names them.

The Android plugin writes the results into files and prints only that there were failing tests.

Usage: scripts/failed_tests.py FOLDER
FOLDER holds the result files of a run, such as app/build/outputs/androidTest-results. The script never fails a run: the run itself did.
"""
import pathlib
import sys
import xml.etree.ElementTree as ET

LINES = 6
# The frames of the app in a violation and in a leak, which the first lines do not show: they are all of Android.
APP = "io.github.yyan115.opentune"
# The checks end every failure that they raise with their own frames, which are not the app.
CHECKS = ("DeviceChecks", "KnownFindings", "StrictChecks", "CheckedTestRunner", "CheckedParametersRunnerFactory", "DeviceTestRunner")
# A failure that the checks of the device tests raise: a violation of StrictMode, or a leak that LeakCanary found.
RULE = ("StrictMode in ", "leakcanary.")
APP_LINES = 60


def failures(folder: pathlib.Path) -> dict[str, str]:
    """The text of the failure of each failed test, by its class and method."""
    found: dict[str, str] = {}
    for path in sorted(folder.rglob("*.xml")):
        try:
            cases = list(ET.parse(path).getroot().iter("testcase"))
        except ET.ParseError:
            continue
        for case in cases:
            for failure in [*case.findall("failure"), *case.findall("error")]:
                # A process that crashed leaves a failure without a text.
                text = (failure.text or failure.get("message") or "").strip() or "no failure text, the app may have crashed"
                found.setdefault(f"{case.get('classname')}#{case.get('name')}", text)
    return found


def app_lines(lines: list[str]) -> list[int]:
    """The positions of the lines that name the app or, in a leak, a reference from one object to the next, and the line before the first.

    A violation of StrictMode is a block of frames that begins with its name, and a failure can hold several. A leak is one block.
    """
    starts = [i for i, line in enumerate(lines) if "StrictMode in " in line] or [0]
    found: list[int] = []
    for begin, end in zip(starts, [*starts[1:], len(lines)]):
        named = [i for i in range(begin + 1, end) if "↓" in lines[i] or (APP in lines[i] and not any(f"{APP}.{name}" in lines[i] for name in CHECKS))]
        if named:
            found += [named[0] - 1, *named[:APP_LINES]]
    return found


def shown(text: str) -> list[int]:
    """The positions of the lines of a failure that the log prints after its first line."""
    lines = text.splitlines()
    numbers = {*range(1, LINES), *(app_lines(lines) if any(rule in text for rule in RULE) else [])}
    return sorted(number for number in numbers if number < len(lines))


def main(arguments: list[str]) -> int:
    if len(arguments) != 1:
        print("Usage: scripts/failed_tests.py FOLDER", file=sys.stderr)
        return 2
    for name, text in failures(pathlib.Path(arguments[0])).items():
        short = name.removeprefix("io.github.yyan115.opentune.")
        lines = text.splitlines()
        print(f"::error title=Failed device test::{short}: {lines[0][:300]}")
        previous = 0
        for number in shown(text):
            if number > previous + 1:
                print("    ...")
            print(f"    {lines[number].strip()[:300]}")
            previous = number
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
