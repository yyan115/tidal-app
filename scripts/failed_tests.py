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


def main(arguments: list[str]) -> int:
    if len(arguments) != 1:
        print("Usage: scripts/failed_tests.py FOLDER", file=sys.stderr)
        return 2
    for name, text in failures(pathlib.Path(arguments[0])).items():
        short = name.removeprefix("io.github.yyan115.opentune.")
        lines = text.splitlines()
        print(f"::error title=Failed device test::{short}: {lines[0][:300]}")
        print("\n".join(f"    {line.strip()[:300]}" for i, line in enumerate(lines) if i and (i < LINES or "io.github.yyan115.opentune." in line or "↓" in line)))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
