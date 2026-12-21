#!/usr/bin/env python3
"""Prints every limit in the code of the modules core and app, so that the list is read from the source and is not made by hand.

A limit is a number that bounds a size, a count, a time, a depth or a range. The script finds these forms in the Kotlin code of src/main:
- const: a constant with a number as its value, such as MAX_MINUTES = 6000, and a parameter with a number as its default whose name says
  that it is a limit, such as limitMs = 5_000.
- coerce: a call of coerceIn, coerceAtLeast or coerceAtMost that has a number, a constant or a range of indices.
- cut: a call of take, takeLast, drop, chunked, windowed or repeat with a number or a constant, which keeps or splits a list at a size.
- time: a wait or a timeout with a number, such as delay(300) or connectTimeout(15, ...).
- compare: a comparison of a value with a number other than 0, 1 or -1, such as size > 100. Those three numbers are the edges that
  every limit is tested at, and a comparison with them asks whether something is there. A constant, a default and a cut with one of
  them is left out for the same reason.
- sdk: a comparison of the version of Android with a number.
- bound: a call of minOf, maxOf, min or max with a number or a constant, and the size of a buffer or an array that is a number.
- range: a range with a number or a constant at both ends after in, such as in 1..31.
- sql: LIMIT and OFFSET in a text of SQL.
Comments and the text of strings are not read, except for SQL. A number of the form 0x... is a mask or a colour and is not listed. A
number with a unit of the layout, such as 8.dp, is not listed either.

Each line of the output has the file, the form, the expression, the position of that expression among equal ones in the file, and the
line. The position, and not the line, names a limit, so that a change elsewhere in the file does not rename it.

Usage: scripts/list_limits.py [ROOT]
ROOT is the folder of the repository and defaults to the one that holds this script.
"""
import pathlib
import re
import sys

MODULES = ("core", "app")
NUMBER = r"(?<![\w])-?\d[\d_]*(?:\.\d+)?(?:[eE][-+]?\d+)?[fFLl]?(?![\w]|\.[A-Za-z])"
HEX = re.compile(r"0[xX]")
CONSTANT = r"[A-Z][A-Z0-9_]{2,}"
OPERAND = rf"(?:{NUMBER}|\b(?:\w+\.)*{CONSTANT}\b)"
OPERATOR = r"(?:[-+*/]|\bshl\b|\bushr\b)"
ARITHMETIC = rf"{OPERAND}(?:\s*{OPERATOR}\s*{OPERAND})*"
EDGES = {"0", "1", "-1"}
LIMIT_NAME = (
    r"\w*(?:[lL]imit|[mM]ax|[mM]in|[tT]imeout|Ms|Us|[sS]ize|[cC]ount|[sS]teps?|[tT]ries|[aA]ttempts|Hz|[sS]econds"
    r"|[mM]inutes|[dD]ays|[hH]ours|Bytes|[lL]ength|[dD]epth|[wW]idth|[wW]indow|[iI]nterval|[dD]elay|[wW]ait"
    r"|[pP]ages?|[rR]etries|[bB]ands|[sS]hare)\w*"
)

FORMS = [
    ("const", re.compile(rf"\bval\s+({CONSTANT})\s*(?::\s*\w+\s*)?=\s*({ARITHMETIC})[ \t]*$", re.M)),
    ("const", re.compile(rf"\b({LIMIT_NAME})\s*:\s*[A-Z]\w*\s*=\s*({ARITHMETIC})\s*[,)\n]")),
    ("const", re.compile(rf"\b(?:private\s+)?val\s+({LIMIT_NAME})\s*(?::\s*\w+\s*)?=\s*({ARITHMETIC})[ \t]*$", re.M)),
    ("call", re.compile(rf"\b(\w*(?:Ms|Bytes|Size|Limit|Max|Min|Count|Pages|Page)\w*)\(\s*({ARITHMETIC})\s*[,)]")),
    ("table", re.compile(
        rf"\b((?:list|set|intArray|longArray)(?:Of)?)\(\s*({NUMBER}(?:\s*,\s*{NUMBER}){{2,}})\s*,?\s*\)"
    )),
    ("time", re.compile(rf"\b(currentTimeMillis\(\)|elapsedRealtime\(\)|now\w*(?:\(\))?)\s*([-+]\s*{ARITHMETIC})")),
    ("buffer", re.compile(
        rf"\b(ByteArray|CharArray|FloatArray|IntArray|LongArray|DoubleArray|ShortArray|ByteBuffer\.allocate"
        rf"|ByteBuffer\.allocateDirect|StringBuilder|ArrayList|ByteArrayOutputStream)\(\s*({ARITHMETIC})\s*\)"
    )),
    ("bound", re.compile(rf"\b(minOf|maxOf|min|max)\(([^()]*(?:\([^()]*\)[^()]*)*)\)")),
    ("coerce", re.compile(r"\.(coerce(?:In|AtLeast|AtMost))\(([^()]*(?:\([^()]*\)[^()]*)*)\)")),
    ("cut", re.compile(rf"\.(take|takeLast|drop|chunked|windowed)\(\s*({OPERAND})\s*[,)]")),
    ("cut", re.compile(rf"\b(repeat)\(\s*({OPERAND})\s*\)")),
    ("time", re.compile(
        rf"\b(delay|sleep|withTimeout|withTimeoutOrNull|postDelayed|debounce|sample|\w*[tT]imeout)\(\s*({ARITHMETIC})"
    )),
    ("range", re.compile(rf"\bin\s+({OPERAND}\s*(?:\.\.<|\.\.|until)\s*{OPERAND})")),
]
SQL = re.compile(r"\b(LIMIT|OFFSET)\s+(\d+)")
COMPARE = re.compile(
    rf"(?:(?:<=|>=|==|!=|<|(?<!-)>)\s*(?P<after>{NUMBER}))|(?:(?P<before>{NUMBER})\s*(?:<=|>=|==|!=|<|(?<!-)>))"
)


def split(text: str) -> tuple[str, str]:
    """The code of text and the content of its strings, each as text of the same length with spaces for the other part.

    Comments are in neither. A line break stays where it was, so that a position gives the same line in all three.
    """
    code, literal = [], []
    i, n = 0, len(text)
    mode = "code"
    templates: list[list] = []  # one entry for each ${ that is open: [depth of braces, mode to return to]

    def put(part: str, as_code: bool) -> None:
        code.append(part if as_code else re.sub(r"[^\n]", " ", part))
        literal.append(re.sub(r"[^\n]", " ", part) if as_code else part)

    while i < n:
        c = text[i]
        if mode == "code":
            comment = re.match(r"//[^\n]*|/\*", text[i:])
            if comment and comment.group(0) == "/*":
                depth, j = 1, i + 2
                while j < n and depth:
                    if text.startswith("/*", j):
                        depth, j = depth + 1, j + 2
                    elif text.startswith("*/", j):
                        depth, j = depth - 1, j + 2
                    else:
                        j += 1
                put(re.sub(r"[^\n]", " ", text[i:j]), True)
                i = j
            elif comment:
                put(" " * len(comment.group(0)), True)
                i += len(comment.group(0))
            elif text.startswith('"""', i):
                put('"""', True)
                mode, i = "raw", i + 3
            elif c == '"':
                put(c, True)
                mode, i = "string", i + 1
            elif c == "'" and (quoted := re.match(r"'(?:\\.|[^\\'])+'", text[i:])):
                put(" " * len(quoted.group(0)), True)
                i += len(quoted.group(0))
            elif templates and c == "{":
                templates[-1][0] += 1
                put(c, True)
                i += 1
            elif templates and c == "}":
                if templates[-1][0] == 0:
                    mode = templates.pop()[1]
                else:
                    templates[-1][0] -= 1
                put(c, True)
                i += 1
            else:
                put(c, True)
                i += 1
        elif c == "\n":
            put(c, True)
            i += 1
        elif mode == "string" and c == "\\":
            put(text[i:i + 2].replace("\n", " "), False)
            i += 2
        elif text.startswith("${", i):
            templates.append([0, mode])
            put("${", True)
            mode, i = "code", i + 2
        elif mode == "string" and c == '"':
            put(c, True)
            mode, i = "code", i + 1
        elif mode == "raw" and text.startswith('"""', i):
            put('"""', True)
            mode, i = "code", i + 3
        else:
            put(c, False)
            i += 1
    return "".join(code), "".join(literal)


def line_of(text: str, offset: int) -> int:
    return text.count("\n", 0, offset) + 1


def squeeze(expression: str) -> str:
    return re.sub(r"\s+", " ", expression.strip())


def found(text: str) -> list[tuple[str, str, int]]:
    """The limits of one file as (form, expression, line) in the order of the file."""
    code, literal = split(text)
    hits: list[tuple[int, str, str]] = []
    for form, pattern in FORMS:
        for match in pattern.finditer(code):
            if HEX.search(match.group(match.lastindex)):
                continue
            if form in ("const", "cut", "buffer") and match.group(match.lastindex) in EDGES:
                continue
            if form in ("const", "call") and not re.search(NUMBER, match.group(match.lastindex)):
                continue
            if form == "const":
                expression = f"{match.group(1)} = {squeeze(match.group(2))}"
            elif form == "range":
                expression = squeeze(match.group(1))
            elif form == "time" and match.group(1).startswith(("current", "elapsed", "now")):
                expression = squeeze(f"{match.group(1)} {match.group(2)}")
            else:
                expression = f"{match.group(1)}({squeeze(match.group(2))})"
                if form == "coerce" and not re.search(rf"{NUMBER}|\b{CONSTANT}\b|indices", match.group(2)):
                    continue
                if form == "bound" and not re.search(rf"(?<![\w.]){NUMBER}|\b{CONSTANT}\b", match.group(2)):
                    continue
                if form == "bound" and re.fullmatch(r"\s*(?:-?[01][fFLl]?\s*,[^,]*|[^,]*,\s*-?[01][fFLl]?)\s*", match.group(2)):
                    continue
            hits.append((match.start(), form, expression))
    for match in SQL.finditer(literal):
        hits.append((match.start(), "sql", f"{match.group(1)} {match.group(2)}"))
    for match in COMPARE.finditer(code):
        value = match.group("after") or match.group("before")
        if value in EDGES or re.fullmatch(r"-?0[.0]*[fFLl]?", value):
            continue
        start = code.rfind("\n", 0, match.start()) + 1
        before = squeeze(code[start:match.end()])
        if len(before) > 70:
            before = before[len(before) - 70:].split(" ", 1)[-1]
        form = "sdk" if "SDK_INT" in before else "compare"
        hits.append((match.start(), form, before))
    hits.sort()
    rows = [(form, expression, line_of(text, offset)) for offset, form, expression in hits]
    # A constant that two patterns find on one line is one limit.
    return [row for index, row in enumerate(rows) if row[0] != "const" or row not in rows[:index]]


def listing(root: pathlib.Path) -> list[tuple[str, str, str, int, int]]:
    """Every limit as (file, form, expression, position among equal ones, line)."""
    rows = []
    for module in MODULES:
        for path in sorted((root / module / "src" / "main").rglob("*.kt")):
            name = path.relative_to(root).as_posix()
            seen: dict[tuple[str, str], int] = {}
            for form, expression, line in found(path.read_text(encoding="utf-8")):
                key = (form, expression)
                seen[key] = seen.get(key, 0) + 1
                rows.append((name, form, expression, seen[key], line))
    return rows


def main(argv: list[str]) -> int:
    root = pathlib.Path(argv[1]) if len(argv) > 1 else pathlib.Path(__file__).resolve().parent.parent
    for row in listing(root):
        print("\t".join(str(part) for part in row))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
