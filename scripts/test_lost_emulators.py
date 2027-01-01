import json
import os
import pathlib
import stat
import subprocess
import sys
import tempfile
import unittest

import yaml

FOLDER = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(FOLDER))
import lost_emulators  # noqa: E402

SCRIPT = FOLDER / "lost_emulators.py"
SMALL, HOME = "io.github.yyan115.opentune.SmallScreenTest#one", "io.github.yyan115.opentune.HomeTest#two"

# Stands in for the gh tool. Each folder of GH_RECORDS is an artifact, by its name and its number.
FAKE_GH = """#!/usr/bin/env python3
import io, json, os, pathlib, sys, zipfile
address = sys.argv[2]
with open(os.environ["GH_CALLS"], "a") as calls:
    calls.write(address + "\\n")
if os.environ.get("GH_BROKEN"):
    sys.exit("HTTP 502")
records = pathlib.Path(os.environ["GH_RECORDS"])
if "name=" in address:
    found = [{"id": int(path.name), "expired": path.name == "9"} for path in sorted((records / address.split("name=")[1]).glob("*"))]
    print(json.dumps({"artifacts": found}))
else:
    file = io.BytesIO()
    with zipfile.ZipFile(file, "w") as packed:
        packed.write(next(records.glob(f"*/{address.split('/')[-2]}/lost-emulators.json")), "lost-emulators.json")
    sys.stdout.buffer.write(file.getvalue())
"""


def loss(test: str | None, run: str, android: str = "36", back: float | None = None) -> dict:
    return {"run": run, "android": android, "test": test, "back_after": back}


class LostEmulators(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = pathlib.Path(folder.name)

    def write(self, artifact: str, *losses: dict) -> None:
        for one in losses:
            lost_emulators.add(one, self.folder / "records" / artifact / "lost-emulators.json")

    def run_script(self, *arguments: str, **env: str) -> tuple[subprocess.CompletedProcess, list[str], str]:
        gh = self.folder / "bin" / "gh"
        gh.parent.mkdir()
        gh.write_text(FAKE_GH, encoding="utf-8")
        gh.chmod(gh.stat().st_mode | stat.S_IEXEC)
        calls, summary = self.folder / "calls", self.folder / "summary.md"
        done = subprocess.run([sys.executable, str(SCRIPT), *arguments], capture_output=True, text=True, env={
            **os.environ, "PATH": f"{gh.parent}:{os.environ['PATH']}", "GH_RECORDS": str(self.folder / "records"), "GH_CALLS": str(calls),
            "GITHUB_REPOSITORY": "owner/app", "GITHUB_STEP_SUMMARY": str(summary), "ASK_AGAIN_PAUSE": "0", **env})
        return done, calls.read_text().splitlines() if calls.exists() else [], summary.read_text() if summary.exists() else ""

    def test_the_test_that_ran_most_often_when_an_emulator_was_lost_comes_first_and_is_a_warning(self):
        self.write("lost-emulator-device-31/1", loss(HOME, "100"), loss(SMALL, "100", back=0.6))
        self.write("lost-emulator-device-31/2", loss(SMALL, "200", "33"))
        self.write("lost-emulator-large-queues-3/3", loss(None, "300", "29"))
        done, calls, summary = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        rows = [line for line in done.stdout.splitlines() if line.startswith("| ")][2:]
        self.assertEqual(["| SmallScreenTest#one | 2 | 33, 36 | 1 | 100, 200 |", "| none, before or between the tests | 1 | 29 | 0 | 300 |",
                          "| HomeTest#two | 1 | 36 | 0 | 100 |"], rows)
        self.assertIn("4 lost emulators in the runs", summary)
        self.assertEqual(1, done.stdout.count("::warning"))
        self.assertIn("::warning title=Lost emulators::SmallScreenTest#one ran when 2 emulators were lost.", done.stdout)
        # One question for each name of a record, and one for each record.
        self.assertEqual(sum(lost_emulators.JOBS.values()) + 3, len(calls))
        self.assertIn("repos/owner/app/actions/artifacts?per_page=100&name=lost-emulator-device-0", calls)

    def test_a_record_that_has_expired_is_left_out(self):
        self.write("lost-emulator-device-0/9", loss(HOME, "100"))
        done, _, _ = self.run_script()
        self.assertIn("0 lost emulators", done.stdout)

    def test_an_answer_of_github_that_is_an_error_fails_the_script(self):
        done, _, _ = self.run_script(GH_BROKEN="1")
        self.assertEqual(1, done.returncode)
        self.assertIn("HTTP 502", done.stdout + done.stderr)

    def test_the_records_of_a_folder_are_read_without_github(self):
        self.write("a", loss(HOME, "100"))
        done, calls, _ = self.run_script(str(self.folder / "records"))
        self.assertEqual([], calls)
        self.assertIn("1 lost emulator in", done.stdout)
        self.assertIn("| HomeTest#two | 1 | 36 | 0 | 100 |", done.stdout)

    def test_wrong_arguments_are_refused(self):
        self.assertEqual(2, self.run_script("--runs")[0].returncode)

    def test_the_nightly_run_prints_the_table(self):
        job = yaml.safe_load((FOLDER.parent / ".github/workflows/nightly.yml").read_text(encoding="utf-8"))["jobs"]["flaky-tests"]
        step = next(step for step in job["steps"] if "lost_emulators.py" in step.get("run", ""))
        self.assertEqual("always()", step["if"])
        self.assertIn("GH_TOKEN", step["env"])
        self.assertEqual("read", job["permissions"]["actions"])


if __name__ == "__main__":
    unittest.main()
