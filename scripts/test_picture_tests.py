import json
import pathlib
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
WORKFLOW = ROOT / ".github" / "workflows" / "check.yml"
NIGHTLY = ROOT / ".github" / "workflows" / "nightly.yml"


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
        self.assertNotIn("pictureTests", str(yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))["jobs"]["unit-test-parts"]["steps"]))

    def test_a_build_with_the_picture_tests_and_the_unit_tests_is_refused(self):
        # pictureTests turns testDebugUnitTest into the picture run, so a build with both names would pass without a unit test.
        build = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        refusal = build[build.index("require(\n    !drawsPictures"):]
        for task in ("test", "testDebugUnitTest", "check", "build"):
            self.assertIn(f'"{task}"', refusal[:refusal.index("}\n") + 200], task)
        # scripts/update_locked_libraries.sh names every task in one call, and the tasks do not run there.
        self.assertIn("isWriteDependencyLocks", refusal[:300])
        self.assertIn("--write-locks", (ROOT / "scripts" / "update_locked_libraries.sh").read_text(encoding="utf-8"))
        for path in [*(ROOT / ".github").rglob("*.yml"), *(ROOT / "scripts").glob("*.sh")]:
            for line in path.read_text(encoding="utf-8").splitlines():
                if ":app:pictureTests" in line:
                    self.assertNotRegex(line, r"testDebugUnitTest|:app:(test|check|build)\b", f"{path.name}: {line.strip()}")

    def test_the_job_has_the_caches_and_the_pinned_actions_of_the_other_jobs(self):
        steps = job()["steps"]
        uses = [step["uses"] for step in steps if "uses" in step]
        self.assertIn("./.github/actions/gradle-cache", uses)
        self.assertIn("./.github/actions/maven-mirror", uses)
        for action in uses:
            if not action.startswith("./"):
                self.assertRegex(action, r"@[0-9a-f]{40}$", f"{action} is not pinned to a commit")
        self.assertIn("timeout-minutes", job())

    def test_the_pictures_are_uploaded_and_compared_with_those_of_the_base(self):
        text = steps_text()
        self.assertIn("actions/upload-artifact@", text)
        self.assertIn("app/build/picture-tests/", text)
        self.assertIn("scripts/base_pictures.sh", text)
        self.assertIn("scripts/changed_pictures.sh", text)
        self.assertIn("GITHUB_STEP_SUMMARY", text)

    def test_a_picture_that_is_not_the_same_twice_fails_the_job(self):
        step = next(step for step in job()["steps"] if "changed_pictures.sh" in step.get("run", ""))
        self.assertNotIn("continue-on-error", step)
        self.assertNotIn("||", step["run"])
        # The output goes through a pipe. Only the shell that is named bash fails when the first command of a pipe fails.
        self.assertEqual("bash", step["shell"])

    def test_the_pictures_of_the_head_are_held_to_the_rules(self):
        # The runs whose pictures are only compared leave the rules out. The first run of the head is the one that is held to them.
        drawing = [step["run"] for step in job()["steps"] if ":app:pictureTests" in step.get("run", "")]
        self.assertEqual(1, len(drawing))
        self.assertNotIn("picturesRules", drawing[0])
        self.assertIn("-PpicturesRules=off", (ROOT / "scripts" / "base_pictures.sh").read_text(encoding="utf-8"))
        self.assertIn("-PpicturesRules=off", (ROOT / "scripts" / "changed_pictures.sh").read_text(encoding="utf-8"))

    def test_one_daemon_of_gradle_serves_every_drawing_of_the_job(self):
        # The job calls Gradle for the head, for the base and for both again. A call without the daemon starts Gradle and the compiler of Kotlin anew.
        calls = [step["run"] for step in job()["steps"] if ":app:pictureTests" in step.get("run", "")]
        for name in ("base_pictures.sh", "changed_pictures.sh"):
            calls += [line for line in (ROOT / "scripts" / name).read_text(encoding="utf-8").splitlines() if "gradle_with_retry.sh\" " in line]
        self.assertEqual(3, len(calls))
        for call in calls:
            self.assertRegex(call, r'gradle_with_retry\.sh"? --daemon :app:pictureTests ')
            self.assertNotIn("--no-daemon", call)

    def test_a_change_of_a_picture_that_the_pull_request_does_not_name_fails_the_job(self):
        step = next(step for step in job()["steps"] if "changed_pictures.sh" in step.get("run", ""))
        # The entries of another pull request of the same stack do not count. The one that names a screen compares its own pictures (scripts/stack_run.py).
        self.assertEqual("${{ github.head_ref }}", step["env"]["BRANCH"])
        self.assertEqual("${{ needs.stack.outputs.part }}", step["env"]["PART"])
        script = (ROOT / "scripts" / "changed_pictures.sh").read_text(encoding="utf-8")
        self.assertIn('--named .github/picture-changes.json --branch "${BRANCH:?}" --part "${PART:-}"', script)
        for entry in json.loads((ROOT / ".github" / "picture-changes.json").read_text(encoding="utf-8"))["changes"]:
            self.assertEqual({"branch", "screens", "reason"}, set(entry))

    def test_the_nightly_run_draws_every_size_several_times_and_compares_the_drawings(self):
        nightly = yaml.safe_load(NIGHTLY.read_text(encoding="utf-8"))["jobs"]["steady-pictures"]
        self.assertEqual(job()["strategy"]["matrix"], nightly["strategy"]["matrix"])
        drawings = [step for step in nightly["steps"] if ":app:pictureTests" in step.get("run", "")]
        self.assertEqual(3, len(drawings))
        self.assertIn("-PpicturesOrder=", drawings[1]["run"])
        # The clock goes forward and comes back in the same step, whatever the drawing gives.
        self.assertIn("date --set '+100 days'", drawings[2]["run"])
        self.assertIn("trap \"sudo date --set '-100 days'\" EXIT", drawings[2]["run"])
        compare = next(step for step in nightly["steps"] if "compare_pictures.py" in step.get("run", ""))
        self.assertIn("--same-code", compare["run"])
        self.assertEqual("bash", compare["shell"])
        for folder in ("other-order", "other-day"):
            self.assertIn(folder, compare["run"])
            self.assertIn(f"-PpicturesFolder={folder}", str(drawings))

    def test_the_nightly_run_draws_the_screens_on_their_side_and_judges_them(self):
        jobs = yaml.safe_load(NIGHTLY.read_text(encoding="utf-8"))["jobs"]
        drawing = next(step["run"] for step in jobs["turned-pictures"]["steps"] if ":app:pictureTests" in step.get("run", ""))
        self.assertIn('"-PpicturesFilter=Turned*"', drawing)
        self.assertNotIn("picturesRules=off", drawing)
        for name in ("last-times", "budgets"):
            self.assertIn("turned-pictures", jobs[name]["needs"])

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
        self.assertEqual(["stack", "pictures"], result["needs"])
        self.assertEqual("${{ always() && needs.stack.outputs.pictures != 'skip' }}", result["if"])
        self.assertEqual("${{ !cancelled() && needs.stack.outputs.pictures != 'skip' }}", job()["if"], "The two are left out together")
        self.assertIn('test "$RESULT" = success', str(result["steps"]))

    def test_no_picture_is_part_of_the_repository(self):
        # The pictures of a run are written below app/build, which .gitignore leaves out.
        self.assertIn("**/build/", (ROOT / ".gitignore").read_text(encoding="utf-8").splitlines())
        found = [str(path.relative_to(ROOT)) for folder in ("app/src/test", "app/src/sharedTest") for path in (ROOT / folder).rglob("*.png")]
        self.assertEqual([], found)
        build = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertRegex(build, r'layout\.buildDirectory\.dir\(\s*"picture-tests/"')


if __name__ == "__main__":
    unittest.main()
