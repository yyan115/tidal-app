import pathlib
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
ACTION = ROOT / ".github" / "actions" / "build-results-cache" / "action.yml"
WORKFLOW = ROOT / ".github" / "workflows" / "check.yml"
USES = "./.github/actions/build-results-cache"
# The job of the checks that saves each cache in a run of main, and the name of the step that does it.
SAVERS = {"device-results": ("device-build", "Save the results of the tasks for the next builds for the device tests"),
          "lint-results": ("build", "Save the results of the checks of the code for the next builds"),
          "build-results": ("unit-tests", "Save the results of the tasks for the next builds")}


def jobs() -> dict:
    return yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))["jobs"]


def step_named(steps: list[dict], text: str) -> dict:
    found = [step for step in steps if text in step.get("name", "")]
    assert len(found) == 1, f"{len(found)} steps are named {text}"
    return found[0]


class BuildResultsCache(unittest.TestCase):
    """A job takes the results of its tasks from the newest run of main, so that a task whose inputs did not change is not run again. Only a run of main
    saves them, and a test is never taken from them. Each of three jobs has a cache of its own, so that no job restores what only another one needs."""

    def setUp(self):
        self.action = yaml.safe_load(ACTION.read_text(encoding="utf-8"))
        self.jobs = jobs()

    def test_the_results_are_restored_from_the_newest_build_of_main_before_gradle_runs(self):
        restore = self.action["runs"]["steps"][0]
        self.assertTrue(restore["uses"].startswith("actions/cache/restore@"))
        self.assertTrue(restore["with"]["key"].startswith(restore["with"]["restore-keys"]))
        self.assertIn("github.sha", restore["with"]["key"])
        # The pictures and the checks of the threads need the compiled code of the unit tests, so they take the results of that job.
        for key in ("build", "unit-tests", "thread-checks", "pictures", "device-build"):
            steps = self.jobs[key]["steps"]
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

    def test_each_cache_is_saved_by_one_job_in_a_run_of_main_that_starts_without_results(self):
        """A run of main starts from an empty folder, so the results that it saves are those of one run. A folder that was filled again and again grew from
        71 to 244 MB in three days, because a result that nobody used was never deleted."""
        restore = self.action["runs"]["steps"][0]
        self.assertEqual("inputs.restore == 'true'", restore["if"])
        self.assertEqual("true", self.action["inputs"]["restore"]["default"])
        for cache, (job, name) in SAVERS.items():
            steps = self.jobs[job]["steps"]
            given = {"name": self.action["inputs"]["name"]["default"], **next(step for step in steps if step.get("uses") == USES)["with"]}
            self.assertEqual({"name": cache, "restore": "${{ github.ref != 'refs/heads/main' }}"}, given)
            save = next(step for step in steps if step.get("name") == name)
            # The whole condition is fixed, so that no other event is added to it. A run that was started by hand on a branch is no run of main.
            self.assertEqual("success() && github.ref == 'refs/heads/main'", save["if"])
            self.assertEqual({key: restore["with"][key].replace("${{ inputs.name }}", cache) for key in ("key", "path")}, save["with"])
            savers = [key for key, other in self.jobs.items() for step in other["steps"]
                      if str(step.get("uses", "")).startswith("actions/cache/save@") and step["with"]["key"].startswith(f"{cache}-")]
            self.assertEqual([job], savers)

    def test_the_vital_checks_of_lint_are_left_out_only_where_lintrelease_runs(self):
        # The job Release build leaves the analysis out, and the build job of the same workflow runs lintRelease in every run of it: neither
        # job has a condition of its own.
        release = next(step["run"] for step in self.jobs["release-build"]["steps"] if ":app:assembleRelease" in str(step.get("run")))
        self.assertIn("-x :app:lintVitalRelease", release)
        run = step_named(self.jobs["build"]["steps"], "and run Lint")["run"]
        for task in (":app:lintRelease", ":app:lintDebug", ":core:lint"):
            self.assertIn(task, run)
        for key in ("build", "release-build"):
            self.assertNotIn("if", self.jobs[key], f"The job {key} runs in every run of the checks")
            self.assertNotIn("needs", self.jobs[key])
        # The other workflows build the release app without lintRelease, and the analysis of the vital checks stays there.
        for name in ("release.yml", "nightly.yml"):
            self.assertNotIn("lintVital", (WORKFLOW.parent / name).read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
