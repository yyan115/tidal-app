import json
import os
import pathlib
import shutil
import stat
import subprocess
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "coverage_of_the_app_tests.py"
sys.path.insert(0, str(SCRIPT.parent))
import check_job_times  # noqa: E402

# A stand-in for the gh tool. PLAN gives the answers to the questions in turn: the states of the three jobs, whether the artifact of each part is there, and how
# each download goes. The last answer repeats.
FAKE_GH = """#!/usr/bin/env python3
import json, os, pathlib, sys
state = pathlib.Path(os.environ["FAKE_GH_STATE"])
args = sys.argv[1:]
plan = json.loads((state / "plan.json").read_text())
counts = json.loads((state / "counts.json").read_text()) if (state / "counts.json").exists() else {}

def next_step(key, default):
    n = counts.get(key, 0)
    counts[key] = n + 1
    (state / "counts.json").write_text(json.dumps(counts))
    steps = plan.get(key, [default])
    return steps[min(n, len(steps) - 1)]

if args[0] == "api" and "/attempts/" in args[1]:
    step = next_step("jobs", "running")
    if step == "refused":
        sys.exit(1)
    named = "queued" if step.startswith("queued") else "completed"
    for part in (1, 2, 3):
        print(f"{named if str(part) in step else 'in_progress'} Checks / Unit tests, part {part} of 4")
    print("in_progress Unit tests, part 4 of 4")
elif args[0] == "api":
    part = args[-1].rsplit("-", 1)[1]
    found = [{"id": 7, "expired": False}] if next_step("artifact" + part, "found") == "found" else []
    sys.stdout.write("HTTP/2.0 200 OK\\r\\n\\r\\n" + json.dumps({"total_count": len(found), "artifacts": found}))
elif args[:2] == ["run", "download"]:
    part = args[args.index("--name") + 1].rsplit("-", 1)[1]
    if next_step("download" + part, "ok") != "ok":
        sys.stderr.write("HTTP 500: server error\\n")
        sys.exit(1)
    folder = pathlib.Path(args[args.index("--dir") + 1])
    (folder / "testDebugUnitTest.ic").write_text("coverage " + part)
else:
    sys.exit(3)
"""


class CoverageOfTheAppTests(unittest.TestCase):
    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        gh = self.folder / "bin" / "gh"
        gh.parent.mkdir()
        gh.write_text(FAKE_GH, encoding="utf-8")
        gh.chmod(gh.stat().st_mode | stat.S_IXUSR)

    def take(self, plan: dict, wait: str = "5") -> subprocess.CompletedProcess:
        (self.folder / "plan.json").write_text(json.dumps(plan), encoding="utf-8")
        (self.folder / "counts.json").unlink(missing_ok=True)
        values = {**os.environ, "PATH": f"{self.folder / 'bin'}{os.pathsep}{os.environ['PATH']}", "FAKE_GH_STATE": str(self.folder), "GITHUB_REPOSITORY": "o/r",
                  "GITHUB_RUN_ID": "1", "GITHUB_RUN_ATTEMPT": "2", "COVERAGE_WAIT_SECONDS": wait, "COVERAGE_POLL_SECONDS": "0.05"}
        return subprocess.run([sys.executable, str(SCRIPT), "app-parts"], cwd=self.folder, env=values, capture_output=True, text=True, timeout=60)

    def test_the_reports_are_taken_when_each_part_has_handed_its_one_over(self):
        done = self.take({"artifact1": ["none", "found"], "artifact2": ["none", "none", "none", "found"], "artifact3": ["none", "none", "found"]})
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        for part in ("1", "2", "3"):
            self.assertEqual("coverage " + part, (self.folder / "app-parts" / f"part-{part}" / "testDebugUnitTest.ic").read_text())
        # The check of the times reads the two moments and does not count the wait.
        self.assertEqual(["coverage_asked", "coverage_came"], sorted(check_job_times.moments_in(done.stdout)))

    def test_a_part_that_ended_without_its_report_fails_the_job_at_once(self):
        done = self.take({"artifact2": ["none"], "jobs": ["running", "2"]}, wait="300")
        self.assertEqual(1, done.returncode)
        self.assertIn("Part 2 of the unit tests ended without its coverage", done.stdout)

    def test_a_report_that_came_just_before_the_end_of_its_job_is_taken(self):
        done = self.take({"jobs": ["123"]})
        self.assertEqual(0, done.returncode, done.stdout)

    def test_a_download_that_fails_is_tried_again_and_fails_after_the_third_time(self):
        self.assertEqual(0, self.take({"download1": ["failed", "failed", "ok"]}).returncode)
        done = self.take({"download1": ["failed"]})
        self.assertEqual(1, done.returncode)
        self.assertIn("could not be downloaded", done.stdout)

    def test_the_wait_has_its_end_also_when_github_does_not_answer(self):
        done = self.take({"artifact1": ["none"], "jobs": ["refused"]}, wait="0.3")
        self.assertEqual(1, done.returncode)
        self.assertIn("Part 1 of the unit tests handed over no coverage", done.stdout)

    def test_a_job_that_waits_for_a_machine_uses_up_none_of_the_time(self):
        # Each question takes 50 ms at least, so the twenty of them while part 3 waits are longer than the limit.
        plan = {"artifact3": ["none"] * 24 + ["found"], "jobs": ["queued 3"] * 20 + ["running"]}
        done = self.take(plan, wait="0.9")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        done = self.take({"artifact3": ["none"], "jobs": ["queued 3"] * 3 + ["running"]}, wait="0.3")
        self.assertEqual(1, done.returncode)
        self.assertIn("Part 3 of the unit tests handed over no coverage", done.stdout)

    def test_a_missing_value_of_the_run_and_a_wrong_call_are_refused(self):
        self.assertEqual(2, subprocess.run([sys.executable, str(SCRIPT)], capture_output=True).returncode)
        values = {name: value for name, value in os.environ.items() if not name.startswith("GITHUB_")}
        done = subprocess.run([sys.executable, str(SCRIPT), "app-parts"], cwd=self.folder, env=values, capture_output=True, text=True)
        self.assertEqual(2, done.returncode)
        self.assertIn("is not set", done.stderr)


if __name__ == "__main__":
    unittest.main()
