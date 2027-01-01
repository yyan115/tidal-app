import contextlib
import io
import pathlib
import re
import shutil
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
import split_unit_tests  # noqa: E402

LIST = ROOT / "app" / "unit-test-parts.txt"
BUILD = ROOT / "app" / "build.gradle.kts"


def report(folder: pathlib.Path, times: dict[str, int]) -> None:
    """The index of the report of Gradle for the unit tests of the app, with the time of each class in milliseconds."""
    rows = "".join(f'<tr><td><a href="x/index.html">{name}</a></td><td class="path">io.github.yyan115.opentune.{name}</td>\n<td>1</td> <td>0</td> <td>0</td>\n'
                   f'<td data-sort-value="{milliseconds}">{milliseconds / 1000}s</td></tr>' for name, milliseconds in times.items())
    target = folder / "app/build/reports/tests/testDebugUnitTest/index.html"
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(f"<table>{rows}</table>", encoding="utf-8")


def listed() -> list[str]:
    return [line for line in LIST.read_text(encoding="utf-8").splitlines() if line and not line.startswith("#")]


class Split(unittest.TestCase):
    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)

    def run_script(self, *folders: str) -> tuple[int, str]:
        with contextlib.redirect_stdout(io.StringIO()) as out, contextlib.redirect_stderr(io.StringIO()):
            code = split_unit_tests.main(list(folders))
        return code, out.getvalue()

    def test_each_class_goes_to_the_job_that_has_the_least_time_so_far(self):
        times = dict(zip("abcdefg", (100.0, 90.0, 80.0, 30.0, 20.0, 10.0, 10.0)))
        parts = split_unit_tests.split(times)
        self.assertEqual({"a": 1, "b": 2, "c": 3, "d": 3, "e": 2, "f": 1, "g": 1}, parts)
        # The first job runs every class that the file does not name.
        self.assertEqual(["2 b", "2 e", "3 c", "3 d"], split_unit_tests.listed(parts))
        self.assertEqual(set(split_unit_tests.PARTS), set(parts.values()))

    def test_the_times_of_several_reports_are_the_mean_of_each_class(self):
        report(self.folder / "one", {"ATest": 1000, "BTest": 3000})
        report(self.folder / "two", {"ATest": 3000})
        self.assertEqual({"io.github.yyan115.opentune.ATest": 2.0, "io.github.yyan115.opentune.BTest": 3.0},
                         split_unit_tests.read_times([self.folder / "one", self.folder / "two"]))
        code, text = self.run_script(str(self.folder))
        self.assertEqual(0, code)
        self.assertEqual(["2 io.github.yyan115.opentune.ATest"], [line for line in text.splitlines() if not line.startswith("#")])

    def test_a_folder_without_a_report_and_a_call_without_a_folder_are_refused(self):
        self.assertEqual(1, self.run_script(str(self.folder))[0])
        self.assertEqual(2, self.run_script()[0])

    def test_the_file_of_the_repository_names_classes_that_exist_each_once_and_in_order(self):
        lines = listed()
        parts = split_unit_tests.read_parts(LIST)
        self.assertEqual(split_unit_tests.listed(parts), lines)
        self.assertEqual(len(lines), len(parts), "A class is named twice")
        self.assertEqual(set(split_unit_tests.PARTS[1:]), set(parts.values()))
        sources = ROOT / "app" / "src" / "test" / "kotlin"
        every = "".join(path.read_text(encoding="utf-8") for path in sources.rglob("*.kt"))
        missing = [name for name in parts if not re.search(rf"(?m)^(?:internal )?class {name.rsplit('.', 1)[1]}\b", every)]
        self.assertEqual([], missing)

    def test_the_build_leaves_out_of_the_first_job_what_it_gives_to_the_others(self):
        build = BUILD.read_text(encoding="utf-8")
        self.assertIn('fileContents(layout.projectDirectory.file("unit-test-parts.txt"))', build)
        # One list for every job, so that every class runs in one of them.
        self.assertIn('parts.keys.forEach { test.filter.excludeTestsMatching(it) }', build)
        self.assertIn('parts.filterValues { it == unitTestPart }.keys', build)
        numbers = ", ".join(f'"{part}"' for part in split_unit_tests.PARTS)
        self.assertIn(f"unitTestPart == null || unitTestPart in listOf({numbers})", build)


if __name__ == "__main__":
    unittest.main()
