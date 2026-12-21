import pathlib
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
WORKFLOWS = ROOT / ".github" / "workflows"
# What the job that writes the cache must build, so that the entry holds the libraries and the outputs of every other job. lintRelease reads
# the libraries of the release app, which the job Release build then finds in the entry.
NEEDED = (":core:test", ":app:testDebugUnitTest", ":app:lintDebug", ":app:lintRelease", ":app:assembleDebug", ":app:assembleDebugAndroidTest")
CACHE = "./.github/actions/gradle-cache"


def jobs(name: str) -> dict:
    return yaml.safe_load((WORKFLOWS / name).read_text(encoding="utf-8"))["jobs"]


def gradle_jobs():
    """Every job that runs Gradle, as the workflow, the job and its steps."""
    for path in sorted(WORKFLOWS.glob("*.yml")):
        for key, job in jobs(path.name).items():
            steps = job.get("steps") or []
            if any(str(step.get("uses", "")).startswith("gradle/actions/setup-gradle@") for step in steps):
                yield path.name, key, steps


class GradleCache(unittest.TestCase):
    """One entry of the Gradle cache exists for each state of the build files, and only the build job writes it. A job of new build files starts
    from the newest earlier entry, so that the jobs of a run do not all download every library and plugin at the same moment."""

    def test_every_gradle_job_restores_the_cache_and_the_action_turns_its_own_off(self):
        for name, job, steps in gradle_jobs():
            setup = next(step for step in steps if str(step.get("uses", "")).startswith("gradle/actions/setup-gradle@"))
            # The cache of the action has no fallback to an earlier entry, and without a provider it uses a library that is not open source.
            self.assertIs(True, (setup.get("with") or {}).get("cache-disabled"), f"{name}:{job}")
            self.assertTrue(any(step.get("uses") == CACHE for step in steps), f"{name}:{job} restores no Gradle cache")
        self.assertTrue(list(gradle_jobs()))

    def test_a_job_of_new_build_files_starts_from_the_newest_earlier_entry(self):
        action = yaml.safe_load((ROOT / ".github" / "actions" / "gradle-cache" / "action.yml").read_text(encoding="utf-8"))
        restore = action["runs"]["steps"][0]
        self.assertTrue(restore["uses"].startswith("actions/cache/restore@"))
        # The first of the keys is the newest entry of the layout of today, and the entries of the earlier layout come last.
        keys = restore["with"]["restore-keys"].splitlines()
        self.assertTrue(restore["with"]["key"].startswith(keys[0]))
        self.assertEqual(["gradle-v2-${{ runner.os }}-", "gradle-${{ runner.os }}-"], keys)

    def test_only_the_build_job_writes_the_cache(self):
        writers = [f"{name}:{job}" for name, job, steps in gradle_jobs()
                   if any(str(step.get("uses", "")).startswith("actions/cache/save@") for step in steps)]
        self.assertEqual(["check.yml:build"], writers)
        others = [f"{path.name}:{key}" for path in sorted(WORKFLOWS.glob("*.yml")) for key, job in jobs(path.name).items()
                  if any(str(step.get("uses", "")).startswith("actions/cache@") for step in job.get("steps") or [])]
        self.assertEqual([], others, "A job that uses actions/cache saves at its end")

    def test_the_job_that_writes_the_cache_builds_what_the_other_jobs_need(self):
        steps = str(jobs("check.yml")["build"]["steps"])
        self.assertEqual([], [task for task in NEEDED if task not in steps])

    def test_the_release_app_is_built_once_in_a_job_of_its_own(self):
        """The step that shrinks the release app is the slowest task of the checks, so it has a job of its own. Lint checks the code of the
        release app in the build job, and the analysis of the vital checks, which is a part of those checks, is left out where the app is built."""
        builders = [key for key, job in jobs("check.yml").items() if ":app:assembleRelease" in str(job.get("steps"))]
        self.assertEqual(["release-build"], builders)
        job = jobs("check.yml")["release-build"]
        self.assertEqual("Release build", job["name"])
        run = next(step["run"] for step in job["steps"] if ":app:assembleRelease" in str(step.get("run")))
        self.assertEqual("scripts/gradle_with_retry.sh --no-daemon :app:assembleRelease -x :app:lintVitalRelease", run)
        self.assertIn(":app:lintRelease", str(jobs("check.yml")["build"]["steps"]))
        self.assertNotIn("lintVitalRelease", str(jobs("check.yml")["build"]["steps"]))


if __name__ == "__main__":
    unittest.main()
