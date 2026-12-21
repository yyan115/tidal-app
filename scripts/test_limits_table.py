"""Fails when a limit of the code is not named in scripts/limits.tsv, or when a row of the table is wrong.

The table is the list of every limit in the main code of core and app, as scripts/list_limits.py finds them, and what covers each one. A row has
the file, the form, the expression, the position of the expression in the file, a status and its evidence:
- tested: the evidence names the tests as Class#method, separated by commas. A test checks the limit with nothing, one, the limit itself and one
  above it, or the whole range around it.
- exempt: the evidence is the code of a reason that the table defines in a line that starts with "# reason".
- open: a limit that is named and has no test yet. A row of this status is allowed while a change brings the tests in parts, and the last part
  makes the rule stricter.
"""
import pathlib
import re
import unittest

import list_limits

ROOT = pathlib.Path(__file__).resolve().parent.parent
TABLE = ROOT / "scripts" / "limits.tsv"
STATUSES = ("tested", "exempt", "open")
TEST_FOLDERS = ("core/src/test", "core/src/brokenInput", "app/src/test", "app/src/androidTest", "app/src/sharedTest")
COLUMNS = ["file", "form", "expression", "position", "status", "evidence"]


def read_table() -> tuple[dict[str, str], list[dict[str, str]]]:
    """The reasons and the rows of the table."""
    reasons: dict[str, str] = {}
    rows: list[dict[str, str]] = []
    for number, line in enumerate(TABLE.read_text(encoding="utf-8").splitlines(), 1):
        if not line.strip():
            continue
        if line.startswith("# reason"):
            _, code, text = line.split("\t", 2)
            reasons[code] = text
        elif not line.startswith("#"):
            cells = line.split("\t")
            if cells == COLUMNS:
                continue
            if len(cells) != len(COLUMNS):
                raise AssertionError(f"Line {number} of the table has {len(cells)} columns and not {len(COLUMNS)}.")
            rows.append(dict(zip(COLUMNS, cells), line=str(number)))
    return reasons, rows


def test_methods() -> dict[str, set[str]]:
    """The tests of each class, read from the files of the test folders by the name of the file."""
    methods: dict[str, set[str]] = {}
    for folder in TEST_FOLDERS:
        for path in (ROOT / folder).rglob("*.kt"):
            text = path.read_text(encoding="utf-8")
            methods.setdefault(path.stem, set()).update(re.findall(r"\bfun\s+`?([\w ]+?)`?\s*\(", text))
    return methods


def key(row: dict[str, str]) -> tuple[str, str, str, int]:
    return row["file"], row["form"], row["expression"], int(row["position"])


class LimitsTable(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.reasons, cls.rows = read_table()
        cls.found = {(name, form, expression, position): line for name, form, expression, position, line in list_limits.listing(ROOT)}

    def test_every_limit_of_the_code_is_named_in_the_table(self):
        named = {key(row) for row in self.rows}
        missing = [
            f"{name}:{line} {form} {expression} (position {position})"
            for (name, form, expression, position), line in self.found.items()
            if (name, form, expression, position) not in named
        ]
        self.assertEqual(
            [],
            missing,
            "These limits are not named in scripts/limits.tsv. Give each a test, or a reason why it has none.",
        )

    def test_no_row_names_a_limit_that_the_code_does_not_hold(self):
        gone = [f"line {row['line']}: {row['file']} {row['form']} {row['expression']}" for row in self.rows if key(row) not in self.found]
        self.assertEqual([], gone, "These rows of scripts/limits.tsv name a limit that is gone from the code.")

    def test_a_limit_is_named_once(self):
        keys = [key(row) for row in self.rows]
        self.assertEqual(len(keys), len(set(keys)))

    def test_every_row_has_a_status_and_evidence_that_fit_it(self):
        for row in self.rows:
            where = f"line {row['line']}"
            self.assertIn(row["status"], STATUSES, where)
            if row["status"] == "exempt":
                self.assertIn(row["evidence"], self.reasons, f"{where} gives a reason that the table does not define")
            elif row["status"] == "tested":
                for test in row["evidence"].split(","):
                    self.assertRegex(test, r"^\w+#[\w ]+$", f"{where} names a test as Class#method")
            else:
                self.assertEqual("", row["evidence"], where)

    def test_every_test_that_a_row_names_exists(self):
        methods = test_methods()
        absent = []
        for row in self.rows:
            if row["status"] != "tested":
                continue
            for test in row["evidence"].split(","):
                name, method = test.split("#")
                if method not in methods.get(name, set()):
                    absent.append(f"line {row['line']}: {test}")
        self.assertEqual([], absent, "These tests are named in scripts/limits.tsv and are not in the test folders.")

    def test_every_reason_is_used_and_every_row_that_is_exempt_uses_one_that_is_defined(self):
        used = {row["evidence"] for row in self.rows if row["status"] == "exempt"}
        self.assertEqual(set(), used - set(self.reasons))
        self.assertEqual(set(), set(self.reasons) - used, "A reason that no row uses is taken out of the table.")


if __name__ == "__main__":
    unittest.main()
