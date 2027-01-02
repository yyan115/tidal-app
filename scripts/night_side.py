#!/usr/bin/env python3
"""Chooses the device that lies on its side in a run of the workflow Nightly, the phone in one night and the tablet in the next, and names it in the record of the night.

Usage: scripts/night_side.py choose
  The day (UTC) decides, so two nights one after the other have both. A run by hand can ask for the phone, the tablet or both with the input side (SIDE), such as the night
  before a release for the one that is missing. It writes devices, a JSON list for the matrix of the job, to GITHUB_OUTPUT.
Usage: scripts/night_side.py record
  Names the device whose tests kept their records in this run, and the last run before it that has the records of each device, so that one is not taken for both.
  GITHUB_REPOSITORY, GITHUB_RUN_ID and GH_TOKEN are those of the run.
Both write their text to GITHUB_STEP_SUMMARY.
"""
import datetime
import json
import os
import sys

import nightly_state
from night_start import today

DEVICES = ("phone", "tablet")
PARTS = (1, 2)


def chosen(day: str, asked: str) -> list[str]:
    if asked == "both":
        return list(DEVICES)
    if asked in DEVICES:
        return [asked]
    return [DEVICES[datetime.date.fromisoformat(day).toordinal() % len(DEVICES)]]


def runs(github: nightly_state.GitHub, device: str) -> dict[int, str]:
    """The runs of main that have the record of every part of the device on its side, each with its day."""
    of = []
    for part in PARTS:
        kept = github.items(f"actions/artifacts?name=test-record-on-its-side-{device}-part-{part}&per_page=100", "artifacts")
        of.append({item["workflow_run"]["id"]: item["created_at"][:10] for item in kept if item["workflow_run"]["head_branch"] == "main"})
    return {run: day for run, day in of[0].items() if all(run in other for other in of)}


def record(github: nightly_state.GitHub, repository: str, current: int) -> str:
    of = {device: runs(github, device) for device in DEVICES}
    here = [device for device in DEVICES if current in of[device]]
    lines = [f"On its side in this run: {' and '.join(here) or 'no device'}."]
    for device in DEVICES:
        before = max((run for run in of[device] if run < current), default=None)
        where = f"{of[device][before]}, https://github.com/{repository}/actions/runs/{before}" if before else "in no run whose records are kept"
        lines.append(f"- The {device} before this run: {where}")
    return "\n".join(lines)


def main(arguments: list[str]) -> int:
    if arguments == ["choose"]:
        devices = chosen(today(), os.environ.get("SIDE", ""))
        said, output = f"On its side in this run: {' and '.join(devices)}.", f"devices={json.dumps(devices)}\n"
    elif arguments == ["record"]:
        repository = os.environ["GITHUB_REPOSITORY"]
        said, output = record(nightly_state.GitHub(repository), repository, int(os.environ["GITHUB_RUN_ID"])), ""
    else:
        print("Usage: scripts/night_side.py choose | record", file=sys.stderr)
        return 2
    print(said)
    for variable, text in (("GITHUB_OUTPUT", output), ("GITHUB_STEP_SUMMARY", f"### Device on its side\n\n{said}\n\n")):
        if os.environ.get(variable) and text:
            with open(os.environ[variable], "a", encoding="utf-8") as file:
                file.write(text)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
