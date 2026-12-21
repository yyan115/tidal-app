#!/usr/bin/env python3
"""Checks docs/test-strategy.md against the code, so that the list of what the tests cover cannot fall behind the app.

The file holds three tables:
- Parts lists every part of the app with its files and, for each of the five questions that the tests answer, what answers it.
- Quality characteristics lists the eight characteristics of ISO/IEC 25010:2011 with what covers each of them for the app as a whole.
- Checks defines the checks that the cells of both tables name by an id, and the file and the marker that show that each of them exists.

A cell holds one of three things:
- A list of references, separated by commas. A reference is the name of a test class, the path of a file such as a script, or the id of a check. A note
  in brackets may follow it.
- "not applicable:" and the reason.
- "gap:" and what is missing. The words of a gap may name the tests that cover the rest.
The Gap column of the characteristics also accepts "none".

The check fails when:
- a Kotlin file under app/src/main or core/src/main belongs to no row of Parts, or to two rows,
- a row of Parts names a file pattern that matches no file,
- a cell is empty, or a list names a test class, a file or a check that does not exist,
- a characteristic of ISO/IEC 25010:2011 has no row, or a row names another one,
- the number of cells that hold a gap is not the number that the file registers in the line "Registered gaps". The number is also in .github/limits.json,
  which lets it only go down. The check needs the two numbers to be equal, so that a gap that is closed lowers the number in the same change.

Usage: scripts/check_test_strategy.py [ROOT]
ROOT is the folder of the repository, and it defaults to the folder that holds this script.
"""
import pathlib
import re
import sys

DOCUMENT = "docs/test-strategy.md"
SOURCES = ("app/src/main", "core/src/main")
PACKAGE = "kotlin/io/github/yyan115/opentune/"
TESTS = ("core/src/test", "core/src/brokenInput", "app/src/test", "app/src/androidTest", "lint-rules/src/test")
CHARACTERISTICS = ("Functional suitability", "Performance efficiency", "Compatibility", "Usability", "Reliability", "Security", "Maintainability", "Portability")
PARTS = "Parts"
QUALITY = "Quality characteristics"
CHECKS = "Checks"
COLUMNS = {
    PARTS: ("Part", "Files", "Logic", "Interruptions", "TIDAL match", "Screens", "Test quality"),
    QUALITY: ("Characteristic", "Covered by", "Gap"),
    CHECKS: ("Check", "What it checks", "File", "Marker"),
}
REGISTERED = re.compile(r"^Registered gaps: (\d+)$", re.MULTILINE)
CLASS_NAME = re.compile(r"\b[A-Z]\w*Tests?\b")
PATH_NAME = re.compile(r"(?<![\w/.-])(?:scripts|\.github|config|core|app|docs|lint-rules)/[\w./-]+")


class Table:
    """The rows of one table of the document, each with the number of its line."""

    def __init__(self, columns: tuple[str, ...], rows: list[tuple[int, list[str]]]):
        self.columns = columns
        self.rows = rows


def read_tables(text: str, problems: list[str]) -> dict[str, Table]:
    """The tables of the document by the heading of the section that holds each of them."""
    found: dict[str, list[tuple[int, list[str]]]] = {}
    heading = ""
    for number, line in enumerate(text.splitlines(), 1):
        if line.startswith("## "):
            heading = line[3:].strip()
        elif heading in COLUMNS and line.startswith("|"):
            found.setdefault(heading, []).append((number, [cell.strip() for cell in line.strip().strip("|").split("|")]))
    tables: dict[str, Table] = {}
    for heading, columns in COLUMNS.items():
        lines = found.get(heading, [])
        if len(lines) < 3:
            problems.append(f"{DOCUMENT}: the section '{heading}' needs a table with its header and at least one row.")
            continue
        if tuple(lines[0][1]) != columns:
            problems.append(f"{DOCUMENT}:{lines[0][0]}: the columns of '{heading}' must be {' | '.join(columns)}.")
            continue
        body = []
        for number, cells in lines[2:]:
            if len(cells) == len(columns):
                body.append((number, cells))
            else:
                problems.append(f"{DOCUMENT}:{number}: the row has {len(cells)} cells and the table '{heading}' has {len(columns)} columns.")
        tables[heading] = Table(columns, body)
    return tables


def source_files(root: pathlib.Path) -> list[tuple[str, str]]:
    """Every Kotlin file of the main code as its path in the repository and its name in the table. A file below the package of the app is named by
    its path from the package, and any other file by its path in the repository."""
    files = []
    for base in SOURCES:
        for path in sorted((root / base).rglob("*.kt")):
            relative = path.relative_to(root / base).as_posix()
            name = relative[len(PACKAGE):] if relative.startswith(PACKAGE) else f"{base}/{relative}"
            files.append((path.relative_to(root).as_posix(), name))
    return files


def test_classes(root: pathlib.Path) -> set[str]:
    """The names of the classes of the tests of every module."""
    names: set[str] = set()
    for base in TESTS:
        for path in (root / base).rglob("*.kt"):
            names.update(re.findall(r"\bclass\s+(\w+)", path.read_text(encoding="utf-8")))
    return names


def pattern_of(text: str) -> re.Pattern:
    """A name of a file with * for any part of a name inside a folder."""
    return re.compile("".join("[^/]*" if sign == "*" else re.escape(sign) for sign in text))


def count(number: int, noun: str) -> str:
    return f"{number} {noun}" if number == 1 else f"{number} {noun}s"


def kind_of(cell: str) -> str:
    if cell.startswith("gap:"):
        return "gap"
    if cell.startswith("not applicable:"):
        return "not applicable"
    return "list"


class Document:
    """The checks of one document in one folder of the repository."""

    def __init__(self, root: pathlib.Path):
        self.root = root
        self.problems: list[str] = []
        self.gaps = 0
        self.classes = test_classes(root)
        self.checks: set[str] = set()

    def exists(self, path: str) -> bool:
        return (self.root / path).is_file()

    def fail(self, number: int, message: str) -> None:
        self.problems.append(f"{DOCUMENT}:{number}: {message}")

    def check_cell(self, number: int, where: str, cell: str, gap_column: bool = False) -> None:
        """The rules for one cell of Parts or of the characteristics. A cell is never empty, and it names only what exists. The cell of a Gap column
        holds a gap or "none"."""
        if not cell:
            self.fail(number, f"{where} is empty. Name the tests, write a reason after 'not applicable:' or write the gap after 'gap:'.")
            return
        kind = kind_of(cell)
        if gap_column and cell == "none":
            return
        if gap_column and kind != "gap":
            self.fail(number, f"{where} must be 'none' or start with 'gap:'.")
            return
        if kind != "list":
            reason = cell.split(":", 1)[1].strip()
            if not reason:
                self.fail(number, f"{where} gives no words after '{cell}'.")
            for name in CLASS_NAME.findall(reason):
                if name not in self.classes:
                    self.fail(number, f"{where} names the test class {name}, which is in none of the tests.")
            for path in PATH_NAME.findall(reason):
                if not self.exists(path):
                    self.fail(number, f"{where} names the file {path}, which does not exist.")
        else:
            for reference in re.sub(r" \([^()]*\)", "", cell).split(", "):
                self.check_reference(number, where, reference.strip())
        if kind == "gap":
            self.gaps += 1

    def check_reference(self, number: int, where: str, reference: str) -> None:
        if re.fullmatch(r"\w+Tests?", reference):
            if reference not in self.classes:
                self.fail(number, f"{where} names the test class {reference}, which is in none of the tests.")
        elif "/" in reference:
            if not self.exists(reference):
                self.fail(number, f"{where} names the file {reference}, which does not exist.")
        elif re.fullmatch(r"[a-z][a-z0-9]*(-[a-z0-9]+)+", reference):
            if reference not in self.checks:
                self.fail(number, f"{where} names the check {reference}, which the table Checks does not define.")
        else:
            self.fail(number, f"{where} holds '{reference}', which is no test class, no file and no check. Separate the names by a comma and a space.")

    def check_checks(self, table: Table) -> None:
        for number, (name, what, file, marker) in table.rows:
            if not re.fullmatch(r"[a-z][a-z0-9]*(-[a-z0-9]+)+", name):
                self.fail(number, f"the check '{name}' needs an id of lower case words joined by hyphens.")
            elif name in self.checks:
                self.fail(number, f"the check {name} is defined twice.")
            self.checks.add(name)
            if not what or not marker:
                self.fail(number, f"the check {name} needs a description and a marker.")
            elif not self.exists(file):
                self.fail(number, f"the file {file} of the check {name} does not exist.")
            elif marker not in (self.root / file).read_text(encoding="utf-8"):
                self.fail(number, f"the file {file} does not hold '{marker}' any more, so the check {name} is gone or has been renamed.")

    def check_parts(self, table: Table) -> None:
        files = source_files(self.root)
        owners: dict[str, list[str]] = {path: [] for path, _ in files}
        titles: set[str] = set()
        for number, cells in table.rows:
            part = cells[0]
            if not part:
                self.fail(number, "the part has no name.")
            elif part in titles:
                self.fail(number, f"the part '{part}' has two rows.")
            titles.add(part)
            patterns = [pattern for pattern in cells[1].split(", ") if pattern]
            if not patterns:
                self.fail(number, f"the part '{part}' names no file.")
            for pattern in patterns:
                matched = [path for path, name in files if pattern_of(pattern).fullmatch(name)]
                if not matched:
                    self.fail(number, f"the part '{part}' names {pattern}, which matches no Kotlin file of app/src/main or core/src/main.")
                for path in matched:
                    if part not in owners[path]:
                        owners[path].append(part)
            for column, cell in zip(table.columns[2:], cells[2:]):
                self.check_cell(number, f"the part '{part}', column {column}", cell)
        for path, parts in owners.items():
            if not parts:
                self.problems.append(f"{path}: belongs to no row of the table Parts. Add it to the Files of a part, or add a row.")
            elif len(parts) > 1:
                self.problems.append(f"{path}: belongs to {len(parts)} rows of the table Parts: {', '.join(parts)}. A file belongs to one row.")

    def check_characteristics(self, table: Table) -> None:
        named: list[str] = []
        for number, (name, covered, gap) in table.rows:
            if name not in CHARACTERISTICS:
                self.fail(number, f"'{name}' is not one of the eight characteristics of ISO/IEC 25010:2011.")
            elif name in named:
                self.fail(number, f"the characteristic {name} has two rows.")
            named.append(name)
            self.check_cell(number, f"the characteristic {name}, column Covered by", covered)
            self.check_cell(number, f"the characteristic {name}, column Gap", gap, gap_column=True)
        for name in CHARACTERISTICS:
            if name not in named:
                self.problems.append(f"{DOCUMENT}: the characteristic {name} of ISO/IEC 25010:2011 has no row in the table '{QUALITY}'.")

    def check_registered(self, text: str) -> None:
        registered = REGISTERED.findall(text)
        if len(registered) != 1:
            self.problems.append(f"{DOCUMENT}: the file needs one line 'Registered gaps: N', and it has {len(registered)}.")
        elif int(registered[0]) < self.gaps:
            self.problems.append(
                f"{DOCUMENT}: the tables hold {count(self.gaps, 'gap')} and the file registers {registered[0]}. A new gap is not allowed. Close it or name the tests."
            )
        elif int(registered[0]) > self.gaps:
            self.problems.append(
                f"{DOCUMENT}: the tables hold {count(self.gaps, 'gap')} and the file registers {registered[0]}. Lower the number in the line 'Registered gaps', in the same change that closes a gap."
            )


def problems(root: pathlib.Path) -> tuple[list[str], int]:
    """The problems of the document in the folder, and the number of gaps that it holds."""
    path = root / DOCUMENT
    if not path.is_file():
        return [f"{DOCUMENT} is missing."], 0
    text = path.read_text(encoding="utf-8")
    document = Document(root)
    tables = read_tables(text, document.problems)
    if CHECKS in tables:
        document.check_checks(tables[CHECKS])
    if PARTS in tables:
        document.check_parts(tables[PARTS])
    if QUALITY in tables:
        document.check_characteristics(tables[QUALITY])
    document.check_registered(text)
    return document.problems, document.gaps


def main(arguments: list[str]) -> int:
    if len(arguments) > 1:
        print("Usage: scripts/check_test_strategy.py [ROOT]", file=sys.stderr)
        return 2
    root = pathlib.Path(arguments[0]) if arguments else pathlib.Path(__file__).resolve().parent.parent
    found, gaps = problems(root)
    for problem in found:
        print(f"::error::{problem}")
    if found:
        return 1
    print(f"{DOCUMENT} names every file of the main code once, every cell is filled and names what exists, and it holds {count(gaps, 'gap')} as registered.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
