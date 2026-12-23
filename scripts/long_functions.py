#!/usr/bin/env python3
"""Prints the functions that draw no screen and have more lines than config/detekt/main.yml allows, as scripts/long_functions.tsv holds them.

A function of up to 60 lines can be read on one page and checked as one piece (rule 4 of the ten rules for safety-critical code of the Jet Propulsion
Laboratory, https://spinroot.com/gerard/pdf/P10.pdf). The rule LongMethod of detekt fails the build for a longer one. The functions that were longer
before the rule are named in its setting ignoreFunction and in scripts/long_functions.tsv, which has the length of each. The rule test
scripts/test_long_functions.py fails when a function is longer than its row says, or shorter, so that the row follows it down, and
.github/limits.json lets the number of rows and the sum of the lines only go down.

The lines are counted as scripts/large_composables.py counts them: the lines of the body that hold code, with those of a function inside the body.
detekt leaves a function inside the body out of the length of the one around it, so a length of this script is never below the one of detekt. A
function that is marked @Composable draws a screen and has a table of its own.

Usage: scripts/long_functions.py [ROOT]
To write the table again after a change: scripts/long_functions.py > rows.tsv && mv rows.tsv scripts/long_functions.tsv
"""
import pathlib
import re
import sys

import list_limits
from large_composables import ANNOTATED, SOURCES, body, closing

LIMIT = re.compile(r"\n  LongMethod:\n(?:    .*\n)*?    threshold: (\d+)")
FUNCTION = re.compile(r"\bfun\b(?!\s+interface\b)")
TYPE = re.compile(r"\b(?:companion\s+object(?:\s+(\w+))?|(?:class|object|interface)\s+(\w+))")
HEAD = """# The functions that draw no screen and have more than the 60 lines that config/detekt/main.yml allows, with the lines of each, as
# scripts/long_functions.py prints them. A function leaves the table when it is short enough, and no function is added. The number of rows and the sum
# of the lines are limits in .github/limits.json, where they may only go down.
"""


def types(code: str) -> list[tuple[int, int, str]]:
    """The classes, objects and interfaces of a file that have a body: its start, its end and the name."""
    found = []
    for match in TYPE.finditer(code):
        position = match.end()
        while position < len(code) and code[position] != "{":
            if code[position] == "(":
                position = closing(code, position)
            elif code[position] == "\n" and code[:position].rstrip()[-1] not in ",:" and not re.match(r"\s*(?:[:{(,]|where\b)", code[position:]):
                break
            elif code[position] in "=)}":
                break
            else:
                position += 1
        if code[position:position + 1] == "{":
            found.append((position, closing(code, position), match.group(1) or match.group(2) or "Companion"))
    return found


def measured(text: str) -> list[tuple[str, int]]:
    """The full name and the lines of every function of a file that is neither composable nor inside of another function."""
    code, _ = list_limits.split(text)
    package = re.search(r"^package\s+([\w.]+)", code, re.MULTILINE)
    composable = {match.end() for match in ANNOTATED.finditer(code)}
    around = types(code)
    found, inside = [], 0
    for match in FUNCTION.finditer(code):
        if match.start() < inside:
            continue
        content = body(code, match.end())
        if content:
            inside = code.index(content, match.end()) + len(content)
        name = re.search(r"([\w`]+)\s*\(", code[match.end():])
        if match.end() in composable or not name:
            continue
        path = [package.group(1)] if package else []
        path += [title for start, end, title in around if start < match.start() < end] + [name.group(1)]
        found.append((".".join(path), sum(1 for line in content.splitlines() if line.strip())))
    return found


def listing(root: pathlib.Path) -> dict[str, int]:
    """The functions that are over the limit, by the full name, with their lines. Functions of one name count as the longest of them."""
    first_that_fails = int(LIMIT.search((root / "config" / "detekt" / "main.yml").read_text(encoding="utf-8")).group(1))
    rows: dict[str, int] = {}
    for folder in SOURCES:
        for path in sorted((root / folder).rglob("*.kt")):
            for name, lines in measured(path.read_text(encoding="utf-8")):
                if lines >= first_that_fails:
                    rows[name] = max(lines, rows.get(name, 0))
    return rows


def table(rows: dict[str, int]) -> str:
    """The text of scripts/long_functions.tsv for the functions."""
    head = f"{HEAD}# functions\t{len(rows)}\n# lines\t{sum(rows.values())}\nfunction\tlines\n"
    return head + "".join(f"{name}\t{lines}\n" for name, lines in sorted(rows.items()))


def rows_of(text: str) -> dict[str, int]:
    """The functions of the text of the table."""
    lines = [line.split("\t") for line in text.splitlines() if line and not line.startswith("#") and line != "function\tlines"]
    return {name: int(length) for name, length in lines}


def main(arguments: list[str]) -> int:
    root = pathlib.Path(arguments[1]) if len(arguments) > 1 else pathlib.Path(__file__).resolve().parent.parent
    print(table(listing(root)), end="")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
