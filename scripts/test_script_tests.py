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


class ScriptTests(unittest.TestCase):
    """The script runs stand-ins for the tests of the scripts, which each test writes into a folder."""

    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)

    def run_with(self, **tests: str) -> subprocess.CompletedProcess:
        for name, text in tests.items():
            (self.folder / f"test_{name}.py").write_text(text)
        return subprocess.run([str(SCRIPT), str(self.folder)], capture_output=True, text=True)

    def test_tests_that_remove_what_they_make_pass(self):
        done = self.run_with(clean=CLEAN)
        self.assertEqual(done.returncode, 0, done.stdout + done.stderr)

    def test_a_test_that_leaves_a_folder_fails_the_run_and_the_folder_is_shown(self):
        done = self.run_with(clean=CLEAN, leaves=LEAVES_A_FOLDER)
        self.assertEqual(done.returncode, 1, done.stdout + done.stderr)
        self.assertIn("left 1 files or folders in the temporary folder", done.stdout)
        self.assertIn("budgets.json", done.stdout)

    def test_a_failed_test_fails_the_run(self):
        done = self.run_with(clean=CLEAN, fails=FAILS)
        self.assertNotEqual(done.returncode, 0)
        self.assertNotIn("temporary folder", done.stdout)

    def test_the_check_runs_the_tests_of_the_scripts_through_this_script(self):
        workflow = (SCRIPT.parent.parent / ".github" / "workflows" / "check.yml").read_text()
        self.assertIn("- run: scripts/script_tests.sh\n", workflow)
        self.assertNotIn("unittest discover", workflow)


if __name__ == "__main__":
    unittest.main()
