#!/usr/bin/env python3
"""Reads the tasks of the workflow Build on request and prints one argument for Gradle on each line.

Usage: scripts/requested_tasks.py "TASKS"
Allowed are the tasks of TASKS, a filter of tests after --tests, and the switches of SWITCHES. Everything else ends the run with a message, such as a property, an init
script or a character that the shell reads. scripts/gradle_calls.py reads TASKS as well, so the libraries of each of them are in the lists of the locked libraries.
"""
import re
import sys

TASKS = {
    "detekt", "detektTest", "detektComposables", "spotlessCheck",
    ":core:testClasses", ":core:test", ":core:lint", ":core:koverXmlReport", ":core:koverVerify", ":core:pitest", ":lint-rules:testClasses", ":lint-rules:test",
    ":app:compileDebugKotlin", ":app:compileDebugUnitTestKotlin", ":app:compileDebugAndroidTestKotlin", ":app:assembleDebug", ":app:assembleDebugAndroidTest", ":app:lintDebug",
    ":app:testDebugUnitTest", ":app:koverXmlReportDebug", ":app:koverVerifyDebug", ":app:pictureTests", ":app:threadChecks",
}
FILTER = re.compile(r"[A-Za-z0-9_.*]+")
SWITCHES = {"--continue", "--rerun", "--rerun-tasks"}


def arguments(text: str) -> list[str]:
    found: list[str] = []
    waits = False
    for word in text.split():
        if waits:
            if not FILTER.fullmatch(word):
                raise ValueError(f"{word!r} is no filter of tests")
            waits = False
        elif word == "--tests":
            if not any(task in TASKS for task in found):
                raise ValueError("--tests needs a task before it")
            waits = True
        elif word not in SWITCHES and word not in TASKS:
            raise ValueError(f"{word!r} is no task that can be requested")
        found.append(word)
    if waits:
        raise ValueError("--tests needs a filter after it")
    if not any(word in TASKS for word in found):
        raise ValueError("no task is given")
    return found


def main() -> int:
    if len(sys.argv) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    try:
        print("\n".join(arguments(sys.argv[1])))
    except ValueError as error:
        print(f"::error::{error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
