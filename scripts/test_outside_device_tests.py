import ast
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

import yaml

import outside_device_tests as outside

ROOT = pathlib.Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "outside_device_tests.py"
WORKFLOW = ".github/workflows/check.yml"
# The jobs that build the app for the device tests and run them.
JOBS = ("device-build", "device")


def files() -> list[str]:
    listed = subprocess.run(["git", "ls-files", "-z"], cwd=ROOT, check=True, capture_output=True, text=True).stdout.split("\0")
    return [path for path in listed if path and (ROOT / path).is_file()]


def jobs() -> dict:
    return yaml.safe_load((ROOT / WORKFLOW).read_text(encoding="utf-8"))["jobs"]


def without_comments(path: str) -> str:
    """The text of a file without its comments, which name many files that it does not read."""
    text = (ROOT / path).read_text(encoding="utf-8", errors="replace")
    if path.endswith(".py"):
        tree = ast.parse(text)
        for node in ast.walk(tree):
            if isinstance(node, (ast.Module, ast.FunctionDef, ast.ClassDef)) and ast.get_docstring(node) is not None:
                node.body[0] = ast.Pass()
        return ast.unparse(tree)
    if path.endswith(".kts"):
        text = re.sub(r"/\*.*?\*/", "", text, flags=re.DOTALL)
    return "\n".join(line for line in text.splitlines() if not line.lstrip().startswith("//" if path.endswith(".kts") else "#"))


def read_by_the_device_jobs() -> set[str]:
    """Every file of the project that the device jobs start or read by its name, from the steps of the jobs through the actions and the scripts, and the build
    files of Gradle. A file counts when the text names it, so there can be some more than the jobs read."""
    every = [path for path in files() if path.startswith((".github/", "scripts/", "docs/")) or "/" not in path]
    texts = {WORKFLOW: yaml.safe_dump({key: jobs()[key] for key in JOBS}, width=10_000)}
    texts.update((path, without_comments(path)) for path in files() if path.endswith((".gradle.kts", "gradlew")))
    waiting = list(texts)
    while waiting:
        text = texts[waiting.pop()]
        for path in every:
            name = path.split("/")[-2] if path.endswith("/action.yml") else path.split("/")[-1]
            module = rf"|\b(?:import|from) {re.escape(name[:-3])}\b" if name.endswith(".py") else ""
            folder = rf"|{re.escape(path.rsplit('/', 1)[0])}/\*" if "/" in path else ""
            if path not in texts and re.search(rf"(?<![\w.-]){re.escape(name)}(?![\w-]){module}{folder}", text):
                # The list names files because the jobs do not read them.
                texts[path] = without_comments(path) if path != outside.LIST else ""
                waiting.append(path)
    return set(texts)


class ListOfTheFiles(unittest.TestCase):
    """.github/outside-device-tests.txt names files that no device job reads, and only such files."""

    def setUp(self):
        self.outside = outside.Outside((ROOT / outside.LIST).read_text(encoding="utf-8"))

    def test_a_device_job_deletes_the_files_right_after_it_has_taken_the_code(self):
        deletes = "python3 scripts/outside_device_tests.py remove"
        self.assertEqual(sorted(JOBS), sorted(key for key, job in jobs().items() if deletes in str(job)))
        for key in JOBS:
            take, delete, *_ = jobs()[key]["steps"]
            self.assertTrue(take["uses"].startswith("actions/checkout@"), key)
            self.assertEqual({"name", "run"}, set(delete), "The step has no condition and no way to go on after a failure")
            self.assertEqual(deletes, delete["run"], key)

    def test_no_listed_file_is_named_in_what_the_device_jobs_read(self):
        read = read_by_the_device_jobs()
        # The way through the actions, the scripts and the build files leads to these. Without them the test would find nothing.
        for path in (".github/actions/run-on-emulator/action.yml", ".github/actions/build-cache/action.yml", ".github/time-budgets.json", "VERSION", "LICENSE",
                     "docs/licenses/Apache-2.0.txt", "scripts/run_device_tests.sh", "scripts/run_tests_with_adb.py", "scripts/failed_tests.py", "scripts/outside_app.sh", "scripts/fix_avd_target.sh",
                     "scripts/watch_standin/Listener.java", "scripts/build_cache_handoff.py", "scripts/gradle_with_retry.sh", outside.LIST):
            self.assertIn(path, read)
        self.assertEqual([], sorted(path for path in read if self.outside.covers(path)))

    def test_no_place_of_the_app_of_its_build_or_of_the_decision_is_listed(self):
        never = ("app/", "core/", "lint-rules/", "config/", "gradle", ".github/actions/", "docs/licenses/", "scripts/device_", "scripts/run_", "scripts/outside_")
        exact = (".editorconfig", ".gitattributes", ".gitignore", "LICENSE", "NOTICE", "VERSION", "build.gradle.kts", "settings.gradle.kts", outside.LIST, WORKFLOW,
                 ".github/limits.json", ".github/required-checks.txt", ".github/time-budgets.json", "scripts/check_job_times.py", "scripts/check_limits.py",
                 "scripts/check_test_times.py", "scripts/limits.tsv")
        for path in files():
            if path.startswith(never) or path in exact:
                self.assertFalse(self.outside.covers(path), path)
        # Files that do not exist today are no part of the list either, whatever they are called.
        for path in ("new.txt", "new/page.md", "scripts/new.py", "scripts/new/test_new.py", "docs/new.md", ".github/new.json", ".github/workflows/new.yml",
                     "a/CHANGELOG.md"):
            self.assertFalse(self.outside.covers(path), path)

    def test_every_line_names_a_file_of_the_project(self):
        every = files()
        for path in self.outside.entries:
            alone = outside.Outside(f"{path} | reason")
            self.assertTrue([file for file in every if alone.covers(file)], f"{path} names no file and can go")


class Reader(unittest.TestCase):
    def test_a_path_covers_a_file_a_folder_or_a_name_with_a_gap(self):
        listed = outside.Outside("# A comment\n\nREADME.md | Text\ndocs/pages/ | Texts\nscripts/test_*.py | Tests\n")
        for path in ("README.md", "docs/pages/one.md", "docs/pages/deep/two.md", "scripts/test_a.py", "scripts/test_.py"):
            self.assertTrue(listed.covers(path), path)
        for path in ("README.md/x", "aREADME.md", "READMEXmd", "docs/README.md", "docs/pages", "docs/pages/", "docs/pagesx/one.md", "x/docs/pages/one.md",
                     "scripts/test_a.pyc", "scripts/test_a/b.py", "scripts/a_test_b.py", "# A comment", ""):
            self.assertFalse(listed.covers(path), path)

    def test_a_line_that_is_no_path_with_a_reason_stops_the_reader(self):
        for line in ("README.md", "README.md | ", " | reason", "/README.md | reason", "../x | reason", "a/../b | reason", "a//b | reason", "* | reason",
                     "*/ | reason", "app/* | reason", "/ | reason", "./a | reason", " a | reason", "a | one\na | two"):
            with self.assertRaises(ValueError, msg=line):
                outside.Outside(line)

    def test_the_files_of_the_list_are_deleted_and_no_other(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            kept = ["app/README.md", "scripts/limit.sh", "scripts/outside_device_tests.py", outside.LIST]
            gone = ["README.md", "docs/a b.md", "docs/deep/new\nline.md"]
            for path in [*kept, *gone, "docs/not-in-git.md"]:
                (root / path).parent.mkdir(parents=True, exist_ok=True)
                (root / path).write_text("text")
            shutil.copy(SCRIPT, root / "scripts")
            (root / outside.LIST).write_text("README.md | Text\ndocs/ | Texts\n")
            git = ["git", "-c", "init.defaultBranch=main", "-c", "core.excludesFile="]
            subprocess.run([*git, "init", "-q"], cwd=root, check=True)
            subprocess.run([*git, "add", "--", *kept, *gone], cwd=root, check=True)

            def start(*arguments: str) -> subprocess.CompletedProcess:
                command = [sys.executable, "scripts/outside_device_tests.py", *arguments]
                return subprocess.run(command, cwd=root, env={**os.environ, "PYTHONDONTWRITEBYTECODE": "1"}, capture_output=True, text=True)

            def left() -> list[str]:
                return sorted(str(path.relative_to(root)) for path in root.rglob("*") if path.is_file() and ".git/" not in f"{path}")

            # The word is asked for, so that the script is not started by mistake in a folder with work in it.
            self.assertEqual(2, start().returncode)
            self.assertEqual(sorted([*kept, *gone, "docs/not-in-git.md"]), left())
            done = start("remove")
            self.assertEqual(0, done.returncode, done.stderr)
            self.assertIn("3 files", done.stdout)
            self.assertEqual(sorted([*kept, "docs/not-in-git.md"]), left())


if __name__ == "__main__":
    unittest.main()
