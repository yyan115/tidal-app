import pathlib
import re
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
WORKFLOWS = ROOT / ".github" / "workflows"
ACTIONS = ROOT / ".github" / "actions"
# What the job that writes the cache must run, so that the entry holds the libraries and the outputs of every other job. lintRelease reads
# the libraries of the release app, which the job Release build then finds in the entry. The unit tests run in a job of their own, so the
# job that writes the cache compiles them and fetches their libraries with the task fetchTestLibraries of each module.
NEEDED = (":core:testClasses", ":lint-rules:testClasses", ":app:compileDebugUnitTestKotlin", ":core:fetchTestLibraries",
          ":lint-rules:fetchTestLibraries", ":app:fetchTestLibraries", ":app:lintDebug", ":app:lintRelease", ":app:assembleDebug",
          ":app:assembleDebugAndroidTest")
# The tasks of the unit tests, by the module whose libraries they need.
UNIT_TESTS = {":core:test": "core", ":lint-rules:test": "lint-rules", ":app:testDebugUnitTest": "app"}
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
        # The first of the keys is the newest entry of the same kind.
        keys = restore["with"]["restore-keys"].splitlines()
        self.assertTrue(restore["with"]["key"].startswith(keys[0]))
        # The build for the device tests has a small entry of its own, and starts from the entry with everything until main has saved the small one.
        self.assertEqual(["${{ inputs.part == 'device' && 'gradle-device' || 'gradle-v2' }}-${{ runner.os }}-", "gradle-v2-${{ runner.os }}-"], keys)
        self.assertEqual("all", action["inputs"]["part"]["default"])
        # Every job that builds only the two apps restores the small entry.
        users = [f"{path.name}:{key}" for path in sorted(WORKFLOWS.glob("*.yml")) for key, job in jobs(path.name).items()
                 for step in job.get("steps") or [] if step.get("uses") == CACHE and (step.get("with") or {}).get("part") == "device"]
        self.assertEqual(["check.yml:device-build", "check.yml:device", "device-libraries.yml:libraries", "new-tests.yml:build", "new-tests.yml:device", "new-tests.yml:once",
                          "nightly.yml:device-build"], users)
        apps = yaml.safe_load((ACTIONS / "apps-for-device-tests" / "action.yml").read_text(encoding="utf-8"))["runs"]["steps"]
        self.assertEqual({"part": "device"}, next(step for step in apps if step.get("uses") == CACHE)["with"])

    def test_only_the_build_job_writes_the_cache(self):
        writers = [f"{name}:{job}" for name, job, steps in gradle_jobs()
                   if any(str(step.get("uses", "")).startswith("actions/cache/save@") for step in steps)]
        # The build for the device tests saves the results of its tasks. The entry with its libraries comes from a workflow of its own.
        self.assertEqual(["check.yml:device-build", "check.yml:build", "device-libraries.yml:libraries"], writers)
        others = [f"{path.name}:{key}" for path in sorted(WORKFLOWS.glob("*.yml")) for key, job in jobs(path.name).items()
                  if any(str(step.get("uses", "")).startswith("actions/cache@") for step in job.get("steps") or [])]
        self.assertEqual([], others, "A job that uses actions/cache saves at its end")

    def test_only_a_run_of_main_saves_a_cache(self):
        """The caches of the repository share 10 GB, and GitHub removes the ones that were read the longest time ago when they need more. A run of a
        branch that saved its own caches of up to 3 GB each pushed the caches of main out, which every pull request starts from, and only later runs
        of the same branch can read what it saved. A step that saves needs the condition itself, or it needs the output of a step that has it."""
        saves = []
        every_job = [(path.name, key, job.get("steps") or []) for path in sorted(WORKFLOWS.glob("*.yml")) for key, job in jobs(path.name).items()]
        for name, job, steps in every_job:
            conditions = {step["id"]: step.get("if", "") for step in steps if "id" in step}
            for step in steps:
                if str(step.get("uses", "")).startswith("actions/cache/save@"):
                    own = step.get("if", "")
                    needed = [own, *(conditions[key] for key in re.findall(r"steps\.([\w-]+)\.outputs", own))]
                    self.assertTrue(any("github.ref == 'refs/heads/main'" in text.split(" && ") and "||" not in text for text in needed),
                                    f"{name}:{job} saves a cache in a run of a branch: {step['name']}")
                    saves.append(step["with"]["key"])
        self.assertEqual(4, len(saves), saves)
        # An action of the repository restores and never saves, and no action of another project keeps a cache of its own.
        for path in sorted(ACTIONS.glob("*/action.yml")):
            self.assertNotRegex(path.read_text(encoding="utf-8"), r"uses: actions/cache(/save)?@", path.parent.name)
        for name, job, steps in every_job:
            for step in steps:
                settings = {setting for setting in step.get("with") or {} if "cache" in setting or "caching" in setting}
                self.assertLessEqual(settings, {"cache-disabled"}, f"{name}:{job} turns on the cache of {step.get('uses')}")

    def test_the_entry_for_the_device_tests_holds_only_what_their_build_downloads(self):
        """All device jobs wait for the build for the device tests, so its entry has to stay small. A workflow of its own makes the entry on main, from an empty Gradle folder
        and with the same tasks, so that nothing of another build and nothing of an earlier entry gets into it."""
        flow = yaml.safe_load((WORKFLOWS / "device-libraries.yml").read_text(encoding="utf-8"))
        job = flow["jobs"]["libraries"]
        steps = job["steps"]
        self.assertEqual("github.ref == 'refs/heads/main'", job["if"])
        restore = next(step for step in steps if step.get("id") == "libraries")
        self.assertEqual({"part": "device"}, restore["with"])
        empty, _, build, save = steps[steps.index(restore) + 1:]
        # Every step after the restore is left out when the entry of these build files is there, and no way leads around the empty folder.
        for step in (empty, _, build, save):
            self.assertIn("steps.libraries.outputs.cache-hit != 'true'", step["if"])
        self.assertEqual('rm -rf "$HOME/.gradle/caches" "$HOME/.gradle/wrapper"', empty["run"])
        self.assertIn("--no-build-cache", build["run"])
        built = (ACTIONS / "build-for-device-tests" / "action.yml").read_text(encoding="utf-8")
        for task in (":app:assembleDebug", ":app:assembleDebugAndroidTest"):
            self.assertIn(task, build["run"].split())
            self.assertIn(task, built.split())
        self.assertEqual("${{ steps.libraries.outputs.key }}", save["with"]["key"])
        # The workflow starts when a file in the key of the entry changes, and each day, because GitHub can remove an entry.
        key = yaml.safe_load((ACTIONS / "gradle-cache" / "action.yml").read_text(encoding="utf-8"))["runs"]["steps"][0]["with"]["key"]
        self.assertEqual(sorted([*re.findall(r"'([^']*(?:kts|toml|properties))'", key), ".github/workflows/device-libraries.yml"]), sorted(flow[True]["push"]["paths"]))
        self.assertIn("schedule", flow[True])

    def test_the_job_that_writes_the_cache_builds_what_the_other_jobs_need(self):
        tasks = {word for step in jobs("check.yml")["build"]["steps"] for word in str(step.get("run", "")).split()}
        self.assertEqual([], [task for task in NEEDED if task not in tasks])

    def test_the_unit_tests_run_in_one_job_that_finds_their_libraries_in_the_cache(self):
        """The unit tests have a job of their own, so that the job that builds and lints keeps its time when tests are added. That job runs every
        unit test task, and no other job of the checks runs one. Each module with unit tests has its libraries fetched by the job that writes
        the cache, and the task that fetches them reads the classpath of the tests and the tools of the coverage report."""
        def tasks_of(key: str) -> set[str]:
            return {word for step in jobs("check.yml")[key]["steps"] for word in str(step.get("run", "")).split()}
        runners = sorted(key for key in jobs("check.yml") if tasks_of(key) & set(UNIT_TESTS))
        self.assertEqual(["unit-tests"], runners)
        self.assertEqual("Unit tests", jobs("check.yml")["unit-tests"]["name"])
        self.assertEqual(set(UNIT_TESTS), tasks_of("unit-tests") & set(UNIT_TESTS))
        for task, module in UNIT_TESTS.items():
            self.assertIn(f":{module}:fetchTestLibraries", tasks_of("build"), task)
        # A module with a test folder has a unit test task in the job.
        with_tests = sorted(path.parent.parent.name for path in ROOT.glob("*/src/test"))
        self.assertEqual(sorted(UNIT_TESTS.values()), with_tests)
        build = (ROOT / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('tasks.register("fetchTestLibraries")', build)
        for name in ("testRuntimeClasspath", "debugUnitTestRuntimeClasspath", "koverJvmAgent", "koverJvmReporter", "robolectricAndroid"):
            self.assertIn(f'"{name}"', build)
        # A module of the project on a classpath is a file that a build makes. The task takes only the libraries from outside, so it needs no
        # build before it. Without the filter it failed whenever it ran before the module was built.
        task = build[build.index('tasks.register("fetchTestLibraries")'):]
        self.assertEqual(2, task[:task.index("doLast")].count("componentFilter { part -> part is ModuleComponentIdentifier }"))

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
