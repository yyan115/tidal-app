import os
import pathlib
import shutil
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parent / "script_tests.sh"

CLEAN = """import shutil, tempfile, unittest
class Clean(unittest.TestCase):
    def test_it_removes_its_folder(self):
        folder = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, folder, True)
"""
LEAVES_A_FOLDER = """import pathlib, tempfile, unittest
class Leaves(unittest.TestCase):
    def test_it_keeps_its_folder(self):
        (pathlib.Path(tempfile.mkdtemp()) / "budgets.json").write_text("{}")
"""
FAILS = """import unittest
class Fails(unittest.TestCase):
    def test_it_fails(self):
        self.assertEqual(1, 2)
"""
# The file ends by itself before its test class is read, with the exit code of a pass.
ENDS_BEFORE_ITS_TESTS = """import os
os._exit(0)
import unittest
class Never(unittest.TestCase):
    def test_it_never_runs(self):
        self.assertEqual(1, 2)
"""
CALLS_ADB = """import os, subprocess, unittest
class Calls(unittest.TestCase):
    def test_it_asks_for_the_devices(self):
        subprocess.run(["adb", "devices", "-l"], env=os.environ | ADDED)
"""
# The test passes only while the test of the other file runs: each waits for the mark that the other one sets.
WAITS_FOR_THE_OTHER_FILE = """import pathlib, tempfile, time, unittest
class Waits(unittest.TestCase):
    def test_the_other_file_runs_at_the_same_time(self):
        folder = pathlib.Path(tempfile.gettempdir())
        mine, other = folder / "here-MINE", folder / "here-OTHER"
        mine.write_text("")
        self.addCleanup(lambda: mine.unlink(missing_ok=True))
        end = time.monotonic() + 30
        while not other.exists() and time.monotonic() < end:
            time.sleep(0.05)
        self.assertTrue(other.exists(), "the other file did not run at the same time")
        time.sleep(1)
"""


class ScriptTests(unittest.TestCase):
    """The script runs stand-ins for the tests of the scripts, which each test writes into a folder."""

    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)

    def run_with(self, project: pathlib.Path | None = None, **tests: str) -> subprocess.CompletedProcess:
        for name, text in tests.items():
            (self.folder / f"test_{name}.py").write_text(text)
        return subprocess.run([str(SCRIPT), str(self.folder)], capture_output=True, text=True, cwd=project or self.folder)

    def test_tests_that_remove_what_they_make_pass(self):
        done = self.run_with(clean=CLEAN)
        self.assertEqual(done.returncode, 0, done.stdout + done.stderr)

    def test_a_test_that_leaves_a_folder_fails_the_run_and_the_folder_is_shown(self):
        done = self.run_with(clean=CLEAN, leaves=LEAVES_A_FOLDER)
        self.assertEqual(done.returncode, 1, done.stdout + done.stderr)
        self.assertIn("left 1 files or folders in the temporary folder", done.stdout)
        self.assertIn("budgets.json", done.stdout)

    def test_a_test_that_calls_the_adb_of_the_computer_fails_the_run_and_is_named(self):
        done = self.run_with(clean=CLEAN, calls=CALLS_ADB.replace("ADDED", "{}"))
        self.assertEqual(done.returncode, 1, done.stdout + done.stderr)
        self.assertIn("called the adb or the gh of the computer", done.stdout)
        self.assertIn("test_calls.py: adb devices -l", done.stdout)

    def test_a_test_that_calls_the_gh_of_the_computer_fails_the_run_and_is_named(self):
        done = self.run_with(calls=CALLS_ADB.replace("ADDED", "{}").replace('["adb", "devices", "-l"]', '["gh", "api", "user"]'))
        self.assertEqual(done.returncode, 1, done.stdout + done.stderr)
        self.assertIn("test_calls.py: gh api user", done.stdout)

    def test_a_test_that_leaves_a_file_in_the_project_fails_the_run_and_the_file_is_named(self):
        project = self.folder / "project"
        project.mkdir()
        subprocess.run(["git", "init", "-q"], cwd=project, check=True)
        (project / ".gitignore").write_text("*.log\n")
        (project / "there-before.txt").write_text("")
        writes = "import pathlib, unittest\nclass Writes(unittest.TestCase):\n    def test_it_writes(self):\n        pathlib.Path('NAME').write_text('')\n"
        done = self.run_with(project, writes=writes.replace("NAME", "ignored.log"))
        self.assertEqual(done.returncode, 0, done.stdout + done.stderr)
        done = self.run_with(project, writes=writes.replace("NAME", "device-id"))
        self.assertEqual(done.returncode, 1, done.stdout + done.stderr)
        self.assertIn("left new files in the project. A test writes into a temporary folder.\ndevice-id\n", done.stdout)

    def test_a_test_with_a_stand_in_for_adb_passes(self):
        stand_in = self.folder / "stand-in"
        stand_in.mkdir()
        (stand_in / "adb").write_text("#!/bin/sh\necho 'List of devices attached'\n")
        (stand_in / "adb").chmod(0o755)
        done = self.run_with(calls=CALLS_ADB.replace("ADDED", f"{{'PATH': '{stand_in}:' + os.environ['PATH']}}"))
        self.assertEqual(done.returncode, 0, done.stdout + done.stderr)

    def test_a_failed_test_fails_the_run(self):
        done = self.run_with(clean=CLEAN, fails=FAILS)
        self.assertNotEqual(done.returncode, 0)
        self.assertNotIn("temporary folder", done.stdout)

    def test_the_tests_of_all_files_are_counted_together(self):
        done = self.run_with(clean=CLEAN, other=CLEAN.replace("class Clean", "class Other"))
        self.assertEqual(done.returncode, 0, done.stdout + done.stderr)
        self.assertIn("Ran 2 tests of 2 files", done.stdout)
        self.assertIn("\nOK\n", done.stdout)

    def test_a_failed_file_is_named_with_its_output_and_the_other_files_still_run(self):
        done = self.run_with(clean=CLEAN, fails=FAILS)
        self.assertIn("::error::test_fails.py failed", done.stdout)
        self.assertIn("AssertionError: 1 != 2", done.stdout)
        self.assertIn("Ran 2 tests of 2 files", done.stdout)
        self.assertNotIn("\nOK\n", done.stdout)

    def test_a_file_that_is_no_python_fails_the_run(self):
        done = self.run_with(clean=CLEAN, broken="def (:\n")
        self.assertEqual(done.returncode, 1, done.stdout + done.stderr)
        self.assertIn("::error::test_broken.py failed", done.stdout)

    def test_a_file_that_ends_before_its_tests_run_fails_the_run(self):
        done = self.run_with(clean=CLEAN, early=ENDS_BEFORE_ITS_TESTS)
        self.assertEqual(done.returncode, 1, done.stdout + done.stderr)
        self.assertIn("::error::test_early.py ran no test", done.stdout)

    def test_a_folder_without_a_test_file_fails_the_run(self):
        done = self.run_with()
        self.assertEqual(done.returncode, 1, done.stdout + done.stderr)
        self.assertIn("No test file", done.stdout)

    @unittest.skipIf((os.cpu_count() or 1) < 2, "A computer with one processor runs one file at a time")
    def test_the_files_run_side_by_side(self):
        first = WAITS_FOR_THE_OTHER_FILE.replace("MINE", "first").replace("OTHER", "second")
        second = WAITS_FOR_THE_OTHER_FILE.replace("MINE", "second").replace("OTHER", "first")
        done = self.run_with(first=first, second=second)
        self.assertEqual(done.returncode, 0, done.stdout + done.stderr)

    def test_the_check_runs_the_tests_of_the_scripts_through_this_script(self):
        workflow = (SCRIPT.parent.parent / ".github" / "workflows" / "check.yml").read_text()
        self.assertIn("- run: scripts/script_tests.sh\n", workflow)
        self.assertNotIn("unittest discover", workflow)


if __name__ == "__main__":
    unittest.main()
