#!/usr/bin/env python3
"""Writes the result of every test of a job as one small JSON file, which the nightly run keeps for 90 days (see scripts/flaky_record.py).

Usage: scripts/record_tests.py OUTPUT FOLDER... [--kind device|unit] [--android VERSION] [--screen SIZE@DENSITY] [--job NAME]
The FOLDERs hold the result files of the tests, as Gradle writes them for the unit tests (core/build/test-results) and as the Android plugin writes
them for the device tests (the folder shard-results). The run, the attempt, the commit and the seed come from GITHUB_RUN_ID, GITHUB_RUN_ATTEMPT,
GITHUB_SHA and SEED. The file holds, for each test by its class and method, the result (passed, failed or skipped), the seconds, and the start of the
failure of a test that failed:
    {"format": 1, "run": "7", "attempt": 1, "sha": "...", "job": "Android 29, phone", "kind": "device", "android": "29", "screen": "1080x2400@420",
     "seed": "7", "tests": {"io.github.A#one": ["passed", 1.2], "io.github.A#two": ["failed", 0.4, "java.lang.AssertionError: ..."]}}
A job that ended before its tests gives a file without tests and with the key "error", so that the missing results show. The script never fails a job.
"""
import argparse
import json
import os
import pathlib
import sys
import xml.etree.ElementTree as ET

# A test that ran more than once keeps the result that tells most: it failed, or else it passed, or else it was skipped.
ORDER = {"skipped": 0, "passed": 1, "failed": 2}


def read(folders: list[pathlib.Path]) -> dict[str, list]:
    """The result of each test of the result files. A test that ran more than once keeps its worst result and its longest time."""
    tests: dict[str, list] = {}
    for folder in folders:
        for path in sorted(folder.rglob("*.xml")):
            try:
                cases = list(ET.parse(path).getroot().iter("testcase"))
            except ET.ParseError:
                continue
            for case in cases:
                failure = next(iter([*case.findall("failure"), *case.findall("error")]), None)
                status = "failed" if failure is not None else "skipped" if case.find("skipped") is not None else "passed"
                entry = [status, round(float(case.get("time") or 0), 3)]
                if failure is not None:
                    text = (failure.get("message") or failure.text or "").strip().splitlines()
                    entry.append((text[0] if text else "no failure text, the app may have crashed")[:200])
                name = f"{case.get('classname')}#{case.get('name')}"
                old = tests.get(name)
                if old is None or ORDER[status] > ORDER[old[0]]:
                    tests[name] = [*entry[:1], max(entry[1], old[1] if old else 0), *entry[2:]]
                else:
                    old[1] = max(old[1], entry[1])
    return dict(sorted(tests.items()))


def record(folders: list[pathlib.Path], options: argparse.Namespace, environment: dict[str, str]) -> dict:
    tests = read(folders)
    found = {"format": 1, "run": environment.get("GITHUB_RUN_ID", ""), "attempt": int(environment.get("GITHUB_RUN_ATTEMPT") or 1),
             "sha": environment.get("GITHUB_SHA", ""), "job": options.job, "kind": options.kind, "android": options.android or None,
             "screen": options.screen or None, "seed": environment.get("SEED") or None, "tests": tests}
    if not tests:
        found["error"] = "No result file of a test was found, so the job ended before its tests or without them."
    return found


def main(arguments: list[str]) -> int:
    parser = argparse.ArgumentParser(description="Writes the result of every test of a job as a JSON file.")
    parser.add_argument("output")
    parser.add_argument("folders", nargs="+")
    parser.add_argument("--kind", choices=["device", "unit"], default="device")
    parser.add_argument("--android", default="")
    parser.add_argument("--screen", default="")
    parser.add_argument("--job", default="")
    options = parser.parse_args(arguments)
    found = record([pathlib.Path(folder) for folder in options.folders], options, dict(os.environ))
    target = pathlib.Path(options.output)
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(json.dumps(found, separators=(",", ":")), encoding="utf-8")
    counts = {status: sum(1 for entry in found["tests"].values() if entry[0] == status) for status in ORDER}
    print(f"Wrote the result of {len(found['tests'])} tests to {target}: {counts['passed']} passed, {counts['failed']} failed, {counts['skipped']} skipped.")
    if "error" in found:
        print(f"::warning::{found['error']}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
