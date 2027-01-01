import copy
import fnmatch
import json
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

import yaml

FOLDER = pathlib.Path(__file__).resolve().parent
ROOT = FOLDER.parent
SCRIPT = FOLDER / "check_limits.py"
sys.path.insert(0, str(FOLDER))
import check_limits  # noqa: E402

ENVIRONMENT = {
    "PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": "/nonexistent", "GIT_CONFIG_GLOBAL": "/dev/null", "GIT_CONFIG_SYSTEM": "/dev/null",
    "GIT_AUTHOR_NAME": "Test", "GIT_AUTHOR_EMAIL": "test@example.org", "GIT_COMMITTER_NAME": "Test", "GIT_COMMITTER_EMAIL": "test@example.org",
}
BUDGETS_FILE = ".github/time-budgets.json"
BUILD_FILE = "core/build.gradle.kts"
REGISTRY_FILE = ".github/limits.json"
BUDGETS = {
    "check_minutes": 10,
    "job_minutes": {"Release scripts": 2, "Android * device tests, part * of 6": 10, "plain": 3},
    "test_seconds": 40,
    "tests": {"a.Long#slow": {"seconds": 120, "reason": "test"}, "a.Matrix#rows": {"seconds": 60, "reason": "test"}},
}
REGISTRY = {"limits": [
    {"name": "Time of the whole check in minutes", "file": BUDGETS_FILE, "path": ["check_minutes"], "direction": "down"},
    {"name": "Time of a job in minutes", "file": BUDGETS_FILE, "path": ["job_minutes", "*"], "direction": "down", "subject": "job"},
    {"name": "Time of a device test in seconds", "file": BUDGETS_FILE, "path": ["test_seconds"], "direction": "down"},
    {"name": "Time of a device test with a budget of its own", "file": BUDGETS_FILE, "path": ["tests", "*", "seconds"], "direction": "down",
     "subject": "test", "bound": ["test_seconds"]},
    {"name": "Mutation score in percent", "file": BUILD_FILE, "pattern": "\"--mutationThreshold\" to \"(\\d+)\"", "direction": "up"},
]}
BUILD = 'val options = listOf(\n    "--mutationThreshold" to "71",\n    "--threads" to "2",\n)\n'
WORKFLOW = """name: Check

on:
  pull_request:

jobs:
  scripts:
    name: Release scripts
    runs-on: ubuntu-24.04
    steps:
      - name: Not a job name
        run: true

  plain:
    runs-on: ubuntu-24.04

  device:
    name: Android ${{ matrix.api }} device tests, part ${{ matrix.part }} of 6
    runs-on: ubuntu-24.04
"""
TEST_SOURCES = {
    "app/src/androidTest/kotlin/a/Long.kt": "package a\n\nclass Long {\n    @Test\n    fun slow() {}\n}\n",
    "app/src/androidTest/kotlin/a/Matrix.kt": "package a\n\nclass Matrix {\n    @Test\n    fun `rows`() {}\n}\n",
}


def text(data) -> str:
    return json.dumps(data, indent=1) + "\n"


AUTO = object()


class Limits(unittest.TestCase):
    """The check runs against real git repositories that each test makes in a temporary folder. The budgets and the registry are dictionaries
    that a test changes before it calls check, and a test sets a file to None to remove it or to a text to replace it."""

    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        self.git("init", "-q", "-b", "main")
        self.restart()
        self.base = self.commit("start")
        self.git("checkout", "-q", "-b", "change")

    def restart(self, base: str | None = None) -> None:
        """Back to the files of the first commit, or of another commit that has the same files, for a second change in the same test."""
        if base:
            self.git("checkout", "-q", "-B", "change", base)
        self.budgets = copy.deepcopy(BUDGETS)
        self.registry = copy.deepcopy(REGISTRY)
        self.files = {REGISTRY_FILE: AUTO, BUDGETS_FILE: AUTO, BUILD_FILE: BUILD, ".github/workflows/check.yml": WORKFLOW, **TEST_SOURCES}

    def git(self, *arguments: str) -> str:
        done = subprocess.run(["git", *arguments], cwd=self.folder, env=ENVIRONMENT, capture_output=True, text=True)
        self.assertEqual(0, done.returncode, done.stderr)
        return done.stdout

    def commit(self, message: str) -> str:
        contents = {**self.files, REGISTRY_FILE: text(self.registry) if self.files[REGISTRY_FILE] is AUTO else self.files[REGISTRY_FILE],
                    BUDGETS_FILE: text(self.budgets) if self.files[BUDGETS_FILE] is AUTO else self.files[BUDGETS_FILE]}
        for name, content in contents.items():
            path = self.folder / name
            if content is None:
                path.unlink(missing_ok=True)
                continue
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content, encoding="utf-8")
        self.git("add", "-A")
        self.git("commit", "-q", "--allow-empty", "-m", message)
        return self.git("rev-parse", "HEAD").strip()

    def check(self, base: str | None = None, merged: str = "HEAD", summary: pathlib.Path | None = None):
        """Commits the change and runs the check with the base and the merge. The last commit is the merge, as for a branch that has the base."""
        self.commit("change")
        environment = {**ENVIRONMENT, **({"GITHUB_STEP_SUMMARY": str(summary)} if summary else {})}
        return subprocess.run([sys.executable, str(SCRIPT), base or self.base, merged], cwd=self.folder, env=environment, capture_output=True, text=True)

    def passes(self, done) -> None:
        self.assertEqual(0, done.returncode, done.stdout)

    def fails(self, done, *words: str) -> None:
        self.assertEqual(1, done.returncode, done.stdout)
        for word in words:
            self.assertIn(word, done.stdout)

    def entry(self, name: str) -> dict:
        return next(entry for entry in self.registry["limits"] if entry["name"] == name)

    # Values that move

    def test_values_that_did_not_change_pass_and_the_count_is_printed(self):
        done = self.check()
        self.passes(done)
        self.assertIn("8 values of the limits in .github/limits.json were kept or tightened.", done.stdout)

    def test_a_time_limit_that_goes_down_passes(self):
        self.budgets["check_minutes"] = 9
        self.budgets["job_minutes"]["Release scripts"] = 1
        self.budgets["test_seconds"] = 30
        self.budgets["tests"]["a.Long#slow"]["seconds"] = 100
        done = self.check()
        self.passes(done)
        self.assertIn(".github/time-budgets.json: Time of the whole check in minutes went down from 10 to 9.", done.stdout)
        self.assertIn("a.Long#slow went down from 120 to 100.", done.stdout)

    def test_a_time_limit_that_goes_up_fails_with_the_file_the_name_the_old_value_and_the_new_value(self):
        self.budgets["check_minutes"] = 11
        self.fails(self.check(), "::error::.github/time-budgets.json: Time of the whole check in minutes went from 10 to 11. This limit may only go down.")

    def test_every_kind_of_time_limit_is_held(self):
        changes = {
            "Time of a job in minutes, Release scripts went from 2 to 3": lambda: self.budgets["job_minutes"].update({"Release scripts": 3}),
            "Time of a job in minutes, Android * device tests, part * of 6 went from 10 to 11":
                lambda: self.budgets["job_minutes"].update({"Android * device tests, part * of 6": 11}),
            "Time of a device test in seconds went from 40 to 41": lambda: self.budgets.update(test_seconds=41),
            "Time of a device test with a budget of its own, a.Long#slow went from 120 to 121":
                lambda: self.budgets["tests"]["a.Long#slow"].update(seconds=121),
        }
        for message, change in changes.items():
            with self.subTest(message):
                self.restart(self.base)
                change()
                self.fails(self.check(), message)

    def test_a_decimal_time_is_compared_as_a_number(self):
        self.budgets["check_minutes"] = 9.5
        self.passes(self.check())
        self.restart(self.base)
        self.budgets["check_minutes"] = 10.25
        self.fails(self.check(), "went from 10 to 10.25")

    def test_a_floor_that_goes_up_or_stays_passes_and_a_floor_that_goes_down_fails(self):
        self.files[BUILD_FILE] = BUILD.replace('"71"', '"75"')
        done = self.check()
        self.passes(done)
        self.assertIn("core/build.gradle.kts: Mutation score in percent went up from 71 to 75.", done.stdout)
        self.restart(self.base)
        self.files[BUILD_FILE] = BUILD.replace('"71"', '"70"')
        self.fails(self.check(), "::error::core/build.gradle.kts: Mutation score in percent went from 71 to 70. This limit may only go up.")

    def test_a_floor_of_a_text_file_must_match_exactly_once(self):
        self.files[BUILD_FILE] = BUILD + '    "--mutationThreshold" to "10",\n'
        self.fails(self.check(), "core/build.gradle.kts: Mutation score in percent cannot be found, because the pattern matches 2 times")
        self.restart(self.base)
        self.files[BUILD_FILE] = BUILD.replace("--mutationThreshold", "--threshold")
        self.fails(self.check(), "the pattern matches 0 times")

    # Values that are new

    def rename_job(self, old: str, new: str) -> None:
        """Gives a job of the workflow another name, or a job without a name another key."""
        workflow = self.files[".github/workflows/check.yml"]
        self.assertIn(old, workflow)
        self.files[".github/workflows/check.yml"] = workflow.replace(old, new)

    def test_a_new_value_up_to_what_the_base_allows_passes_and_is_named(self):
        self.budgets["job_minutes"]["New job"] = 10
        self.budgets["tests"]["a.New#test"] = {"seconds": 40, "reason": "test"}
        done = self.check()
        self.passes(done)
        self.assertIn("Time of a job in minutes, New job is new, with 10.", done.stdout)
        self.assertIn("a.New#test is new, with 40.", done.stdout)

    def test_a_new_job_may_not_have_more_time_than_the_slowest_job_of_the_base(self):
        self.budgets["job_minutes"]["New job"] = 11
        self.fails(self.check(), "::error::.github/time-budgets.json: Time of a job in minutes, New job is new, with 11. A new value may not be looser than 10, "
                                 "the loosest value that the base has.")

    def test_a_new_budget_of_one_test_may_not_be_above_the_budget_of_every_test(self):
        # The base has a test with 120 seconds, which does not open the way for another one.
        self.budgets["tests"]["a.New#test"] = {"seconds": 41, "reason": "It is slow."}
        self.fails(self.check(), "a.New#test is new, with 41. A new value may not be looser than 40, the value of test_seconds.")
        self.restart(self.base)
        self.budgets["tests"] = {}
        self.files.update({name: None for name in TEST_SOURCES})
        self.files["app/src/androidTest/kotlin/a/Other.kt"] = "class Other {}\n"
        base = self.commit("no test has a budget of its own")
        self.budgets["tests"]["a.New#test"] = {"seconds": 41, "reason": "It is slow."}
        self.fails(self.check(base), "A new value may not be looser than 40, the value of test_seconds.")

    def test_a_job_keeps_its_budget_under_a_new_name(self):
        # The key of the job in the workflow stays, so the check knows the job, although the base has jobs with more time.
        for minutes, code in ((2, 0), (3, 1)):
            with self.subTest(minutes):
                self.restart(self.base)
                self.rename_job("name: Release scripts", "name: Scripts of the release")
                del self.budgets["job_minutes"]["Release scripts"]
                self.budgets["job_minutes"]["Scripts of the release"] = minutes
                done = self.check()
                self.assertEqual(code, done.returncode, done.stdout)
        self.assertIn("Scripts of the release is new, with 3. A new value may not be looser than 2, the value that this job had under the name Release scripts.",
                      done.stdout)

    def test_a_job_with_another_key_and_another_name_is_held_to_the_budget_that_goes(self):
        for minutes, code in ((2, 0), (3, 1)):
            with self.subTest(minutes):
                self.restart(self.base)
                self.rename_job("  scripts:\n    name: Release scripts", "  other:\n    name: Other")
                del self.budgets["job_minutes"]["Release scripts"]
                self.budgets["job_minutes"]["Other"] = minutes
                done = self.check()
                self.assertEqual(code, done.returncode, done.stdout)
        self.assertIn("Other is new, with 3. A new value may not be looser than 2, the loosest value that this change takes away.", done.stdout)

    def test_the_budgets_of_two_renamed_jobs_do_not_change_places(self):
        self.rename_job("name: Release scripts", "name: One")
        self.rename_job("  plain:", "  plain:\n    name: Two")
        for name in ("Release scripts", "plain"):
            del self.budgets["job_minutes"][name]
        self.budgets["job_minutes"].update({"One": 3, "Two": 2})
        self.fails(self.check(), "One is new, with 3. A new value may not be looser than 2, the value that this job had under the name Release scripts.")

    def test_a_job_that_moves_to_another_workflow_keeps_its_budget(self):
        self.files[".github/workflows/check.yml"] = WORKFLOW.replace("name: Release scripts", "name: Scripts")
        self.files[".github/workflows/other.yml"] = "name: Other\non:\n  pull_request:\njobs:\n  scripts:\n    name: Release scripts\n"
        del self.budgets["job_minutes"]["Release scripts"]
        self.fails(self.check(), "Release scripts, 2 before, is gone from the merge, and the job is still there")

    def test_a_test_with_a_budget_of_its_own_keeps_it_under_a_new_name(self):
        for seconds, code in ((120, 0), (121, 1)):
            with self.subTest(seconds):
                self.restart(self.base)
                self.files["app/src/androidTest/kotlin/a/Long.kt"] = "package a\n\nclass Long {\n    @Test\n    fun renamed() {}\n}\n"
                self.budgets["tests"]["a.Long#renamed"] = {**self.budgets["tests"].pop("a.Long#slow"), "seconds": seconds}
                done = self.check()
                self.assertEqual(code, done.returncode, done.stdout)

    def test_a_new_floor_may_not_be_lower_than_the_lowest_floor_of_the_base(self):
        self.registry["limits"].append({"name": "Floors", "file": "floors.json", "path": ["floors", "*"], "direction": "up"})
        self.files["floors.json"] = text({"floors": {"a": 50, "b": 60}})
        base = self.commit("floors")
        self.files["floors.json"] = text({"floors": {"a": 50, "b": 60, "c": 50}})
        self.passes(self.check(base))
        self.files["floors.json"] = text({"floors": {"a": 50, "b": 60, "c": 49}})
        self.fails(self.check(base), "Floors, c is new, with 49. A new value may not be looser than 50, the loosest value that the base has.")

    def test_a_new_limit_in_a_new_file_is_allowed(self):
        self.registry["limits"].append({"name": "Coverage in percent", "file": "coverage.json", "path": ["floor"], "direction": "up"})
        self.files["coverage.json"] = text({"floor": 50})
        self.passes(self.check())

    # Values that the program that uses them does not read, or that are above no other number

    def test_a_value_that_is_not_a_finite_number_is_no_value(self):
        # No time is above NaN, so a budget of NaN would never fail, and it is not above the budget before it either.
        for value in (float("nan"), float("inf"), float("-inf")):
            for change in (lambda: self.budgets.update(check_minutes=value), lambda: self.budgets["job_minutes"].update({"New job": value})):
                with self.subTest(value):
                    self.restart(self.base)
                    change()
                    self.fails(self.check(), "is not a number")

    def test_a_floor_in_a_comment_is_no_floor(self):
        real = '    "--mutation" + "Threshold" to "10",\n'
        for comment in ('    // "--mutationThreshold" to "71",\n', '    /* "--mutationThreshold" to "71", */\n', '    /*\n    "--mutationThreshold" to "71",\n    */\n'):
            with self.subTest(comment):
                self.restart(self.base)
                self.files[BUILD_FILE] = BUILD.replace('    "--mutationThreshold" to "71",\n', comment + real)
                self.fails(self.check(), "Mutation score in percent cannot be found, because the pattern matches 0 times")

    def test_a_string_that_holds_the_signs_of_a_comment_is_no_comment(self):
        self.files[BUILD_FILE] = 'val page = "https://example.org/*"\n' + BUILD + 'val end = "*/"\n'
        self.passes(self.check())

    def test_a_threshold_in_a_comment_of_a_configuration_is_no_threshold(self):
        entry = {"name": "Lines", "file": "rules.yml", "pattern": "\\n  LongMethod:\\n(?:    .*\\n)*?    threshold: (\\d+)", "direction": "down"}
        self.registry["limits"].append(entry)
        self.files["rules.yml"] = "complexity:\n  # The longest function.\n  LongMethod:\n    active: true # always\n    threshold: 157\n"
        base = self.commit("rules")
        self.passes(self.check(base))
        self.files["rules.yml"] = "complexity:\n  LongMethod:\n    # threshold: 157\n    active: true\n    'threshold': 900\n"
        self.fails(self.check(base), "rules.yml: Lines cannot be found, because the pattern matches 0 times")

    # The time that is not counted

    def test_the_wait_of_a_job_that_has_a_budget_may_not_be_taken_off_its_time(self):
        for pattern in ("plain", "pl*", "*"):
            with self.subTest(pattern):
                self.restart(self.base)
                self.budgets["waits_for"] = {pattern: "Release scripts"}
                self.fails(self.check(), "waits_for takes the wait for 'Release scripts' off the time of ", "plain", "The base counts that time")

    def test_the_wait_of_a_new_job_and_a_wait_that_the_base_has_are_allowed(self):
        self.budgets["waits_for"] = {"plain": "Release scripts"}
        base = self.commit("a wait")
        self.budgets["job_minutes"]["New job"] = 5
        self.budgets["waits_for"]["New job"] = "Release scripts"
        self.passes(self.check(base))

    def test_a_wait_for_another_job_is_a_new_wait_unless_that_job_only_has_a_new_name(self):
        self.budgets["waits_for"] = {"plain": "Release scripts"}
        base = self.commit("a wait")
        self.budgets["waits_for"]["plain"] = "Android * device tests, part * of 6"
        self.fails(self.check(base), "waits_for takes the wait for 'Android * device tests, part * of 6' off the time of plain.")
        self.restart(base)
        self.rename_job("name: Release scripts", "name: Scripts")
        self.budgets["job_minutes"]["Scripts"] = self.budgets["job_minutes"].pop("Release scripts")
        self.budgets["waits_for"] = {"plain": "Scripts"}
        self.passes(self.check(base))

    # What the check tells

    def test_the_files_of_the_checks_that_change_are_named_in_a_warning_and_in_the_summary(self):
        self.files["scripts/check_job_times.py"] = "print('counts less')\n"
        self.files["config/detekt/main.yml"] = "complexity:\n"
        self.files["app/src/main/kotlin/App.kt"] = "class App\n"
        self.budgets["check_minutes"] = 9
        summary = self.folder.parent / f"{self.folder.name}-summary.md"
        self.addCleanup(summary.unlink, True)
        done = self.check(summary=summary)
        self.passes(done)
        files = [".github/time-budgets.json", "config/detekt/main.yml", "scripts/check_job_times.py"]
        self.assertIn("::warning title=Files of the checks::This pull request changes what the checks allow or how they measure it: " + ", ".join(files) + "\n",
                      done.stdout)
        written = summary.read_text(encoding="utf-8")
        for file in files:
            self.assertIn(f"- `{file}`", written)
        self.assertIn("- .github/time-budgets.json: Time of the whole check in minutes went down from 10 to 9.", written)
        self.assertNotIn("App.kt", written + done.stdout)
        # The script of the base runs again without a summary, and it gives no second warning.
        again = self.check()
        self.assertNotIn("::warning", again.stdout)
        self.assertIn(", ".join(files), again.stdout)

    def test_a_change_that_leaves_the_checks_alone_writes_nothing(self):
        self.files["app/src/main/kotlin/App.kt"] = "class App\n"
        summary = self.folder.parent / f"{self.folder.name}-summary.md"
        done = self.check(summary=summary)
        self.passes(done)
        self.assertNotIn("::warning", done.stdout)
        self.assertFalse(summary.exists())

    # Values that are gone

    def test_the_budget_of_a_job_that_is_gone_may_go(self):
        del self.budgets["job_minutes"]["Release scripts"]
        self.files[".github/workflows/check.yml"] = WORKFLOW.replace("name: Release scripts", "name: Scripts")
        done = self.check()
        self.passes(done)
        self.assertIn("Time of a job in minutes, Release scripts is gone with its job.", done.stdout)

    def test_the_budget_of_a_job_that_is_still_there_may_not_go(self):
        # A job without a name has the name of its identifier, and a name with expressions is written with * for each of them.
        for name in ("Release scripts", "Android * device tests, part * of 6", "plain"):
            with self.subTest(name):
                self.restart(self.base)
                del self.budgets["job_minutes"][name]
                self.fails(self.check(), f"Time of a job in minutes, {name}, ", "is gone from the merge, and the job is still there, or the check cannot tell.")

    def test_the_budget_of_a_job_may_not_go_when_the_workflow_cannot_be_read(self):
        del self.budgets["job_minutes"]["Release scripts"]
        self.files[".github/workflows/check.yml"] = None
        self.fails(self.check(), "Release scripts")

    def test_the_budget_of_a_test_that_is_gone_may_go(self):
        del self.budgets["tests"]["a.Long#slow"]
        self.files["app/src/androidTest/kotlin/a/Long.kt"] = "package a\n\nclass Long {\n    @Test\n    fun fast() {}\n}\n"
        done = self.check()
        self.passes(done)
        self.assertIn("a.Long#slow is gone with its test.", done.stdout)

    def test_the_budget_of_a_test_that_is_gone_with_its_class_may_go(self):
        del self.budgets["tests"]["a.Long#slow"]
        self.files["app/src/androidTest/kotlin/a/Long.kt"] = None
        self.passes(self.check())

    def test_the_budget_of_a_test_that_is_still_there_may_not_go(self):
        del self.budgets["tests"]["a.Long#slow"]
        self.fails(self.check(), "a.Long#slow, 120 before, is gone from the merge, and the test is still there, or the check cannot tell.")

    def test_the_budget_of_a_parameterized_test_follows_its_method_also_when_the_name_is_quoted(self):
        self.budgets["tests"]["a.Matrix#rows[Search]"] = {"seconds": 30, "reason": "test"}
        base = self.commit("a budget for a parameter")
        del self.budgets["tests"]["a.Matrix#rows[Search]"]
        self.fails(self.check(base), "a.Matrix#rows[Search]")
        self.git("checkout", "-q", "-B", "change", base)
        self.files["app/src/androidTest/kotlin/a/Matrix.kt"] = "class Matrix {}\n"
        self.passes(self.check(base))

    def test_the_budget_of_a_test_may_not_go_when_there_are_no_device_tests_to_look_in(self):
        del self.budgets["tests"]["a.Long#slow"]
        for name in TEST_SOURCES:
            self.files[name] = None
        self.fails(self.check(), "a.Long#slow")

    def test_the_budget_of_every_test_may_not_go_by_emptying_the_object(self):
        self.budgets["tests"] = {}
        self.fails(self.check(), "a.Long#slow", "a.Matrix#rows")

    def test_an_object_that_was_empty_and_stays_empty_has_no_values_and_passes(self):
        self.budgets["tests"] = {}
        base = self.commit("no budgets of tests")
        self.passes(self.check(base))
        self.restart(base)
        del self.budgets["tests"]
        self.fails(self.check(base), "cannot be found, because the file has no tests")

    def test_a_limit_of_one_value_may_not_go(self):
        for name in ("check_minutes", "test_seconds"):
            with self.subTest(name):
                self.restart(self.base)
                del self.budgets[name]
                self.fails(self.check(), f"cannot be found, because the file has no {name}")

    def test_a_limit_with_many_values_and_no_subject_may_not_lose_one(self):
        self.registry["limits"].append({"name": "Floors", "file": "floors.json", "path": ["floors", "*"], "direction": "up"})
        self.files["floors.json"] = text({"floors": {"a": 1, "b": 2}})
        base = self.commit("floors")
        self.files["floors.json"] = text({"floors": {"a": 1}})
        self.fails(self.check(base), "floors.json: Floors, b, 2 before, is gone from the merge, and only the budget of a job or a test that is gone may be removed.")

    def test_a_floor_may_not_go(self):
        self.files[BUILD_FILE] = BUILD.replace('    "--mutationThreshold" to "71",\n', "")
        self.fails(self.check(), "core/build.gradle.kts: Mutation score in percent cannot be found")

    # The registry

    def test_an_entry_that_the_registry_lost_fails(self):
        for name in [entry["name"] for entry in REGISTRY["limits"]]:
            with self.subTest(name):
                self.restart(self.base)
                self.registry["limits"] = [entry for entry in self.registry["limits"] if entry["name"] != name]
                self.fails(self.check(), f".github/limits.json: the limit '{name}' of ", "is no longer listed. A limit is never removed from the registry.")

    def test_an_entry_that_changed_its_direction_or_its_subject_fails(self):
        self.entry("Mutation score in percent")["direction"] = "down"
        self.fails(self.check(), "the direction or the subject of the limit 'Mutation score in percent'")
        self.restart(self.base)
        del self.entry("Time of a job in minutes")["subject"]
        self.fails(self.check(), "the direction or the subject of the limit 'Time of a job in minutes'")

    def test_an_entry_that_lost_or_changed_its_bound_fails_and_an_entry_may_get_one(self):
        name = "Time of a device test with a budget of its own"
        for bound in (None, ["check_minutes"]):
            with self.subTest(bound):
                self.restart(self.base)
                self.entry(name).pop("bound")
                self.entry(name).update({"bound": bound} if bound else {})
                self.fails(self.check(), f"the bound of the limit '{name}' of .github/time-budgets.json changed. The registry keeps it.")
        self.restart(self.base)
        self.entry("Time of a job in minutes")["bound"] = ["check_minutes"]
        self.passes(self.check())

    def test_an_entry_that_changed_where_it_looks_fails(self):
        self.entry("Mutation score in percent")["pattern"] = "\"--threads\" to \"(\\d+)\""
        self.fails(self.check(), "the limit 'Mutation score in percent' of core/build.gradle.kts is no longer listed")
        self.restart(self.base)
        self.entry("Time of the whole check in minutes")["path"] = ["test_seconds"]
        self.fails(self.check(), "the limit 'Time of the whole check in minutes' of .github/time-budgets.json is no longer listed")

    def test_an_entry_that_only_changed_its_name_passes(self):
        self.entry("Mutation score in percent")["name"] = "Mutation score"
        self.passes(self.check())

    def test_a_registry_that_is_gone_or_broken_fails(self):
        for content in (None, "{", "[]", text({"limits": {}}), text({})):
            with self.subTest(content):
                self.restart(self.base)
                self.files[REGISTRY_FILE] = content
                self.fails(self.check(), ".github/limits.json")

    def test_an_entry_that_is_not_valid_fails(self):
        broken = [
            {"file": BUDGETS_FILE, "path": ["check_minutes"], "direction": "down"},
            {"name": "x", "path": ["check_minutes"], "direction": "down"},
            {"name": "x", "file": BUDGETS_FILE, "path": ["check_minutes"], "direction": "sideways"},
            {"name": "x", "file": BUDGETS_FILE, "path": ["check_minutes"]},
            {"name": "x", "file": BUDGETS_FILE, "direction": "down"},
            {"name": "x", "file": BUDGETS_FILE, "path": ["check_minutes"], "pattern": "(a)", "direction": "down"},
            {"name": "x", "file": BUDGETS_FILE, "path": [], "direction": "down"},
            {"name": "x", "file": BUDGETS_FILE, "path": "check_minutes", "direction": "down"},
            {"name": "x", "file": BUILD_FILE, "pattern": "no group", "direction": "up"},
            {"name": "x", "file": BUILD_FILE, "pattern": "(a)(b)", "direction": "up"},
            {"name": "x", "file": BUILD_FILE, "pattern": "(", "direction": "up"},
            {"name": "x", "file": BUDGETS_FILE, "path": ["check_minutes"], "direction": "down", "subject": "everything"},
            {"name": "x", "file": BUDGETS_FILE, "path": ["check_minutes"], "direction": "down", "bound": "test_seconds"},
            {"name": "x", "file": BUDGETS_FILE, "path": ["check_minutes"], "direction": "down", "bound": []},
            "check_minutes",
        ]
        for entry in broken:
            with self.subTest(entry):
                self.restart(self.base)
                self.registry["limits"].append(entry)
                self.fails(self.check(), ".github/limits.json: entry 6")

    def test_an_entry_that_is_listed_twice_fails(self):
        self.registry["limits"].append({**self.entry("Time of the whole check in minutes"), "name": "Again", "direction": "up"})
        self.fails(self.check(), "with the same path or pattern as an earlier entry")

    def test_a_limit_whose_value_cannot_be_found_in_the_merge_fails(self):
        cases = {
            "the file is not in the merge of the pull request with its base": lambda: self.files.update({BUDGETS_FILE: None}),
            "the file is not valid JSON": lambda: self.files.update({BUDGETS_FILE: "{"}),
            "the file has no check_minutes": lambda: self.budgets.pop("check_minutes"),
            "the file has no job_minutes": lambda: self.budgets.pop("job_minutes"),
            "job_minutes is not an object": lambda: self.budgets.update(job_minutes=[2]),
            "job_minutes.Release scripts is not a number": lambda: self.budgets["job_minutes"].update({"Release scripts": "2"}),
            "check_minutes is not a number": lambda: self.budgets.update(check_minutes=True),
            "tests.a.Long#slow has no seconds": lambda: self.budgets["tests"]["a.Long#slow"].pop("seconds"),
        }
        for message, change in cases.items():
            with self.subTest(message):
                self.restart(self.base)
                change()
                self.fails(self.check(), "cannot be found, because " + message)

    # The base

    def test_a_base_without_a_registry_is_compared_through_the_registry_of_the_merge(self):
        self.files[REGISTRY_FILE] = None
        base = self.commit("no registry")
        self.restart(base)
        self.passes(self.check(base))
        self.restart(base)
        self.budgets["check_minutes"] = 11
        self.fails(self.check(base), "went from 10 to 11")

    def test_a_limit_that_the_base_tightened_after_the_branch_began_is_not_blamed_on_the_pull_request(self):
        self.files["note.txt"] = "a change of the branch that leaves the limits alone\n"
        branch = self.commit("change of the branch")
        self.git("checkout", "-q", "main")
        self.budgets["check_minutes"] = 9
        self.files["app/src/main/kotlin/Base.kt"] = "base\n"
        base = self.commit("limit tightened on main")
        self.git("checkout", "-q", "change")
        self.git("merge", "-q", "--no-edit", base)
        merged = self.git("rev-parse", "HEAD").strip()
        done = subprocess.run([sys.executable, str(SCRIPT), base, merged], cwd=self.folder, env=ENVIRONMENT, capture_output=True, text=True)
        self.passes(done)
        # The branch alone still holds the old value, which is what the check would blame if it read the branch.
        self.fails(subprocess.run([sys.executable, str(SCRIPT), base, branch], cwd=self.folder, env=ENVIRONMENT, capture_output=True, text=True),
                   "Time of the whole check in minutes went from 9 to 10. This limit may only go down.")

    def test_a_limit_that_the_branch_loosened_stays_loose_in_the_merge_and_fails(self):
        self.budgets["check_minutes"] = 12
        branch = self.commit("limit loosened on the branch")
        self.git("checkout", "-q", "main")
        self.budgets["check_minutes"] = 10
        self.files["note.txt"] = "a change of main\n"
        base = self.commit("change of main")
        self.git("checkout", "-q", "change")
        self.git("merge", "-q", "--no-edit", base)
        merged = self.git("rev-parse", "HEAD").strip()
        done = subprocess.run([sys.executable, str(SCRIPT), base, merged], cwd=self.folder, env=ENVIRONMENT, capture_output=True, text=True)
        self.fails(done, "went from 10 to 12")

    def test_a_missing_base_fails_and_says_so(self):
        self.fails(self.check("0123456789abcdef0123456789abcdef01234567"), "The commit 0123456789abcdef0123456789abcdef01234567 is not in this repository")
        self.fails(self.check("--help"), "is not in this repository")

    def test_the_files_are_read_from_the_commits_and_not_from_the_working_folder(self):
        self.commit("the change")
        self.budgets["check_minutes"] = 99
        (self.folder / BUDGETS_FILE).write_text(text(self.budgets))
        done = subprocess.run([sys.executable, str(SCRIPT), self.base, "HEAD"], cwd=self.folder, env=ENVIRONMENT, capture_output=True, text=True)
        self.passes(done)

    def test_the_usage_is_printed_for_the_wrong_number_of_arguments(self):
        done = subprocess.run([sys.executable, str(SCRIPT), "one"], cwd=self.folder, capture_output=True, text=True)
        self.assertEqual(2, done.returncode)
        self.assertIn("Usage", done.stderr)


class Folder(check_limits.Tree):
    """The files of this repository as they are in the working folder."""

    def __init__(self):
        super().__init__("working folder")

    def read(self, path: str) -> str | None:
        file = ROOT / path
        return file.read_text(encoding="utf-8") if file.is_file() else None

    def files(self, folder: str) -> list[str]:
        return sorted(path.relative_to(ROOT).as_posix() for path in (ROOT / folder).rglob("*") if path.is_file())


# The analysis of GitHub traces a whole build of the app. It is no part of the workflow Check, and the time budgets do not cover it. The lists of the locked
# libraries are written for a pull request of Dependabot only. That is no check of a change either, and the jobs have their own time limits. The workflow Change
# of a base runs one line when the base of a pull request is changed. It is no check of a change, no run of the checks holds its time, and its job has a time limit
# of its own.
WITHOUT_BUDGETS = {".github/workflows/codeql.yml", ".github/workflows/locked-libraries.yml", ".github/workflows/base-change.yml"}


def workflows_of_a_pull_request() -> list[str]:
    """The workflows that run for a pull request. The key "on" of a workflow is the word for true in YAML."""
    found = []
    for path in Folder().files(".github/workflows"):
        workflow = yaml.safe_load(Folder().read(path))
        events = workflow.get("on", workflow.get(True))
        if "pull_request" in ([events] if isinstance(events, str) else events):
            found.append(path)
    return found


class RegistryOfThisRepository(unittest.TestCase):
    def test_the_registry_is_valid_and_every_value_is_found(self):
        problems, notes, compared = check_limits.compare(Folder(), Folder())
        self.assertEqual([], problems)
        self.assertEqual([], notes)
        self.assertGreater(compared, 0)

    def test_the_registry_holds_every_number_of_the_time_budgets_and_the_mutation_floor(self):
        budgets = json.loads((ROOT / BUDGETS_FILE).read_text(encoding="utf-8"))
        entries, _ = check_limits.load(Folder(), strict=True)
        found = {}
        for entry in entries.values():
            found.update({(entry["file"], entry["name"], keys): value for keys, value in check_limits.values(entry, Folder().read(entry["file"])).items()})
        times = {name: value for (file, name, keys), value in found.items() if file == BUDGETS_FILE and keys}
        # The numbers are the budgets of the jobs and of the tests, the two budgets of the checks, the budget of the whole run of each other workflow of a
        # pull request, the budgets of the nightly run and of its jobs, the budgets of the long play run for each version of Android, the two limits of each
        # step of a service, and the seconds of the unit tests of one job.
        night = budgets["nightly"]
        self.assertEqual({"check_minutes", "machine_minutes", "job_minutes"}, set(night))
        long_play = sum(len(versions) for versions in budgets["long_play"].values())
        self.assertEqual(len(budgets["job_minutes"]) + len(budgets["tests"]) + 2 + len(budgets["workflows"]) + len(night["job_minutes"]) + 2 + long_play +
                         2 * len(budgets["service_steps"]) + len(budgets["unit_tests"]),
                         len([key for key in found if key[0] == BUDGETS_FILE]))
        self.assertTrue(times)
        floor = [value for (file, name, _), value in found.items() if file == BUILD_FILE and name == "Mutation score in percent"]
        self.assertEqual(1, len(floor))
        self.assertIn(f'"--mutationThreshold" to "{int(floor[0])}"', (ROOT / BUILD_FILE).read_text(encoding="utf-8"))

    def test_directions_are_down_for_time_limits_and_up_for_floors(self):
        entries, _ = check_limits.load(Folder(), strict=True)
        directions = {entry["file"]: set() for entry in entries.values()}
        for entry in entries.values():
            if entry.get("path") == ["service_steps", "*", "counted_seconds"]:
                # The time of a step of a service above this value is taken off the time of its job, so a lower value would loosen the budget of the job.
                self.assertEqual("up", entry["direction"])
                continue
            directions[entry["file"]].add(entry["direction"])
        # The floors stand in the build files. Every other limit is the most that is allowed.
        for file, found in directions.items():
            self.assertEqual({"up"} if file.endswith("build.gradle.kts") else {"down"}, found, file)
        self.assertLessEqual({BUDGETS_FILE, BUILD_FILE, "app/build.gradle.kts", *(f"config/detekt/{name}.yml" for name in ("main", "composables", "tests"))},
                             set(directions))

    def test_the_size_limit_of_a_pull_request_is_not_in_the_registry(self):
        entries, _ = check_limits.load(Folder(), strict=True)
        self.assertNotIn(".github/change-size.json", [entry["file"] for entry in entries.values()])

    def test_every_job_that_runs_for_a_pull_request_has_a_budget_and_every_budget_has_a_job(self):
        # A job in a workflow of its own would be outside of the budgets otherwise.
        budgets = json.loads((ROOT / BUDGETS_FILE).read_text(encoding="utf-8"))
        measured = set(workflows_of_a_pull_request()) - WITHOUT_BUDGETS
        self.assertIn(".github/workflows/check.yml", measured)
        self.assertEqual(set(budgets["job_minutes"]), {name for name, places in Folder().jobs().items() if {path for path, _ in places} & measured})

    def test_a_test_with_a_budget_of_its_own_is_held_to_the_budget_of_every_test(self):
        entries, _ = check_limits.load(Folder(), strict=True)
        self.assertEqual([["test_seconds"]], [entry["bound"] for entry in entries.values() if entry.get("subject") == "test"])

    def test_the_files_that_decide_what_the_checks_allow_are_the_files_of_the_checks(self):
        # A pattern that matches no file would leave out what it was written for after a file has another name.
        files = [path for folder in (".github", "config", "scripts") for path in Folder().files(folder)]
        for pattern in check_limits.GATES:
            self.assertTrue(fnmatch.filter(files, pattern), f"{pattern} matches no file")
        for script in ("check_limits", "check_change_size", "check_job_times", "check_test_times", "changed_tests", "new_tests_result"):
            self.assertTrue(any(fnmatch.fnmatchcase(f"scripts/{script}.py", pattern) for pattern in check_limits.GATES), script)
        for name in ("required-checks", "not-required-checks"):
            self.assertTrue(any(fnmatch.fnmatchcase(f".github/{name}.txt", pattern) for pattern in check_limits.GATES), name)


if __name__ == "__main__":
    unittest.main()
