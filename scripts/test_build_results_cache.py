import pathlib
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
ACTION = ROOT / ".github" / "actions" / "build-results-cache" / "action.yml"
WORKFLOW = ROOT / ".github" / "workflows" / "check.yml"
USES = "./.github/actions/build-results-cache"


def build_steps() -> list[dict]:
    return yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))["jobs"]["build"]["steps"]


def step_named(steps: list[dict], text: str) -> dict:
    found = [step for step in steps if text in step.get("name", "")]
    assert len(found) == 1, f"{len(found)} steps are named {text}"
    return found[0]


class BuildResultsCache(unittest.TestCase):
    """The build job and the job of the unit tests take the results of the tasks of the newest build of main, so that a task whose inputs did not
    change is not run again. Only a run of main saves them, and a test is never taken from them."""

    def setUp(self):
        self.action = yaml.safe_load(ACTION.read_text(encoding="utf-8"))
        self.steps = build_steps()

    def test_the_results_are_restored_from_the_newest_build_of_main_before_gradle_runs(self):
        restore = self.action["runs"]["steps"][0]
        self.assertTrue(restore["uses"].startswith("actions/cache/restore@"))
        self.assertTrue(restore["with"]["key"].startswith(restore["with"]["restore-keys"]))
        self.assertIn("github.sha", restore["with"]["key"])
        jobs = yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))["jobs"]
        # The jobs of the unit tests and of the pictures compile what the build of main compiled, so they take the results too.
        for key in ("build", "unit-test-parts", "pictures", "device-build"):
            steps = jobs[key]["steps"]
            uses = [step.get("uses") for step in steps]
            builds = [i for i, step in enumerate(steps) if "gradle_with_retry.sh" in step.get("run", "") or step.get("uses") == "./.github/actions/build-for-device-tests"]
            self.assertLess(uses.index(USES), builds[0], key)

    def test_gradle_gets_a_folder_of_its_own_for_them(self):
        script = self.action["runs"]["steps"][1]["run"]
        self.assertIn("OPENTUNE_BUILD_RESULTS=$RUNNER_TEMP/$NAME", script)
        self.assertIn("directory = new File(folder)", script)

    def test_a_test_is_never_taken_from_the_results(self):
        script = self.action["runs"]["steps"][1]["run"]
        self.assertIn("tasks.withType(org.gradle.api.tasks.testing.Test).configureEach", script)
        self.assertIn("outputs.cacheIf { false }", script)

    def test_only_a_run_of_main_saves_the_results(self):
        save = step_named(self.steps, "Save the results of the tasks")
        find = step_named(self.steps, "Find out whether the build added results")
        self.assertEqual("steps.results.outputs.added == 'true'", save["if"])
        self.assertEqual("results", find["id"])
        # The whole condition is fixed, so that no other event is added to it. A run that was started by hand on a branch is no run of main.
        self.assertEqual("success() && github.ref == 'refs/heads/main'", find["if"])
        # Results that nobody used for three days are deleted before the folder is saved.
        self.assertIn("gradle_cache_housekeeping.py expire", find["run"])

    def test_the_results_are_saved_under_the_key_that_the_restore_looks_for(self):
        save = step_named(self.steps, "Save the results of the tasks")
        restore = self.action["runs"]["steps"][0]["with"]
        name = self.action["inputs"]["name"]["default"]
        self.assertEqual(restore["key"].replace("${{ inputs.name }}", name), save["with"]["key"])
        self.assertEqual(restore["path"].replace("${{ inputs.name }}", name), save["with"]["path"])

    def test_the_build_for_the_device_tests_keeps_the_results_of_its_newest_build_of_main_in_a_cache_of_its_own(self):
        # The folder of the job Build and lint has the results of the lint and of the unit tests too, and takes fifteen seconds to restore. All device jobs wait for this job.
        steps = yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))["jobs"]["device-build"]["steps"]
        # A run of main starts from an empty folder, so the results that it saves are those of one build and the cache does not grow.
        self.assertEqual({"name": "device-results", "restore": "${{ github.ref != 'refs/heads/main' }}"}, next(step for step in steps if step.get("uses") == USES)["with"])
        self.assertEqual("inputs.restore == 'true'", self.action["runs"]["steps"][0]["if"])
        self.assertEqual("true", self.action["inputs"]["restore"]["default"])
        save = step_named(steps, "Save the results of the tasks for the next builds for the device tests")
        restore = self.action["runs"]["steps"][0]["with"]
        self.assertEqual("success() && github.ref == 'refs/heads/main'", save["if"])
        self.assertEqual((restore["key"].replace("${{ inputs.name }}", "device-results"), restore["path"].replace("${{ inputs.name }}", "device-results")),
                         (save["with"]["key"], save["with"]["path"]))

    def test_the_cache_of_the_libraries_is_cleaned_before_it_is_saved(self):
        names = [step.get("name", "") for step in self.steps]
        clean = step_named(self.steps, "Delete from the Gradle cache")
        save = step_named(self.steps, "Save the Gradle cache")
        self.assertLess(names.index(clean["name"]), names.index(save["name"]))
        self.assertEqual(save["if"], clean["if"])
        self.assertIn("scripts/gradle_cache_housekeeping.py home", clean["run"])
        # The version is the one of the wrapper, so that the folders of the Gradle that runs are never deleted.
        self.assertIn("gradle/wrapper/gradle-wrapper.properties", clean["run"])

    def test_the_vital_checks_of_lint_are_left_out_only_where_lintrelease_runs(self):
        # The job Release build leaves the analysis out, and the build job of the same workflow runs lintRelease in every run that has it: both jobs have the
        # same condition, which leaves them out together below the top of a stack.
        jobs = yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))["jobs"]
        release = next(step["run"] for step in jobs["release-build"]["steps"] if ":app:assembleRelease" in str(step.get("run")))
        self.assertIn("-x :app:lintVitalRelease", release)
        run = step_named(self.steps, "Check the format, lint")["run"]
        for task in (":app:lintRelease", ":app:lintDebug", ":core:lint"):
            self.assertIn(task, run)
        for key in ("build", "release-build"):
            self.assertEqual(("stack", "${{ !cancelled() && needs.stack.outputs.full_run != 'skip' }}"), (jobs[key]["needs"], jobs[key]["if"]), key)
        # The other workflows build the release app without lintRelease, and the analysis of the vital checks stays there.
        for name in ("release.yml", "nightly.yml"):
            self.assertNotIn("lintVital", (WORKFLOW.parent / name).read_text(encoding="utf-8"))

    def test_only_the_build_job_saves_results(self):
        jobs = yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))["jobs"]
        savers = [name for name, job in jobs.items() if any(str(step.get("with", {}).get("key", "")).startswith("build-results-")
                                                            and str(step.get("uses", "")).startswith("actions/cache/save@") for step in job["steps"])]
        self.assertEqual(["build"], savers)
        savers = [name for name, job in jobs.items() if any(str(step.get("with", {}).get("key", "")).startswith("device-results-")
                                                            and str(step.get("uses", "")).startswith("actions/cache/save@") for step in job["steps"])]
        self.assertEqual(["device-build"], savers)


if __name__ == "__main__":
    unittest.main()
