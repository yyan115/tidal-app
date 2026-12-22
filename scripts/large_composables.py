#!/usr/bin/env python3
"""Lists the @Composable functions that are over the limits that every other function is held to.

config/detekt/composables.yml gives a function that is marked @Composable limits of its own, because a function that describes a screen is long by its
nature. The annotation alone would then let any function grow to five times the length. scripts/large_composables.tsv names the composable functions
that are over the limits of config/detekt/main.yml for the lines or the branches of a function. The rule test fails for one that the table does not
name, and .github/limits.json lets the number of rows only go down. So a new composable function, and a function that gets the annotation, stays
within the limits of the other code.

The lines are counted as detekt counts them: the lines of the body that hold code. A function inside the body counts too, because detekt leaves it out
of the length of the function around it. The branches are counted by their words and signs: if, for, while, catch, &&, ||, ?:, break, continue, each
entry of a when, and each call of a function such as let or run with a lambda.

Usage: scripts/large_composables.py [ROOT]
It prints a row for each function: the file, the name, the lines and the branches.
"""
import pathlib
import re
import sys

import list_limits

SOURCES = ("app/src/main", "app/src/debug", "core/src/main", "lint-rules/src/main")
LINES = re.compile(r"\n  LongMethod:\n(?:    .*\n)*?    threshold: (\d+)")
BRANCHES = re.compile(r"\n  CyclomaticComplexMethod:\n(?:    .*\n)*?    threshold: (\d+)")
ANNOTATED = re.compile(
    r"@(?:[\w.]+\.)?Composable\b(?:\s|@[\w.:]+(?:\((?:[^()]|\([^()]*\))*\))?"
    r"|\b(?:public|private|internal|protected|override|inline|suspend|operator|infix|open|final|abstract|actual|expect|tailrec|external)\b)*\bfun\b"
)
BRANCH = re.compile(r"\b(?:if|for|while|catch|break|continue)\b|&&|\|\||\?:|\b(?:also|apply|forEach|isNotNull|ifNull|let|run|use|with)\b(?=\s*(?:\([^()]*\)\s*)?\{)")
OPEN, CLOSE = "([{", ")]}"


def closing(code: str, start: int) -> int:
    """The position after the bracket that closes the one at start."""
    depth = 0
    for position in range(start, len(code)):
        if code[position] in OPEN:
            depth += 1
        elif code[position] in CLOSE:
            depth -= 1
            if depth == 0:
                return position + 1
    return len(code)


def body(code: str, start: int) -> str:
    """The body of the function whose word fun ends at start, or an empty text for a function without one."""
    position = closing(code, code.index("(", start))
    # A receiver in brackets comes before the name, as in fun (() -> Unit).name().
    if re.match(r"\s*\??\s*\.", code[position:]):
        position = closing(code, code.index("(", position))
    while position < len(code):
        sign = code[position]
        if sign == "{":
            return code[position:closing(code, position)]
        if sign == "=":
            return expression(code, position + 1)
        if sign in "(<" and sign == "(":
            position = closing(code, position)
        elif sign == "\n" and not re.match(r"\s*(?:[:{=(]|->|where\b)", code[position:]):
            return ""
        else:
            position += 1
    return ""


def expression(code: str, start: int) -> str:
    """The expression that begins at start. It ends with a line whose brackets are closed and that no sign continues."""
    position = start
    while position < len(code):
        if code[position] in OPEN:
            position = closing(code, position)
            continue
        if code[position] == "\n" and code[start:position].strip() and not re.match(r"\s*(?:\.|\?|:|&&|\|\||else\b|[-+*/])", code[position:]):
            break
        position += 1
    return code[start:position]


def entries(code: str) -> int:
    """The entries of every when of a text."""
    count = 0
    for found in re.finditer(r"\bwhen\b\s*(?=[({])", code):
        position = found.end()
        if code[position] == "(":
            position = closing(code, position)
        block = code.find("{", position)
        if block < 0 or code[position:block].strip():
            continue
        inside, position = code[block + 1:closing(code, block) - 1], 0
        while position < len(inside):
            if inside[position] in OPEN:
                position = closing(inside, position)
            elif inside.startswith("->", position):
                count += 1
                position += 2
            else:
                position += 1
    return count


def measured(text: str) -> list[tuple[str, int, int]]:
    """The name, the lines and the branches of every composable function of a file."""
    code, _ = list_limits.split(text)
    found = []
    for match in ANNOTATED.finditer(code):
        name = re.search(r"([\w`]+)\s*\(", code[match.end():])
        inside = body(code, match.end())
        lines = sum(1 for line in inside.splitlines() if line.strip())
        found.append((name.group(1) if name else "", lines, 1 + len(BRANCH.findall(inside)) + entries(inside)))
    return found


def listing(root: pathlib.Path) -> list[tuple[str, str, int, int]]:
    """The composable functions that are over the limits of the other code, as file, name, lines and branches."""
    configuration = (root / "config" / "detekt" / "main.yml").read_text(encoding="utf-8")
    most_lines, most_branches = (int(pattern.search(configuration).group(1)) for pattern in (LINES, BRANCHES))
    rows = []
    for folder in SOURCES:
        for path in sorted((root / folder).rglob("*.kt")):
            for name, lines, branches in measured(path.read_text(encoding="utf-8")):
                if lines >= most_lines or branches >= most_branches:
                    rows.append((path.relative_to(root).as_posix(), name, lines, branches))
    return rows


def main(arguments: list[str]) -> int:
    for row in listing(pathlib.Path(arguments[1]) if len(arguments) > 1 else pathlib.Path(__file__).resolve().parent.parent):
        print("\t".join(str(part) for part in row))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
