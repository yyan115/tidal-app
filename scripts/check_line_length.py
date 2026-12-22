#!/usr/bin/env python3
"""Fails when a Kotlin line of the modules app, core and lint-rules is longer than 100 columns.

The limit is the one of the Android style guide for Kotlin. ktlint wraps the code, but it does not check comments, so this check reads every line.
A line may be longer for one of these reasons:
- It is a package or an import line.
- A string literal makes it too long: the line is within the limit when every literal is taken out. A literal cannot be broken without changing it.
- It holds a link, because a link cannot be broken.
- It is a comment that a test or a script reads as one line: `//noinspection`, `// Fixes:`, `// Fixes the kind (...):` and `// i18n-ignore`.
"""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
MODULES = ["app", "core", "lint-rules"]
LIMIT = 100
MARKER = re.compile(r"//\s*noinspection|//\s*Fixes(?: the kind \(\w+\))?:|i18n-ignore")
LINK = re.compile(r"https?://")


def literal_end(text: str, start: int) -> int:
    """The end of the string or character literal that begins at start, or -1 when none begins there."""
    if text.startswith('"""', start):
        end = text.find('"""', start + 3)
        if end < 0:
            return len(text)
        while end + 3 < len(text) and text[end + 3] == '"':
            end += 1
        return end + 3
    quote = text[start]
    if quote not in "\"'":
        return -1
    i = start + 1
    while i < len(text):
        if text[i] == "\\":
            i += 2
        elif quote == '"' and text.startswith("${", i):
            i = template_end(text, i + 2)
        elif text[i] == quote:
            return i + 1
        elif text[i] == "\n":
            return i
        else:
            i += 1
    return len(text)


def template_end(text: str, i: int) -> int:
    depth = 1
    while i < len(text):
        end = literal_end(text, i) if text[i] in "\"'" else -1
        if end > 0:
            i = end
        elif text[i] == "{":
            depth += 1
            i += 1
        elif text[i] == "}":
            depth -= 1
            i += 1
            if depth == 0:
                return i
        else:
            i += 1
    return len(text)


def without_literals(text: str) -> str:
    """The text with every string and character literal replaced by an empty one. A comment is kept as it is."""
    out = []
    i = 0
    while i < len(text):
        if text.startswith("//", i):
            end = text.find("\n", i)
            end = len(text) if end < 0 else end
            out.append(text[i:end])
            i = end
        elif text.startswith("/*", i):
            end = text.find("*/", i + 2)
            end = len(text) if end < 0 else end + 2
            out.append(text[i:end])
            i = end
        else:
            end = literal_end(text, i)
            if end > 0:
                out.append('""')
                # a literal over several lines keeps its line breaks, so that the lines stay in step
                out.append("\n" * text.count("\n", i, end))
                i = end
            else:
                out.append(text[i])
                i += 1
    return "".join(out)


def scan(path: pathlib.Path):
    """Yields the number and the length of every line of the file that is too long and has no reason to be."""
    text = path.read_text(encoding="utf-8")
    lines = text.split("\n")
    stripped = without_literals(text).split("\n")
    for number, line in enumerate(lines, 1):
        if len(line) <= LIMIT:
            continue
        if line.lstrip().startswith(("package ", "import ")):
            continue
        if LINK.search(line) or MARKER.search(line):
            continue
        if len(stripped[number - 1]) <= LIMIT:
            continue
        yield number, len(line)


def sources():
    for module in MODULES:
        for path in sorted((ROOT / module).rglob("*")):
            if path.suffix in (".kt", ".kts") and "build" not in path.relative_to(ROOT / module).parts[:-1]:
                yield path


def main() -> int:
    problems = [(path, *found) for path in sources() for found in scan(path)]
    for path, number, length in problems:
        print(f"{path.relative_to(ROOT)}:{number}: {length} columns, the limit is {LIMIT}")
    if problems:
        print(f"\n{len(problems)} line(s) over {LIMIT} columns. Break them, as ktlint does for code.")
        return 1
    print(f"No Kotlin line is over {LIMIT} columns.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
