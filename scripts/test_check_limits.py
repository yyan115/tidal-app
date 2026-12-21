import copy
import json
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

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
     "subject": "test"},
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

    def check(self, base: str | None = None, merged: str = "HEAD"):
        """Commits the change and runs the check with the base and the merge. The last commit is the merge, as for a branch that has the base."""
        self.commit("change")
        return subprocess.run([sys.executable, str(SCRIPT), base or self.base, merged], cwd=self.folder, env=ENVIRONMENT, capture_output=True, text=True)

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

    def test_a_new_value_is_allowed_and_named(self):
        self.budgets["job_minutes"]["New job"] = 99
        self.budgets["tests"]["a.New#test"] = {"seconds": 500, "reason": "test"}
        done = self.check()
        self.passes(done)
        self.assertIn("Time of a job in minutes, New job is new, with 99.", done.stdout)
        self.assertIn("a.New#test is new, with 500.", done.stdout)

    def test_a_new_limit_in_a_new_file_is_allowed(self):
        self.registry["limits"].append({"name": "Coverage in percent", "file": "coverage.json", "path": ["floor"], "direction": "up"})
        self.files["coverage.json"] = text({"floor": 50})
        self.passes(self.check())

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
        # The numbers are the budgets of the jobs and of the tests, the two budgets of the checks, and the budget of the whole run of each other workflow.
        self.assertEqual(len(budgets["job_minutes"]) + len(budgets["tests"]) + 2 + len(budgets["workflows"]), len([key for key in found if key[0] == BUDGETS_FILE]))
        self.assertTrue(times)
        floor = [value for (file, name, _), value in found.items() if file == BUILD_FILE and name == "Mutation score in percent"]
        self.assertEqual(1, len(floor))
        self.assertIn(f'"--mutationThreshold" to "{int(floor[0])}"', (ROOT / BUILD_FILE).read_text(encoding="utf-8"))

    def test_directions_are_down_for_time_limits_and_up_for_floors(self):
        entries, _ = check_limits.load(Folder(), strict=True)
        directions = {entry["file"]: set() for entry in entries.values()}
        for entry in entries.values():
            directions[entry["file"]].add(entry["direction"])
        detekt = {f"config/detekt/{name}.yml": {"down"} for name in ("main", "composables", "tests")}
        self.assertEqual({BUDGETS_FILE: {"down"}, BUILD_FILE: {"up"}, "app/build.gradle.kts": {"up"}, **detekt}, directions)

    def test_the_size_limit_of_a_pull_request_is_not_in_the_registry(self):
        entries, _ = check_limits.load(Folder(), strict=True)
        self.assertNotIn(".github/change-size.json", [entry["file"] for entry in entries.values()])

    def test_the_budget_of_every_job_names_a_job_of_the_workflow_and_the_reverse(self):
        budgets = json.loads((ROOT / BUDGETS_FILE).read_text(encoding="utf-8"))
        self.assertEqual(set(budgets["job_minutes"]), Folder().jobs())


if __name__ == "__main__":
    unittest.main()
