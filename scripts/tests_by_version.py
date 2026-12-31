#!/usr/bin/env python3
"""Names the Android versions on which a new or changed device test never ran.

scripts/changed_tests.py plans each new or changed device test ten times on one Android version and once on every other one, and writes the jobs to a plan.
Each of these jobs notes the tests that it was asked to run and that have no passed result, because an assumption skipped them or because there is no result
at all. The job that the ruleset waits for puts the notes together with the plan, after every job has passed.
- A test that ran in one of the jobs of a version ran on that version.
- A test that no job of a version was asked to run is kept off it by its @SdkSuppress. It is named and fails nothing.
- A test that every job of a version skipped is named and fails nothing.
- A test without any result in a job that passed fails the run, because its runs were lost without a failure.

Usage: scripts/tests_by_version.py note API TEST...   in a device job, after its runs. A TEST is as the parts name it, package.Class#method, with @SHARE
                                                      of SHARES when the test is shared.
       scripts/tests_by_version.py judge FOLDER       in the last job, on a folder that holds the plan and the notes of the jobs
note reads the results in shard-results and writes ran/ran.tsv, only when there is something to note.
"""
import collections
import json
import os
import pathlib
import sys
import xml.etree.ElementTree as ET

RESULTS = pathlib.Path("shard-results")
NOTES = pathlib.Path("ran/ran.tsv")
PLAN = "new-tests-plan.json"
PACKAGE = "io.github.yyan115.opentune."
SKIPPED, LOST, SUPPRESSED = "skipped by an assumption", "no result", "@SdkSuppress"


def outcomes(folder: pathlib.Path) -> dict[str, set[str]]:
    """The outcomes of each test in the results of a folder. A parameterized method has one for all of its parameters."""
    found: dict[str, set[str]] = collections.defaultdict(set)
    for path in sorted(folder.rglob("*.xml")):
        for case in ET.parse(path).getroot().iter("testcase"):
            kind = "failed" if case.find("failure") is not None else "skipped" if case.find("skipped") is not None else "passed"
            found[f"{case.get('classname')}#{case.get('name', '').split('[')[0]}"].add(kind)
    return found


def note(api: str, asked: list[str], found: dict[str, set[str]]) -> list[str]:
    """A row for each asked test that neither passed nor failed here."""
    rows = []
    for test in sorted({entry.partition("@")[0] for entry in asked}):
        of = found.get(test, set())
        if not of & {"passed", "failed"}:
            rows.append(f"{api}\t{test}\t{SKIPPED if of else LOST}")
    return rows


def never_ran(plan: dict, notes: list[str]) -> dict[str, dict[str, str]]:
    """The versions on which a test never ran, with the reason, for each test that has such a version."""
    asked = collections.Counter((job["api"], name) for job in plan["jobs"] for name in {entry.partition("@")[0] for entry in job["tests"]})
    noted: dict[tuple[str, str], list[str]] = collections.defaultdict(list)
    for row in notes:
        api, test, reason = row.split("\t")
        noted[(api, test)].append(reason)
    found: dict[str, dict[str, str]] = {}
    for test in plan["tests"]:
        for api in plan["versions"]:
            jobs, without = asked[(api, test)], noted.get((api, test), [])
            reason = SUPPRESSED if not jobs else (LOST if LOST in without else SKIPPED) if len(without) >= jobs else None
            if reason:
                found.setdefault(test, {})[api] = reason
    return found


def summary(plan: dict, never: dict[str, dict[str, str]]) -> str:
    """The text for the page of the run."""
    versions = ", ".join(plan["versions"])
    lines = [] if len(plan["versions"]) > 1 else [f"The run was asked for Android {versions} only."]
    if not never:
        return "\n".join([*lines, f"Every one of the {len(plan['tests'])} new or changed device tests ran on Android {versions}."]) + "\n"
    lines += [f"The run covered Android {versions}. {len(never)} of the {len(plan['tests'])} new or changed device tests never ran on some of these versions.",
              "", "| Test | Never ran on | Reason |", "| --- | --- | --- |"]
    for test, reasons in sorted(never.items()):
        for reason in sorted(set(reasons.values())):
            on = ", ".join(api for api, of in reasons.items() if of == reason)
            lines.append(f"| {test.removeprefix(PACKAGE)} | {on} | {reason} |")
    return "\n".join(lines) + "\n"


def judge(folder: pathlib.Path) -> int:
    plans = sorted(folder.rglob(PLAN))
    if len(plans) != 1:
        print(f"::error::{folder} holds {len(plans)} files {PLAN}, and one is needed.")
        return 1
    plan = json.loads(plans[0].read_text(encoding="utf-8"))
    never = never_ran(plan, [row for path in sorted(folder.rglob(NOTES.name)) for row in path.read_text(encoding="utf-8").splitlines() if row])
    text = summary(plan, never)
    print(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as page:
            page.write("### Android versions of the new and changed device tests\n\n" + text + "\n")
    lost = [(test, api) for test, reasons in sorted(never.items()) for api, reason in reasons.items() if reason == LOST]
    for test, api in lost:
        print(f"::error::{test.removeprefix(PACKAGE)} has no result on Android {api}, although a job there was to run it.")
    return 1 if lost else 0


def main(arguments: list[str]) -> int:
    if len(arguments) > 2 and arguments[0] == "note":
        rows = note(arguments[1], arguments[2:], outcomes(RESULTS))
        if rows:
            NOTES.parent.mkdir(exist_ok=True)
            NOTES.write_text("\n".join(rows) + "\n", encoding="utf-8")
            print("\n".join(rows))
        return 0
    if len(arguments) == 2 and arguments[0] == "judge":
        return judge(pathlib.Path(arguments[1]))
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
