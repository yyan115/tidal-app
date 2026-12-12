import pathlib
import unittest

import yaml

WORKFLOWS = pathlib.Path(__file__).resolve().parent.parent / ".github" / "workflows"
# What the job that writes the cache must build, so that the entry holds the libraries and the outputs of every other job.
NEEDED = (":core:test", ":app:testDebugUnitTest", ":app:lintDebug", ":app:lintRelease", ":app:assembleDebug", ":app:assembleRelease",
          ":app:assembleDebugAndroidTest")


def jobs(name: str) -> dict:
    return yaml.safe_load((WORKFLOWS / name).read_text(encoding="utf-8"))["jobs"]


def cache_setups():
    """Every step that sets up the Gradle cache, as the workflow, the job and the settings of the step."""
    for path in sorted(WORKFLOWS.glob("*.yml")):
        for key, job in jobs(path.name).items():
            for step in job.get("steps") or []:
                if str(step.get("uses", "")).startswith("gradle/actions/setup-gradle@"):
                    yield path.name, key, step.get("with") or {}


class GradleCache(unittest.TestCase):
    """One entry of the Gradle cache exists for each state of the build files. The first job that ends writes it, and it is never replaced. A job
    that builds little would leave an entry without the libraries of the app, and every other job would download them on every run."""

    def test_only_the_build_job_writes_the_cache(self):
        writers = [f"{name}:{job}" for name, job, settings in cache_setups() if settings.get("cache-read-only") is not True]
        self.assertEqual(["check.yml:build"], writers)

    def test_the_job_that_writes_the_cache_builds_what_the_other_jobs_need(self):
        steps = str(jobs("check.yml")["build"]["steps"])
        self.assertEqual([], [task for task in NEEDED if task not in steps])

    def test_every_job_uses_the_open_source_cache(self):
        # Without the setting, the action uses a cache library that is not open source.
        self.assertEqual([], [f"{name}:{job}" for name, job, settings in cache_setups() if settings.get("cache-provider") != "basic"])
        self.assertTrue(list(cache_setups()))


if __name__ == "__main__":
    unittest.main()
