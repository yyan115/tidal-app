import json
import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

FOLDER = pathlib.Path(__file__).resolve().parent
ROOT = FOLDER.parent
SCRIPT = FOLDER / "check_test_strategy.py"
sys.path.insert(0, str(FOLDER))
import check_limits  # noqa: E402
import check_test_strategy  # noqa: E402

EIGHT = check_test_strategy.CHARACTERISTICS


class Repository:
    """A small repository with two Kotlin files of the main code, two classes of tests, a script, a build file and a document that passes the check.
    A test changes one thing and expects the problem that belongs to it."""

    def __init__(self, case: unittest.TestCase):
        self.root = pathlib.Path(tempfile.mkdtemp())
        case.addCleanup(shutil.rmtree, self.root, True)
        package = "kotlin/io/github/yyan115/opentune"
        self.write(f"core/src/main/{package}/core/Alpha.kt", "class Alpha\n")
        self.write(f"app/src/main/{package}/ui/Beta.kt", "class Beta\n")
        self.write(f"core/src/test/{package}/core/AlphaTest.kt", "class AlphaTest\n")
        self.write(f"app/src/androidTest/{package}/BetaTest.kt", "class BetaTest\n")
        self.write("scripts/check.sh", "echo check\n")
        self.write("build.gradle.kts", 'val mutationThreshold = "71"\n')
        self.parts = [
            ["Alpha", "core/Alpha.kt", "AlphaTest", "AlphaTest", "not applicable: no request", "not applicable: no screen", "mutation-core"],
            ["Beta", "ui/Beta.kt", "BetaTest", "gap: no test cuts the network, AlphaTest covers the rest", "not applicable: no request", "scripts/check.sh", "mutation-core"],
        ]
        self.characteristics = [[name, "AlphaTest", "none"] for name in EIGHT]
        self.characteristics[0][2] = "gap: the device tests are not measured"
        self.checks = [["mutation-core", "Mutation tests of the core module", "build.gradle.kts", "mutationThreshold"]]
        self.registered = "2"
        self.document()

    def write(self, path: str, text: str) -> None:
        file = self.root / path
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(text, encoding="utf-8")

    @staticmethod
    def table(columns: tuple[str, ...], rows: list[list[str]]) -> str:
        lines = ["| " + " | ".join(columns) + " |", "| " + " | ".join("---" for _ in columns) + " |"]
        return "\n".join(lines + ["| " + " | ".join(row) + " |" for row in rows])

    def document(self) -> None:
        columns = check_test_strategy.COLUMNS
        self.write(
            check_test_strategy.DOCUMENT,
            f"# Test strategy\n\n## Parts\n\n{self.table(columns['Parts'], self.parts)}\n\n"
            f"## Quality characteristics\n\n{self.table(columns['Quality characteristics'], self.characteristics)}\n\n"
            f"## Checks\n\n{self.table(columns['Checks'], self.checks)}\n\n## Gaps\n\nRegistered gaps: {self.registered}\n",
        )

    def found(self) -> list[str]:
        self.document()
        return check_test_strategy.problems(self.root)[0]


class TheCheck(unittest.TestCase):
    def setUp(self):
        self.repository = Repository(self)

    def fails(self, *words: str) -> None:
        """The check finds one problem only, and its message holds every one of the words."""
        found = self.repository.found()
        self.assertEqual(1, len(found), found)
        for word in words:
            self.assertIn(word, found[0])

    def test_a_table_in_order_passes(self):
        self.assertEqual([], self.repository.found())
        self.assertEqual(2, check_test_strategy.problems(self.repository.root)[1])

    def test_a_source_file_that_belongs_to_no_row_fails(self):
        self.repository.write("core/src/main/kotlin/io/github/yyan115/opentune/core/Gamma.kt", "class Gamma\n")
        self.fails("Gamma.kt", "belongs to no row")

    def test_a_source_file_outside_the_package_needs_a_row_too(self):
        self.repository.write("app/src/main/java/Delta.kt", "class Delta\n")
        self.fails("app/src/main/java/Delta.kt", "belongs to no row")

    def test_a_source_file_that_belongs_to_two_rows_fails(self):
        self.repository.parts[1][1] = "ui/Beta.kt, core/Alpha.kt"
        self.fails("core/src/main", "Alpha.kt", "belongs to 2 rows", "Alpha, Beta")

    def test_a_pattern_with_a_star_takes_every_file_that_it_matches(self):
        self.repository.write("core/src/main/kotlin/io/github/yyan115/opentune/core/AlphaTwo.kt", "class AlphaTwo\n")
        self.repository.parts[0][1] = "core/Alpha*.kt"
        self.assertEqual([], self.repository.found())

    def test_a_row_that_matches_no_file_fails(self):
        self.repository.parts[1][1] = "ui/Beta.kt, ui/Gone.kt"
        self.fails("Beta", "ui/Gone.kt", "matches no Kotlin file")

    def test_a_row_that_names_no_file_fails(self):
        self.repository.parts[1][1] = ""
        found = self.repository.found()
        self.assertTrue(any("names no file" in line for line in found), found)
        self.assertTrue(any("ui/Beta.kt: belongs to no row" in line for line in found), found)

    def test_a_cell_that_names_a_test_class_that_does_not_exist_fails(self):
        self.repository.parts[0][2] = "AlphaTest, GoneTest"
        self.fails("column Logic", "GoneTest", "in none of the tests")

    def test_a_class_that_is_named_in_the_words_of_a_gap_has_to_exist(self):
        self.repository.parts[1][3] = "gap: no test cuts the network, GoneTest covers the rest"
        self.fails("column Interruptions", "GoneTest")

    def test_a_cell_that_names_a_script_that_does_not_exist_fails(self):
        self.repository.parts[1][5] = "scripts/gone.sh"
        self.fails("column Screens", "scripts/gone.sh", "does not exist")

    def test_a_script_in_the_words_of_a_reason_has_to_exist(self):
        self.repository.parts[0][4] = "not applicable: scripts/gone.sh checks it"
        self.fails("column TIDAL match", "scripts/gone.sh")

    def test_a_cell_that_names_a_check_that_is_not_defined_fails(self):
        self.repository.parts[0][6] = "mutation-core, coverage-core"
        self.fails("column Test quality", "coverage-core", "does not define")

    def test_a_check_whose_marker_is_gone_fails(self):
        self.repository.write("build.gradle.kts", "val other = 1\n")
        self.fails("mutation-core", "build.gradle.kts", "mutationThreshold")

    def test_a_check_whose_file_is_gone_fails(self):
        self.repository.checks[0][2] = "gone.kts"
        self.fails("mutation-core", "gone.kts", "does not exist")

    def test_a_cell_that_is_empty_fails(self):
        for row, column in ((0, 2), (1, 5), (1, 6)):
            with self.subTest(row=row, column=column):
                self.setUp()
                self.repository.parts[row][column] = ""
                self.fails("is empty", check_test_strategy.COLUMNS["Parts"][column])

    def test_a_cell_of_the_characteristics_that_is_empty_fails(self):
        self.repository.characteristics[3][1] = ""
        self.fails("Usability", "Covered by", "is empty")

    def test_a_reason_or_a_gap_without_words_fails(self):
        for cell in ("gap:", "not applicable:  "):
            with self.subTest(cell=cell):
                self.setUp()
                self.repository.parts[0][3] = cell
                found = self.repository.found()
                self.assertTrue(any("gives no words" in line for line in found), found)

    def test_a_name_that_is_no_test_no_file_and_no_check_fails(self):
        self.repository.parts[0][2] = "AlphaTest and more"
        self.fails("column Logic", "is no test class, no file and no check")

    def test_a_characteristic_that_is_missing_fails(self):
        del self.repository.characteristics[4]
        self.fails("Reliability", "has no row")

    def test_a_row_that_names_another_characteristic_fails(self):
        self.repository.characteristics[7][0] = "Safety"
        found = self.repository.found()
        self.assertTrue(any("'Safety' is not one of the eight" in line for line in found), found)
        self.assertTrue(any("Portability" in line and "has no row" in line for line in found), found)

    def test_a_characteristic_that_has_two_rows_fails(self):
        self.repository.characteristics.append(["Security", "AlphaTest", "none"])
        self.fails("Security", "two rows")

    def test_the_gap_column_holds_none_or_a_gap(self):
        self.repository.characteristics[2][2] = "AlphaTest"
        self.fails("Compatibility", "column Gap", "must be 'none'")

    def test_more_gaps_than_registered_fails(self):
        self.repository.parts[0][4] = "gap: nothing reads a real answer"
        self.fails("hold 3 gaps", "registers 2", "not allowed")

    def test_a_gap_in_the_table_of_characteristics_counts(self):
        self.repository.characteristics[5][2] = "gap: nothing tests it"
        self.fails("hold 3 gaps", "registers 2")

    def test_fewer_gaps_than_registered_fails(self):
        self.repository.parts[1][3] = "BetaTest"
        self.fails("hold 1 gap ", "registers 2", "Lower the number")

    def test_the_registered_number_has_to_be_in_the_file_once(self):
        self.repository.registered = "2\n\nRegistered gaps: 2"
        self.fails("needs one line", "has 2")

    def test_a_table_with_other_columns_fails(self):
        self.repository.write(
            check_test_strategy.DOCUMENT,
            (self.repository.root / check_test_strategy.DOCUMENT).read_text(encoding="utf-8").replace("| Interruptions |", "| Cuts |"),
        )
        found = check_test_strategy.problems(self.repository.root)[0]
        self.assertEqual(1, len([line for line in found if "the columns of 'Parts' must be" in line]), found)

    def test_a_missing_document_fails(self):
        (self.repository.root / check_test_strategy.DOCUMENT).unlink()
        self.assertEqual(["docs/test-strategy.md is missing."], check_test_strategy.problems(self.repository.root)[0])


class TheCommand(unittest.TestCase):
    def run_in(self, root: pathlib.Path) -> subprocess.CompletedProcess:
        return subprocess.run([sys.executable, str(SCRIPT), str(root)], capture_output=True, text=True)

    def test_the_exit_code_is_0_for_a_table_in_order_and_1_for_a_problem(self):
        repository = Repository(self)
        done = self.run_in(repository.root)
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("holds 2 gaps as registered", done.stdout)
        repository.write("core/src/main/kotlin/io/github/yyan115/opentune/core/Gamma.kt", "class Gamma\n")
        done = self.run_in(repository.root)
        self.assertEqual(1, done.returncode)
        self.assertIn("::error::core/src/main/kotlin/io/github/yyan115/opentune/core/Gamma.kt: belongs to no row", done.stdout)

    def test_too_many_arguments_are_refused(self):
        done = subprocess.run([sys.executable, str(SCRIPT), "a", "b"], capture_output=True, text=True)
        self.assertEqual(2, done.returncode)


class TheTableOfThisRepository(unittest.TestCase):
    """The rule test of the repository. A new Kotlin file without a row, a name that is gone from the tests and a gap that the number does not
    hold fail the job Release scripts."""

    def test_the_table_is_in_order(self):
        found, _ = check_test_strategy.problems(ROOT)
        self.assertEqual([], found)

    def test_the_check_sees_the_files_of_the_main_code(self):
        files = check_test_strategy.source_files(ROOT)
        self.assertGreater(len(files), 100)
        self.assertEqual(len(files), len({path for path, _ in files}))
        self.assertTrue(any(path.startswith("core/src/main/") for path, _ in files))
        self.assertTrue(any(path.startswith("app/src/main/") for path, _ in files))

    def test_the_number_of_gaps_is_registered_and_may_only_go_down(self):
        entries = [entry for entry in json.loads((ROOT / ".github" / "limits.json").read_text(encoding="utf-8"))["limits"] if entry["file"] == "docs/test-strategy.md"]
        self.assertEqual(1, len(entries))
        self.assertEqual("down", entries[0]["direction"])
        registered = check_limits.values(entries[0], (ROOT / check_test_strategy.DOCUMENT).read_text(encoding="utf-8"))
        self.assertEqual(1, len(registered))
        self.assertEqual(check_test_strategy.problems(ROOT)[1], int(registered[()]))


if __name__ == "__main__":
    unittest.main()
