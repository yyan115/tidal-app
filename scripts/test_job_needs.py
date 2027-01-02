import json
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

import yaml

import check_job_times

FOLDER = pathlib.Path(__file__).resolve().parent
SCRIPT = FOLDER / "check_job_times.py"
WORKFLOWS = FOLDER.parent / ".github" / "workflows"

CHECKS = """
on: [pull_request, workflow_call]
jobs:
  decision:
    name: Decision on the device tests
  preview:
    name: Preview app
  device:
    name: Android ${{ matrix.api }} device tests, part ${{ matrix.part }} of 4
    needs: decision
  device-result:
    name: Android ${{ matrix.api }} device tests
    needs: [device, decision]
"""
RELEASE = """
on: push
jobs:
  version:
    name: Version of the release
  checks:
    name: Checks
    needs: version
    uses: ./.github/workflows/check.yml
"""
MINUTES = {"Decision on the device tests": 2, "Preview app": 9, "Android * device tests, part * of 4": 9, "Android * device tests": 2,
           "Version of the release": 2, "Release page": 2}


def job(name: str, created: str, start: str, end: str) -> dict:
    """A job as GitHub lists it."""
    return {"name": name, "created_at": f"2026-12-14T10:{created}Z", "started_at": f"2026-12-14T10:{start}Z", "completed_at": f"2026-12-14T10:{end}Z",
            "status": "completed", "conclusion": "success", "steps": []}


def late_runner(front: str = "", minute: int = 0) -> list[dict]:
    """The jobs of a run in which the job that the device jobs need got its runner after five minutes. A job that they do not need ended in that
    time. Along the needs the run took 10 + 360 + 10 seconds from the given minute on."""
    at = lambda minutes, second: f"{minute + minutes:02d}:{second:02d}"  # noqa: E731
    return [job(front + "Decision on the device tests", at(0, 0), at(5, 0), at(5, 10)),
            job(front + "Preview app", at(0, 0), at(0, 2), at(4, 30)),
            job(front + "Android 36 device tests, part 1 of 4", at(5, 10), at(5, 20), at(11, 20)),
            job(front + "Android 36 device tests", at(11, 20), at(11, 22), at(11, 32))]


class Needs(unittest.TestCase):
    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)

    def check(self, jobs: list[dict], workflows: dict[str, str], run_of: str | None = None):
        """Checks the jobs of a run of the named workflow file, or else of the first one. A copy of the script stands beside the files, so that it
        reads them."""
        root = self.folder / "repository"
        shutil.rmtree(root, True)
        (root / "scripts").mkdir(parents=True)
        (root / ".github" / "workflows").mkdir(parents=True)
        for script in (SCRIPT.name, "ask_again.py"):
            shutil.copy(FOLDER / script, root / "scripts" / script)
        for name, text in workflows.items():
            (root / ".github" / "workflows" / name).write_text(text)
        (self.folder / "budgets.json").write_text(json.dumps({"check_minutes": 10, "job_minutes": MINUTES}))
        (self.folder / "jobs.txt").write_text("\n".join(json.dumps(item) for item in jobs))
        reference = f"owner/repository/.github/workflows/{run_of or next(iter(workflows))}@refs/heads/main"
        return subprocess.run([sys.executable, str(root / "scripts" / SCRIPT.name), str(self.folder / "jobs.txt"), str(self.folder / "budgets.json")],
                              capture_output=True, text=True, env={"PATH": "/usr/bin:/bin", "GITHUB_WORKFLOW_REF": reference})

    def test_a_job_that_ended_while_a_needed_job_had_no_runner_is_not_in_the_chain(self):
        done = self.check(late_runner(), {"check.yml": CHECKS})
        self.assertEqual(done.returncode, 0, done.stdout + done.stderr)
        self.assertIn("The check took 6.3 min without its waits for runners", done.stdout)

    def test_every_job_that_ended_before_counts_when_a_job_is_not_in_the_workflow_file(self):
        """Without the needs the time is the one of the chain or more, never less."""
        done = self.check(late_runner(), {"check.yml": CHECKS.replace("  preview:\n    name: Preview app\n", "")})
        self.assertEqual(done.returncode, 0, done.stdout + done.stderr)
        self.assertIn("The workflow file does not tell the needs of every job of this run", done.stdout)
        self.assertIn("The check took 10.6 min without its waits for runners, over its budget of 10 min", done.stdout)

    def test_every_job_that_ended_before_counts_when_two_jobs_have_the_name(self):
        done = self.check(late_runner(), {"check.yml": CHECKS + "  again:\n    name: Preview app\n"})
        self.assertEqual(done.returncode, 0, done.stdout + done.stderr)
        self.assertIn("The check took 10.6 min", done.stdout)

    def test_every_job_that_ended_before_counts_when_the_workflow_file_cannot_be_read(self):
        for workflows in ({"check.yml": "jobs: ["}, {"check.yml": "jobs: [decision]"}, {"other.yml": CHECKS}):
            with self.subTest(workflows=workflows):
                done = self.check(late_runner(), workflows, "check.yml")
                self.assertEqual(done.returncode, 0, done.stdout + done.stderr)
                self.assertIn("The check took 10.6 min", done.stdout)

    def test_every_job_that_ended_before_counts_when_the_run_names_no_workflow_file(self):
        (self.folder / "budgets.json").write_text(json.dumps({"check_minutes": 10, "job_minutes": MINUTES}))
        (self.folder / "jobs.txt").write_text("\n".join(json.dumps(item) for item in late_runner()))
        done = subprocess.run([sys.executable, str(SCRIPT), str(self.folder / "jobs.txt"), str(self.folder / "budgets.json")], capture_output=True,
                              text=True, env={"PATH": "/usr/bin:/bin"})
        self.assertEqual(done.returncode, 0, done.stdout + done.stderr)
        self.assertIn("The check took 10.6 min", done.stdout)

    def test_a_job_of_a_called_workflow_follows_what_the_calling_job_needs(self):
        jobs = [job("Version of the release", "00:00", "00:01", "01:00"), *late_runner("Checks / ", 1)]
        done = self.check(jobs, {"release.yml": RELEASE, "check.yml": CHECKS})
        self.assertEqual(done.returncode, 0, done.stdout + done.stderr)
        self.assertIn("The check took 7.3 min without its waits for runners", done.stdout)

    def test_a_job_that_needs_a_calling_job_follows_every_job_of_the_called_workflow(self):
        release = RELEASE + "  publish:\n    name: Release page\n    needs: checks\n"
        jobs = [job("Version of the release", "00:00", "00:01", "01:00"), *late_runner("Checks / ", 1),
                job("Release page", "12:32", "12:40", "13:40")]
        done = self.check(jobs, {"release.yml": release, "check.yml": CHECKS})
        self.assertEqual(done.returncode, 0, done.stdout + done.stderr)
        self.assertIn("The check took 8.3 min without its waits for runners", done.stdout)

    def test_every_job_of_the_checks_is_found_by_its_name(self):
        """A job that is not found exactly once takes the needs from the whole run. Each job of the checks is found, alone and through the
        release, which calls the checks."""
        written = lambda name: re.sub(r"\$\{\{.*?\}\}", "1", name)  # noqa: E731
        callers = [job.get("name") or key for key, job in yaml.safe_load((WORKFLOWS / "release.yml").read_text())["jobs"].items()
                   if str(job.get("uses") or "").endswith("/check.yml")]
        self.assertEqual(1, len(callers))
        for key, checked in yaml.safe_load((WORKFLOWS / "check.yml").read_text())["jobs"].items():
            name = written(checked.get("name") or key)
            self.assertEqual([(WORKFLOWS / "check.yml", key)], check_job_times.place_of(name, WORKFLOWS / "check.yml"), name)
            through = check_job_times.place_of(f"{written(callers[0])} / {name}", WORKFLOWS / "release.yml")
            self.assertEqual((WORKFLOWS / "check.yml", key), through[-1] if through else None, name)


if __name__ == "__main__":
    unittest.main()
