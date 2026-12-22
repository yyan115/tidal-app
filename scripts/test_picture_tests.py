import json
import pathlib
import re
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
WORKFLOW = ROOT / ".github" / "workflows" / "check.yml"


def job() -> dict:
    return yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))["jobs"]["pictures"]


def steps_text() -> str:
    return str(job()["steps"])


class PictureTests(unittest.TestCase):
    """The picture tests draw every screen at every size, text size and theme on the build machine. They run in a job of their own, so that Build and
    lint stays within its time budget, and what they draw never goes into the repository."""

    def test_the_job_runs_the_picture_tests_and_nothing_else_runs_them(self):
        self.assertEqual("Picture tests, ${{ matrix.size }} screen", job()["name"])
        self.assertIn(":app:pictureTests", steps_text())
        build = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        # The unit tests of the job Unit tests leave the picture tests out, and the task pictureTests runs them.
        self.assertIn('tasks.register("pictureTests")', build)
        self.assertIn('it.substringAfterLast(\':\') == "pictureTests"', build)
        self.assertIn("test.filter.excludeTestsMatching(picturePattern)", build)
        self.assertIn("test.filter.includeTestsMatching(", build)
        # The coverage is measured in every run of the unit tests that draws no picture.
        self.assertIn("disabledForAll = drawsPictures", build)
        self.assertNotIn("pictureTests", str(yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))["jobs"]["unit-tests"]["steps"]))

    def test_the_job_has_the_caches_and_the_pinned_actions_of_the_other_jobs(self):
        steps = job()["steps"]
        uses = [step["uses"] for step in steps if "uses" in step]
        self.assertIn("./.github/actions/gradle-cache", uses)
        self.assertIn("./.github/actions/maven-mirror", uses)
        for action in uses:
            if not action.startswith("./"):
                self.assertRegex(action, r"@[0-9a-f]{40}$", f"{action} is not pinned to a commit")
        self.assertIn("timeout-minutes", job())

    def test_the_pictures_are_uploaded_and_the_base_is_compared_without_failing_the_job(self):
        text = steps_text()
        self.assertIn("actions/upload-artifact@", text)
        self.assertIn("app/build/picture-tests/pictures/", text)
        self.assertIn("scripts/base_pictures.sh", text)
        self.assertIn("scripts/compare_pictures.py", text)
        self.assertIn("GITHUB_STEP_SUMMARY", text)
        compare = next(step for step in job()["steps"] if "compare_pictures.py" in step.get("run", ""))
        self.assertNotIn("continue-on-error", compare)
        self.assertNotIn("exit 1", compare["run"])

    def test_the_job_has_a_time_budget_and_the_budget_job_waits_for_it(self):
        budgets = json.loads((ROOT / ".github" / "time-budgets.json").read_text(encoding="utf-8"))
        self.assertIn("Picture tests, * screen", budgets["job_minutes"])
        self.assertIn("Picture tests", budgets["job_minutes"])
        needs = yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))["jobs"]["budgets"]["needs"]
        self.assertIn("pictures", needs)
        self.assertIn("pictures-result", needs)

    def test_every_size_of_the_matrix_has_a_job_and_a_test_class_and_the_check_fails_when_one_fails(self):
        sizes = job()["strategy"]["matrix"]["size"]
        self.assertEqual(["small", "normal", "wide"], sizes)
        folder = ROOT / "app" / "src" / "test" / "kotlin" / "io" / "github" / "yyan115" / "opentune" / "pictures"
        for size in sizes:
            self.assertTrue((folder / f"{size.capitalize()}ScreenPicturesTest.kt").exists(), size)
        result = yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))["jobs"]["pictures-result"]
        self.assertEqual("Picture tests", result["name"])
        self.assertEqual("pictures", result["needs"])
        self.assertEqual("always()", result["if"])
        self.assertIn('test "$RESULT" = success', str(result["steps"]))

    def test_no_picture_is_part_of_the_repository(self):
        # The pictures of a run are written below app/build, which .gitignore leaves out.
        self.assertIn("**/build/", (ROOT / ".gitignore").read_text(encoding="utf-8").splitlines())
        found = [str(path.relative_to(ROOT)) for folder in ("app/src/test", "app/src/sharedTest") for path in (ROOT / folder).rglob("*.png")]
        self.assertEqual([], found)
        build = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertRegex(build, re.escape('layout.buildDirectory.dir("picture-tests/pictures")'))


if __name__ == "__main__":
    unittest.main()
