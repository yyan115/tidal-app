"""The record of the emulators that a job lost during its device tests.

An emulator can stop answering in the middle of the tests, or the connection between adb and the device can break. No test has failed then, so the job starts the emulator
again once and runs the tests that have no result yet (scripts/run_tests_with_adb.py). Each loss is an entry of build-log/lost-emulators.json: the test that ran, the
results from before the loss, what adb said, and whether the device came back. A job with a loss keeps this file as an artifact of its own, whose name starts with
"lost-emulator-" (.github/actions/run-on-emulator).
"""
import json
import pathlib

LOG = pathlib.Path("build-log/lost-emulators.json")


def read(path: pathlib.Path = LOG) -> list[dict]:
    """The losses of a job, the first one first."""
    return json.loads(path.read_text(encoding="utf-8")) if path.exists() else []


def add(entry: dict, path: pathlib.Path = LOG) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps([*read(path), entry], indent=1), encoding="utf-8")
