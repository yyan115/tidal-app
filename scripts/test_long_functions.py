import json
import pathlib
import shutil
import tempfile
import unittest

import yaml

import check_limits
import long_functions

ROOT = pathlib.Path(__file__).resolve().parent.parent
TABLE = "scripts/long_functions.tsv"
CONFIGURATION = "complexity:\n  active: true\n  LongMethod:\n    active: true\n    ignoreFunction:\n      - 'a.b'\n    threshold: 8\n"


def table() -> str:
    return (ROOT / TABLE).read_text(encoding="utf-8")


class LongFunctions(unittest.TestCase):
    """A function that draws no screen has 60 lines at most. The ones that were longer before the rule are in a table with their length, which only gets
    shorter."""

    def test_the_table_names_every_longer_function_with_its_lines_and_no_other(self):
        found, rows = long_functions.listing(ROOT), long_functions.rows_of(table())
        longer = {name: lines for name, lines in found.items() if lines > rows.get(name, 60)}
        self.assertEqual({}, longer, "These functions are longer than 60 lines, or longer than their row says. Split them.")
        self.assertEqual(found, rows, "These rows are out of date. Write the table again, as scripts/long_functions.py says.")
        self.assertEqual(long_functions.table(rows), table(), "The table is not as scripts/long_functions.py prints it.")

    def test_detekt_allows_sixty_lines_and_leaves_out_the_functions_of_the_table_alone(self):
        rule = yaml.safe_load((ROOT / "config" / "detekt" / "main.yml").read_text(encoding="utf-8"))["complexity"]["LongMethod"]
        self.assertEqual(61, rule["threshold"], "The threshold is the first number of lines that fails")
        self.assertEqual(sorted(long_functions.rows_of(table())), rule["ignoreFunction"])

    def test_the_number_of_rows_and_the_sum_of_the_lines_are_limits_that_only_go_down(self):
        entries = [entry for entry in json.loads((ROOT / ".github" / "limits.json").read_text(encoding="utf-8"))["limits"] if entry["file"] == TABLE]
        rows = long_functions.rows_of(table())
        self.assertEqual(["down", "down"], [entry["direction"] for entry in entries])
        self.assertEqual([{(): float(len(rows))}, {(): float(sum(rows.values()))}], [check_limits.values(entry, table()) for entry in entries])


class Listing(unittest.TestCase):
    def setUp(self):
        self.root = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root, True)
        self.write("config/detekt/main.yml", CONFIGURATION)

    def write(self, name: str, text: str) -> None:
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")

    def listed(self, source: str) -> dict[str, int]:
        self.write("core/src/main/kotlin/A.kt", "package org.example\n\n" + source)
        return long_functions.listing(self.root)

    def test_a_function_is_listed_from_the_first_number_that_fails(self):
        # The lines of the braces count, as detekt counts them, so six lines between them make eight.
        self.assertEqual({}, self.listed("fun load() {\n" + "    row()\n" * 5 + "}\n"))
        self.assertEqual({"org.example.load": 8}, self.listed("fun load() {\n" + "    row()\n" * 6 + "}\n"))
        self.assertEqual({"org.example.load": 7 + 2}, self.listed("fun load() =\n    build {\n" + "        row()\n" * 7 + "    }\n"))

    def test_a_line_without_code_does_not_count(self):
        self.assertEqual({}, self.listed("fun load() {\n" + "    // a\n\n    /* b\n    c */\n    row()\n" * 5 + "}\n"))

    def test_the_name_holds_the_classes_around_the_function(self):
        body = "() {\n" + "        row()\n" * 6 + "    }\n"
        for around, name in {
            "class Page(val a: Int) :\n    Base(),\n    Other {\n    fun load@\n}\n": "Page.load",
            "internal object Page {\n    private fun <T> load@\n}\n": "Page.load",
            "class Page {\n    companion object {\n        fun load@\n    }\n}\n": "Page.Companion.load",
            "class Page {\n    class Row {\n        override suspend fun load@\n    }\n}\n": "Page.Row.load",
            "class Page\n\nfun List<Page>.load@\n": "load",
            "data class Page(val a: Int)\n\nenum class Row { A, B }\n\nfun load@\n": "load",
        }.items():
            self.assertEqual({f"org.example.{name}": 8}, self.listed(around.replace("@", body)), around)

    def test_a_function_that_draws_a_screen_is_left_to_the_other_table(self):
        self.assertEqual({}, self.listed("@Composable\nfun Page() {\n" + "    row()\n" * 60 + "}\n"))
        self.assertEqual({"org.example.load": 8}, self.listed("@Composable\nfun Page() {\n    row()\n}\n\nfun load() {\n" + "    row()\n" * 6 + "}\n"))

    def test_a_function_inside_of_another_one_counts_as_a_part_of_it(self):
        inside = "    fun part() {\n" + "        row()\n" * 4 + "    }\n"
        self.assertEqual({"org.example.load": 8}, self.listed("fun load() {\n" + inside + "}\n"))
        listener = "    add(object : Listener {\n        override fun changed() {\n" + "            row()\n" * 8 + "        }\n    })\n"
        self.assertEqual({"org.example.load": 14}, self.listed("fun load() {\n" + listener + "}\n"))

    def test_two_functions_of_one_name_count_as_the_longest_of_them(self):
        lines = {length: "fun load(a: %s) {\n" % kind + "    row()\n" * (length - 2) + "}\n" for length, kind in ((9, "Int"), (12, "Long"), (10, "Byte"))}
        self.assertEqual({"org.example.load": 12}, self.listed("\n".join(lines.values())))

    def test_the_table_is_read_as_it_is_written(self):
        rows = {"a.B.load": 70, "a.A.read": 61}
        text = long_functions.table(rows)
        self.assertEqual(rows, long_functions.rows_of(text))
        self.assertIn("# functions\t2\n# lines\t131\nfunction\tlines\na.A.read\t61\n", text)


if __name__ == "__main__":
    unittest.main()
