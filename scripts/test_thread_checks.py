import json
import pathlib
import re
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
TESTS = ROOT / "app" / "src" / "test" / "kotlin" / "io" / "github" / "yyan115" / "opentune"
TASK = ":app:threadChecks"


def jobs(workflow: str) -> dict:
    return yaml.safe_load((ROOT / ".github" / "workflows" / workflow).read_text(encoding="utf-8"))["jobs"]


def tasks_of(job: dict) -> set[str]:
    return {word for step in job["steps"] for word in str(step.get("run", "")).split()}


class ThreadChecks(unittest.TestCase):
    """Lincheck changes the classes that are loaded, so the checks of the threads run in a task and a job of their own, and the unit tests leave them out."""

    def test_one_job_of_the_checks_runs_them_and_every_pull_request_needs_it(self):
        checks = jobs("check.yml")
        self.assertEqual(["thread-checks"], [key for key, job in checks.items() if TASK in tasks_of(job)])
        job = checks["thread-checks"]
        self.assertEqual("Thread checks", job["name"])
        # Only a pull request below the top of a stack leaves them out, and the check Full run holds it back until the top has passed them.
        self.assertEqual("${{ !cancelled() && needs.stack.outputs.full_run != 'skip' }}", job["if"])
        for counted in ("budgets", "full-run"):
            self.assertIn("thread-checks", checks[counted]["needs"])
        self.assertIn(job["name"], (ROOT / ".github" / "required-checks.txt").read_text(encoding="utf-8").splitlines())
        budgets = json.loads((ROOT / ".github" / "time-budgets.json").read_text(encoding="utf-8"))
        self.assertLess(budgets["job_minutes"][job["name"]], job["timeout-minutes"])

    def test_the_unit_tests_leave_out_what_the_task_runs(self):
        build = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('val threadChecksPattern = "io.github.yyan115.opentune.threads.*"', build)
        self.assertIn("test.filter.excludeTestsMatching(threadChecksPattern)", build)
        task = build[build.index('tasks.register<Test>("threadChecks")'):]
        task = task[:task.index("\n}\n")]
        self.assertIn("filter.includeTestsMatching(threadChecksPattern)", task)
        # A process of its own for each class, so that the changes of the classes reach no other check.
        self.assertIn("setForkEvery(1)", task)

    def test_every_test_that_uses_lincheck_is_in_the_package_of_the_checks(self):
        used = {path for folder in ("app", "core", "lint-rules") for path in (ROOT / folder / "src").rglob("*.kt")
                if re.search(r"^import org\.jetbrains\.lincheck\b", path.read_text(encoding="utf-8"), re.M)}
        self.assertTrue(used)
        self.assertEqual({TESTS / "threads"}, {path.parent for path in used})


if __name__ == "__main__":
    unittest.main()
