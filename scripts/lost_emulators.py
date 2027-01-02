#!/usr/bin/env python3
"""Keeps the record of the emulators that the jobs lost during their device tests, and counts over many runs which test ran when that happened.

An emulator can stop answering in the middle of the tests, or the connection between adb and the device can break. No test has failed then, so the job starts the emulator
again once and runs the tests that have no result yet (scripts/run_tests_with_adb.py). Each loss is an entry of build-log/lost-emulators.json: the test that ran, the
results from before the loss, what adb said, and whether the device came back. A job with a loss keeps this file as an artifact of its own, whose name starts with
"lost-emulator-" (.github/actions/run-on-emulator). A test that is often the one that ran may be the reason, and the table of this script shows it.

Usage: scripts/lost_emulators.py [FOLDER]
       scripts/lost_emulators.py --add WHAT
With --add the script writes down a loss during WHAT, a check of a job that is no test.
Without a FOLDER the script reads every record that GitHub still has, which is 90 days of runs, with the gh tool. With a FOLDER it reads the record files under it and asks
GitHub for nothing. The table goes to the output and to GITHUB_STEP_SUMMARY when it is set.
"""
import collections
import concurrent.futures
import datetime
import io
import json
import os
import pathlib
import sys
import zipfile

import ask_again

LOG = pathlib.Path("build-log/lost-emulators.json")
# The jobs with an emulator, by their keys in the workflows, and the largest number of jobs that each one starts. GitHub finds an artifact in all runs by its whole name,
# which ends with the key and the number of the job. That takes one question for each name, and not one for each of a thousand runs.
JOBS = {"device": 90, "device-on-its-side": 4, "screens-compared": 1, "large-queues": 4, "long-play": 2, "monkey": 2, "monkey-fake-tidal": 2, "release-app": 4}
PACKAGE = "io.github.yyan115.opentune."


def read(path: pathlib.Path = LOG) -> list[dict]:
    """The losses of a job, the first one first."""
    return json.loads(path.read_text(encoding="utf-8")) if path.exists() else []


def add(entry: dict, path: pathlib.Path = LOG) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps([*read(path), entry], indent=1), encoding="utf-8")


def entry(test: str | None, announced: int | None = None, words: str = "", back: tuple[float, float] | None = None, arguments: list[str] = [], results: list[dict] = []) -> dict:
    """The record of one loss in the job that runs now."""
    return {
        "run": os.environ.get("GITHUB_RUN_ID", ""), "attempt": os.environ.get("GITHUB_RUN_ATTEMPT", ""), "android": os.environ.get("API", ""),
        "start": os.environ.get("EMULATOR_ATTEMPT", ""), "at": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"), "test": test,
        "announced": announced, "adb": words, "back_after": back[0] if back else None, "uptime": back[1] if back else None, "arguments": arguments,
        "results": results}


def gh(path: str) -> bytes:
    done = ask_again.ask(["gh", "api", f"repos/{os.environ['GITHUB_REPOSITORY']}/actions/{path}"], text=False)
    if done.returncode:
        raise SystemExit(f"::error::gh api {path} failed: {(done.stderr or done.stdout).decode(errors='replace').strip()}")
    return done.stdout


def download() -> list[dict]:
    """The losses of all records that GitHub has."""
    def fetch(name: str) -> list[dict]:
        found = [artifact for artifact in json.loads(gh(f"artifacts?per_page=100&name={name}"))["artifacts"] if not artifact["expired"]]
        files = [zipfile.ZipFile(io.BytesIO(gh(f"artifacts/{artifact['id']}/zip"))) for artifact in found]
        return [loss for file in files for loss in json.loads(file.read(LOG.name))]

    with concurrent.futures.ThreadPoolExecutor(8) as pool:
        return [loss for losses in pool.map(fetch, (f"lost-emulator-{job}-{number}" for job, count in JOBS.items() for number in range(count))) for loss in losses]


def render(losses: list[dict]) -> str:
    """The table of the tests that ran when an emulator was lost, the most frequent one first."""
    head = f"{len(losses)} lost {'emulator' if len(losses) == 1 else 'emulators'} in the runs whose records are kept."
    if not losses:
        return head + "\n"
    by_test: dict[str, list[dict]] = collections.defaultdict(list)
    for loss in losses:
        by_test[loss["test"] or ""].append(loss)
    lines = [head, "", "| Test that ran | Lost emulators | Android | Came back | Runs |", "| --- | ---: | --- | ---: | --- |"]
    for test, found in sorted(by_test.items(), key=lambda item: (-len(item[1]), item[0])):
        versions = ", ".join(sorted({str(loss["android"]) for loss in found}))
        back = sum(1 for loss in found if loss["back_after"] is not None)
        lines.append(f"| {test.removeprefix(PACKAGE) or 'none, before or between the tests'} | {len(found)} | {versions} | {back} | {', '.join(sorted({str(loss['run']) for loss in found}))} |")
    return "\n".join(lines) + "\n"


def main(arguments: list[str]) -> int:
    if arguments[:1] == ["--add"] and len(arguments) == 2:
        add(entry(arguments[1]))
        return 0
    if len(arguments) > 1 or arguments and arguments[0].startswith("-"):
        print("Usage: scripts/lost_emulators.py [FOLDER], or scripts/lost_emulators.py --add WHAT", file=sys.stderr)
        return 2
    losses = [loss for path in sorted(pathlib.Path(arguments[0]).rglob(LOG.name)) for loss in read(path)] if arguments else download()
    text = render(losses)
    print(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
            summary.write(f"### Lost emulators\n\n{text}\n")
    for test, count in collections.Counter(loss["test"] for loss in losses if loss["test"]).items():
        if count > 1:
            print(f"::warning title=Lost emulators::{test.removeprefix(PACKAGE)} ran when {count} emulators were lost. Find out what it does to the emulator.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
