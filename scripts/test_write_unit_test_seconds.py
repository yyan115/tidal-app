import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

FOLDER = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(FOLDER))
import changed_tests  # noqa: E402

CORE = "core:io.A#"


class Rows(unittest.TestCase):
    """A repository with a test class of plain tests, and the folders of runs that the script reads."""

    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        tests = "".join(f"    @Test fun {name}() = Unit\n" for name in ("many", "one", "quick", "never", "kept"))
        self.write("core/src/test/kotlin/A.kt", f"package io\n\nimport org.junit.Test\n\nclass A {{\n{tests}}}\n")
        self.file = self.write("times.tsv", f"# A comment\ntest\tseconds\n{CORE}gone\t9\n{CORE}kept\t40\n{CORE}many\t4\n")

    def write(self, path: str, text: str) -> pathlib.Path:
        target = self.folder / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8")
        return target

    def results(self, run: str, cases: list[tuple[str, float]]) -> None:
        lines = "".join(f'<testcase classname="io.A" name="{name}" time="{seconds}"/>' for name, seconds in cases)
        self.write(f"{run}/core/build/test-results/test/TEST-io.A.xml", f"<testsuite>{lines}</testsuite>")

    def page(self, run: str, tests: list[tuple[str, int]]) -> None:
        lines = "".join(f'<td class="path" hidden="">{name}</td>\n<td>1</td>\n<td>0</td>\n<td>0</td>\n<td data-sort-value="{time}">'
                        for name, time in tests)
        self.write(f"{run}/core/build/reports/tests/test/io.A/index.html", lines)

    def run_script(self, *folders: str) -> subprocess.CompletedProcess:
        return subprocess.run([sys.executable, str(FOLDER / "write_unit_test_seconds.py"), "--file", str(self.file), *folders], cwd=self.folder,
                              capture_output=True, text=True)

    def test_a_test_counts_its_longest_runs_of_many_and_else_fifty_single_ones(self):
        self.results("first", [("many", 0.2), ("many", 0.4)])
        self.results("second", [("many", 0.1)])
        for run, time in (("third", 100), ("fourth", 300), ("fifth", 900)):
            self.page(run, [("many", 8000), ("one", time), ("quick", 1), ("kept", 1)])
        done = self.run_script("first", "second", "third", "fourth", "fifth")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        # many took 0.3 s for one run in the first folder. quick takes what a plain test is guessed to take, so it has no row.
        self.assertEqual({f"{CORE}many": 15, f"{CORE}one": 15, f"{CORE}kept": 40}, changed_tests.read_seconds(self.file))
        self.assertEqual("# A comment", self.file.read_text(encoding="utf-8").splitlines()[0])

    def test_folders_without_a_time_leave_the_file_as_it_is(self):
        before = self.file.read_text(encoding="utf-8")
        done = self.run_script("nothing")
        self.assertEqual(1, done.returncode)
        self.assertIn("no time of a unit test", done.stdout)
        self.assertEqual(before, self.file.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
