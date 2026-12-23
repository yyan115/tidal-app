#!/usr/bin/env python3
"""Splits the device tests of each Android version into parts of about the same running time.

The checks of a pull request run the device tests of each Android version in parts, each part in its own job, at the same time. The slowest part
sets the time of the check. This script reads the test times of an earlier check run and writes, for each Android version, the part of each test.
It places the longest tests first, each in the part with the least time so far.

The file it writes, app/src/androidTest/assets/device-test-parts.json, is read on the device by DeviceTestParts. A test that the file does not name,
such as a new one, goes to a part by a checksum of its name, so every test belongs to exactly one part.

To refresh the file after the tests have changed, from one or more check runs:
    gh run download RUN_ID -p 'android-*-results' -D /tmp/results/RUN_ID
    scripts/split_device_tests.py 6 /tmp/results "Check runs RUN_ID" > app/src/androidTest/assets/device-test-parts.json

Usage: scripts/split_device_tests.py PARTS FOLDER [RUN_NAME]
FOLDER holds the result folders of the device jobs as GitHub names them, such as android-36-part-2-results, directly or one level down.
"""
import json
import pathlib
import re
import sys
import xml.etree.ElementTree as ET

# What two parts of each version run after their tests, by the number of the part: the script and the seconds that it takes.
OTHER_WORK = {1: ("scripts/check_outside_events.sh", 12.0), 5: ("scripts/check_first_press.sh", 62.0)}

FOLDER_NAME = re.compile(r"^android-(\d+(?:\.\d+)?)-part-\d+-results$")


def version_of(path: pathlib.Path, root: pathlib.Path) -> str | None:
    """The Android version of a result file, from the name of the folder of its job."""
    for part in path.relative_to(root).parts:
        found = FOLDER_NAME.match(part)
        if found:
            return found.group(1)
    return None


def read_times(root: pathlib.Path) -> dict[str, dict[str, float]]:
    """The time of each test in seconds, by Android version. A test that ran in several result files, such as in the runs of two check runs, takes
    the mean of its times, because the runners of GitHub are not equally fast."""
    found: dict[str, dict[str, list[float]]] = {}
    for path in sorted(root.rglob("*.xml")):
        version = version_of(path, root)
        if version is None:
            continue
        try:
            tree = ET.parse(path)
        except ET.ParseError:
            continue
        for case in tree.getroot().iter("testcase"):
            name = f"{case.get('classname')}#{case.get('name')}"
            found.setdefault(version, {}).setdefault(name, []).append(float(case.get("time") or 0))
    return {version: {name: sum(values) / len(values) for name, values in tests.items()} for version, tests in found.items()}


def split(tests: dict[str, float], parts: int, other: dict[int, float] | None = None) -> tuple[dict[str, int], list[float]]:
    """The part of each test, numbered from 1, and the time of each part. A part has the other work that [other] gives it in seconds. Equal times are
    ordered by name, so the result is always the same."""
    totals = [(other or {}).get(number, 0.0) for number in range(1, parts + 1)]
    chosen: dict[str, int] = {}
    for name, seconds in sorted(tests.items(), key=lambda item: (-item[1], item[0])):
        index = min(range(parts), key=lambda number: (totals[number], number))
        totals[index] += seconds
        chosen[name] = index + 1
    return dict(sorted(chosen.items())), totals


def main(arguments: list[str]) -> int:
    if len(arguments) not in (2, 3) or not arguments[0].isdigit() or int(arguments[0]) < 1:
        print(__doc__.strip().splitlines()[-2], file=sys.stderr)
        return 2
    parts = int(arguments[0])
    root = pathlib.Path(arguments[1])
    times = read_times(root)
    if not times:
        print(f"No test results of a device job were found in {root}.", file=sys.stderr)
        return 1
    result = {"parts": parts, "source": arguments[2] if len(arguments) == 3 else str(root), "seconds": {}, "versions": {}}
    for version in sorted(times, key=lambda text: float(text)):
        chosen, totals = split(times[version], parts, {part: seconds for part, (_, seconds) in OTHER_WORK.items()})
        result["versions"][version] = chosen
        result["seconds"][version] = [round(total) for total in totals]
        print(f"Android {version}: {len(chosen)} tests, parts of " + ", ".join(f"{round(total)} s" for total in totals), file=sys.stderr)
    print(json.dumps(result, indent=1, sort_keys=True))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
