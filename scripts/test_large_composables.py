import json
import pathlib
import shutil
import tempfile
import unittest

import check_limits
import large_composables

ROOT = pathlib.Path(__file__).resolve().parent.parent
TABLE = "scripts/large_composables.tsv"
CONFIGURATION = """complexity:
  active: true
  CyclomaticComplexMethod:
    active: true
    threshold: 5
"""


def table() -> list[tuple[str, str]]:
    lines = [line for line in (ROOT / TABLE).read_text(encoding="utf-8").splitlines() if not line.startswith("#")]
    return [tuple(line.split("\t")) for line in lines if line != "file\tfunction"]


class LargeComposables(unittest.TestCase):
    """The annotation @Composable moves a function to limits that are much wider. The functions that need them are named in a table that only gets
    shorter, so the annotation gives no other function more room."""

    def test_the_table_names_every_composable_function_that_is_over_a_limit_of_the_other_code_and_no_other(self):
        found = [(file, name) for file, name, _, _ in large_composables.listing(ROOT)]
        self.assertEqual([], [row for row in found if row not in table()], "These functions are over a limit of the composable functions. Split them.")
        self.assertEqual([], [row for row in table() if row not in found], "Take these rows out of the table, and lower the number in its head.")
        self.assertEqual(len(table()), len(set(table())))

    def test_the_number_of_rows_and_the_lines_are_limits_that_only_go_down(self):
        entries = [entry for entry in json.loads((ROOT / ".github" / "limits.json").read_text(encoding="utf-8"))["limits"] if entry["file"] == TABLE]
        self.assertEqual(["down", "down"], [entry["direction"] for entry in entries])
        text = (ROOT / TABLE).read_text(encoding="utf-8")
        lines = float(large_composables.LINES.search(text).group(1))
        self.assertEqual([{(): float(len(table()))}, {(): lines}], [check_limits.values(entry, text) for entry in entries])


class Listing(unittest.TestCase):
    def setUp(self):
        self.root = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root, True)
        self.write("config/detekt/main.yml", CONFIGURATION)
        self.write("scripts/large_composables.tsv", "# lines\t8\n# functions\t0\nfile\tfunction\n")

    def write(self, name: str, text: str) -> None:
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")

    def listed(self, source: str) -> list[tuple[str, int, int]]:
        self.write("app/src/main/kotlin/A.kt", source)
        return [row[1:] for row in large_composables.listing(self.root)]

    def test_a_function_is_listed_from_the_first_value_that_fails(self):
        # The lines of the braces count, as detekt counts them, so six lines between them make eight.
        self.assertEqual([], self.listed("@Composable\nfun Page() {\n" + "    row()\n" * 5 + "}\n"))
        self.assertEqual([("Page", 8, 1)], self.listed("@Composable\nfun Page() {\n" + "    row()\n" * 6 + "}\n"))

    def test_the_same_function_without_the_annotation_is_left_to_the_other_check(self):
        self.assertEqual([], self.listed("fun page() {\n" + "    row()\n" * 60 + "}\n"))

    def test_the_annotation_is_found_beside_others_and_before_every_word_of_a_function(self):
        for start in ("@Composable\nfun Page(", "@Composable private fun Page(", "@Composable\n@Preview(name = \"a(b)\", widthDp = f(1))\ninternal fun Page(",
                      "@Preview\n@Composable\nfun Page(", "@androidx.compose.runtime.Composable\nfun Page(", "@Composable\nfun ColumnScope.Page(",
                      "@Composable\nfun <T : Any> Page("):
            self.assertEqual([("Page", 8, 1)], self.listed(start + "content: @Composable () -> Unit = {},\n) {\n" + "    row()\n" * 6 + "}\n"), start)

    def test_a_parameter_that_is_composable_does_not_make_its_function_one(self):
        self.assertEqual([], self.listed("class Page(val content: @Composable () -> Unit)\n\nfun build() {\n" + "    row()\n" * 60 + "}\n"))

    def test_the_lines_of_a_function_inside_the_body_count_and_those_without_code_do_not(self):
        inside = "    fun inner() {\n" + "        row()\n" * 4 + "    }\n"
        self.assertEqual([("Page", 8, 1)], self.listed("@Composable\nfun Page() {\n" + inside + "}\n"))
        self.assertEqual([], self.listed("@Composable\nfun Page() {\n    // a\n\n    /* b\n    c */\n    row()\n\n    // d\n    row()\n    // e\n}\n"))

    def test_a_function_whose_body_is_an_expression_is_measured(self):
        self.assertEqual([("Page", 8, 1)], self.listed("@Composable\nfun Page(): Unit =\n    Column {\n" + "        row()\n" * 6 + "    }\n\nval other = 1\n"))
        self.assertEqual([], self.listed("@Composable\nfun Page() = Column { row() }\n\nfun page() {\n" + "    row()\n" * 60 + "}\n"))

    def test_the_branches_are_counted(self):
        for branches in ("if (a) row() else row()", "for (i in 1..2) row()", "while (a) row()", "val b = a && a", "val b = a || a", "val b = a ?: c", "a?.let { row(it) }",
                         "with(a) { row() }", "try { row() } catch (e: Exception) { row() }"):
            with self.subTest(branches):
                self.assertEqual([("Page", 6, 5)], self.listed("@Composable\nfun Page() {\n" + f"    {branches}\n" * 4 + "}\n"))
                self.assertEqual([], self.listed("@Composable\nfun Page() {\n" + f"    {branches}\n" * 3 + "}\n"))
        choice = "    when (a) {\n        1 -> row { b -> b }\n        2, 3 -> row()\n        is Int -> row()\n        else -> row()\n    }\n"
        self.assertEqual([("Page", 8, 5)], self.listed("@Composable\nfun Page() {\n" + choice + "}\n"))

    def test_the_words_of_a_text_are_no_branches(self):
        self.assertEqual([], self.listed('@Composable\nfun Page() {\n' + '    Text("if for while && || ?:")\n' * 5 + "}\n"))


if __name__ == "__main__":
    unittest.main()
