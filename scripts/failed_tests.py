#!/usr/bin/env python3
"""Prints each test that failed with the start of its failure, so that the log of a job names them.

The Android plugin writes the results into files and prints only that there were failing tests.

Usage: scripts/failed_tests.py FOLDER [TITLE]
FOLDER holds the result files of a run, such as app/build/outputs/androidTest-results. TITLE is the title of the error that the log shows, "Failed
device test" when it is left out. The script never fails a run: the run itself did.
"""
import pathlib
import re
import sys
import xml.etree.ElementTree as ET

LINES = 6
WIDTH = 300
END = 3


def with_the_end(text: str) -> str:
    """The text of a failure whose message fits, or the start of a long message, its end and the lines of the app under it.

    A test that puts the log of the app into its message has the cause at the end, and the log of the job shows only the first lines of a failure,
    each up to its width."""
    lines = text.splitlines()
    calls = next((number for number, line in enumerate(lines) if re.match(r"\s*at \S+\(", line)), len(lines))
    message = " ".join(line.strip() for line in lines[:calls])
    if len(message) <= WIDTH or calls <= LINES and all(len(line) <= WIDTH for line in lines[:calls]):
        return text
    end = message[WIDTH:][-END * WIDTH:]
    left = len(message) - WIDTH - len(end)
    parts = [end[start:start + WIDTH] for start in range(0, len(end), WIDTH)]
    app = [line for line in lines[calls:] if "io.github.yyan115.opentune" in line]
    return "\n".join([message[:WIDTH], *([f"... {left} characters left out ..."] if left else []), *parts, *(app or lines[calls:])])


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
                found.setdefault(f"{case.get('classname')}#{case.get('name')}", with_the_end(text))
    return found


def main(arguments: list[str]) -> int:
    if len(arguments) not in (1, 2):
        print("Usage: scripts/failed_tests.py FOLDER [TITLE]", file=sys.stderr)
        return 2
    title = arguments[1] if len(arguments) == 2 else "Failed device test"
    for name, text in failures(pathlib.Path(arguments[0])).items():
        short = name.removeprefix("io.github.yyan115.opentune.")
        lines = text.splitlines()
        print(f"::error title={title}::{short}: {lines[0][:300]}")
        print("\n".join(f"    {line.strip()[:300]}" for line in lines[1:LINES]))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
