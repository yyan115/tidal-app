#!/usr/bin/env python3
"""Prints the crashes of the app that Android wrote down, with their stacks, so that the log of a job names the cause of a crashed test run.

A run of the device tests whose process crashed ends with "Instrumentation run failed due to Process crashed" and names one test and no cause. Android
keeps the crashes of every process in a buffer of its log. The script reads that buffer and prints the crashes of the processes of the app and leaves
out those of the other apps of the emulator image. A crash of Java or Kotlin code is written by the process itself. A crash of native code is
written by another process, which names the crashed one.

Usage: adb logcat -b crash -d -v threadtime | scripts/device_crashes.py
The script never fails a run: the run itself did.
"""
import re
import sys

APP = "io.github.yyan115.opentune"
# The date, the time, the process, the thread, the level and the text of a line in the format threadtime.
LINE = re.compile(r"^(\d\d-\d\d \d\d:\d\d:\d\d)\.\d+ +(\d+) +\d+ [A-Z] (.*)$")
START = re.compile(r"FATAL EXCEPTION|\*\*\* \*\*\* \*\*\*")
OF_THE_APP = re.compile(rf"Process: {re.escape(APP)}|>>> {re.escape(APP)}")
# A stack in Compose is long, and the cause at its end is what tells most.
LINES = 160


def crashes(text: str) -> list[list[str]]:
    """The lines of each crash of the app, in the order in which they were written. The lines of two processes can alternate."""
    found: list[list[str]] = []
    open_of: dict[str, list[str]] = {}
    for line in text.splitlines():
        match = LINE.match(line)
        if not match:
            continue
        time, process, words = match.groups()
        if START.search(words) or process not in open_of:
            open_of[process] = []
            found.append(open_of[process])
        open_of[process].append(f"{time} {words}")
    return [lines for lines in found if any(OF_THE_APP.search(line) for line in lines)]


def main() -> int:
    for number, lines in enumerate(crashes(sys.stdin.read()), 1):
        print(f"::group::Crash {number} of the app that Android wrote down")
        print("\n".join(line[:400] for line in lines[:LINES]))
        if len(lines) > LINES:
            print(f"({len(lines) - LINES} more lines)")
        print("::endgroup::")
    return 0


if __name__ == "__main__":
    sys.exit(main())
