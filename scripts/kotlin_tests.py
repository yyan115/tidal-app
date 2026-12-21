#!/usr/bin/env python3
"""Reads the declarations and the tests out of Kotlin test files, without compiling them.

scripts/changed_tests.py uses it to find the tests that a pull request adds or changes. A declaration is a class, an object or an interface with
its members, or a function or a property outside of a class. Each member has a signature, which is its text without comments and without the
differences of layout, so that two versions of a member are equal when only the layout or a comment differs. The text of a string stays part of
the signature.

The reader needs only what the code of this project uses. A construct that it cannot place makes it fail with a ParseError, and never makes it skip a
test: a file in which the number of tests that it finds differs from the number of @Test annotations is an error.
"""
import dataclasses
import re

# A member with one of these annotations, or an init block, a companion object or an override, is part of the set-up of every test of its class.
WIDE_ANNOTATIONS = {"Before", "After", "BeforeClass", "AfterClass", "Rule", "ClassRule", "JvmStatic", "Parameters", "Parameter", "BeforeEach",
                    "AfterEach"}
MODIFIERS = {"public", "private", "protected", "internal", "abstract", "open", "final", "override", "inner", "data", "enum", "sealed", "annotation",
             "value", "inline", "suspend", "operator", "infix", "tailrec", "external", "const", "lateinit", "vararg", "noinline", "crossinline",
             "companion", "expect", "actual"}
KEYWORDS = {"fun", "val", "var", "class", "interface", "object", "typealias", "init", "constructor"}
JUNIT3_BASES = {"TestCase", "LintDetectorTest", "AbstractCheckTest", "GroovyTestCase"}
IDENTIFIER = re.compile(r"[A-Za-z_][A-Za-z0-9_]*")
ANNOTATION_NAME = re.compile(r"@([\w.:]+)")
ANNOTATION_LINE = re.compile(r"(?:@[\w.:]+(?:\((?:[^()]|\([^()]*\))*\))?\s*)+")
# A line that ends with an operator, or with a word that is an infix function, goes on in the next line.
CONTINUES_AFTER = re.compile(r"(?:[=,*/%.:]|&&|\|\||->|\?:|(?<!\+)\+|(?<!-)-|\b(?:and|or|xor|shl|shr|ushr|to|until|downTo|step|in|is|as|by))\s*$")
CONTINUES_WITH = re.compile(r"(?:\.|\?\.|\?:|&&|\|\||as\b|else\b|catch\b|finally\b|where\b|by\b|(?:(?:private|internal|protected)\s+)?(?:get|set)\b|\{)")
AFTER_BRACE = re.compile(r"(?:\.|\?\.|\?:|&&|\|\||as\b|else\b|catch\b|finally\b)")
TEST_ANNOTATION = re.compile(r"@Test\b(?![.\w])")


class ParseError(ValueError):
    """A file that the reader cannot place."""


@dataclasses.dataclass(frozen=True)
class Member:
    kind: str  # fun, val, var, class, object, interface, init, companion or other
    name: str
    private: bool
    wide: bool  # part of the set-up of every test of the class
    test: bool
    annotated: bool  # marked with @Test, and not a method of a JUnit 3 class that is a test by its name
    ignored: bool
    signature: str
    shape: str  # the signature without the name of the member, so that a rename can be told from a change
    words: frozenset[str]


@dataclasses.dataclass(frozen=True)
class Declaration:
    path: str
    name: str
    fqn: str
    kind: str  # class, interface, object, fun, val, var or typealias
    private: bool
    abstract: bool
    parameterized: bool
    junit3: bool
    supers: tuple[str, ...]
    header: str
    header_shape: str
    members: tuple[Member, ...]
    words: frozenset[str]
    text: str

    @property
    def tests(self) -> list[Member]:
        """The tests that run. A test that is marked @Ignore does not."""
        return [member for member in self.members if member.test and not member.ignored]


def _template_end(text: str, index: int) -> int:
    """The index after the closing brace of a template in a string, where index follows the opening of the template."""
    depth = 1
    while index < len(text):
        char = text[index]
        if char == "{":
            depth += 1
        elif char == "}":
            depth -= 1
            if depth == 0:
                return index + 1
        elif char == '"':
            index = _string_end(text, index) - 1
        elif char == "'":
            index = _character_end(text, index) - 1
        index += 1
    return len(text)


def _string_end(text: str, start: int) -> int:
    """The index after the string literal that begins at start. A raw string ends at the last three of a row of quotes."""
    raw = text.startswith('"""', start)
    index = start + (3 if raw else 1)
    while index < len(text):
        if text.startswith("${", index):
            index = _template_end(text, index + 2)
        elif raw and text.startswith('"""', index):
            while text.startswith('"', index + 3):
                index += 1
            return index + 3
        elif not raw and text[index] == "\\":
            index += 2
        elif not raw and text[index] == '"':
            return index + 1
        else:
            index += 1
    return len(text)


def _character_end(text: str, start: int) -> int:
    """The index after the character literal that begins at start, or after the quote when it is no literal."""
    if text.startswith("\\", start + 1):
        end = text.find("'", start + 3)
        return end + 1 if 0 <= end - start <= 10 else start + 1
    return start + 3 if text.startswith("'", start + 2) else start + 1


def _block_comment_end(text: str, start: int) -> int:
    depth = 0
    index = start
    while index < len(text):
        if text.startswith("/*", index):
            depth += 1
            index += 2
        elif text.startswith("*/", index):
            depth -= 1
            index += 2
            if depth == 0:
                return index
        else:
            index += 1
    return len(text)


def blank(text: str) -> tuple[str, str]:
    """The text with comments and the content of string and character literals blanked, and the text with only the comments blanked. Both keep
    every position and every line break."""
    code, plain = list(text), list(text)

    def wipe(target: list[str], start: int, end: int, keep_breaks: bool = True) -> None:
        for position in range(start, end):
            if text[position] != "\n" or not keep_breaks:
                target[position] = " "

    index = 0
    while index < len(text):
        if text.startswith("//", index):
            end = text.find("\n", index)
            end = len(text) if end < 0 else end
            wipe(code, index, end)
            wipe(plain, index, end)
        elif text.startswith("/*", index):
            end = _block_comment_end(text, index)
            wipe(code, index, end)
            wipe(plain, index, end)
        elif text[index] == '"':
            end = _string_end(text, index)
            quotes = 3 if text.startswith('"""', index) else 1
            # The lines of a string are one line for the reader of the structure.
            wipe(code, index + quotes, max(index + quotes, end - quotes), keep_breaks=False)
        elif text[index] == "'":
            end = _character_end(text, index)
            wipe(code, index + 1, max(index + 1, end - 1))
        else:
            end = index + 1
        index = end
    return "".join(code), "".join(plain)


def _matching(code: str, start: int, high: int) -> int:
    """The index of the bracket that closes the one at start, or high when none does."""
    depth = 0
    for index in range(start, high):
        if code[index] in "([{":
            depth += 1
        elif code[index] in ")]}":
            depth -= 1
            if depth == 0:
                return index
    return high


def _next_line_continues(code: str, index: int, high: int) -> bool:
    while index < high and code[index] in " \t\n":
        index += 1
    return bool(CONTINUES_WITH.match(code, index, high))


def member_end(code: str, start: int, high: int) -> int:
    """The end of the member that begins at start. A member ends at the end of its body, or at the end of its line when the line does not go on."""
    depth = 0
    index = start
    while index < high:
        char = code[index]
        if char in "([{":
            depth += 1
        elif char in ")]}":
            depth -= 1
            if depth == 0 and char == "}":
                # The member goes on when the line goes on after the brace, or when the next line goes on with the same expression.
                follow = index + 1
                while follow < high and code[follow] in " \t":
                    follow += 1
                if follow < high and code[follow] == "\n":
                    while follow < high and code[follow] in " \t\n":
                        follow += 1
                    if not AFTER_BRACE.match(code, follow, high):
                        return index + 1
                elif follow >= high:
                    return index + 1
        elif char == ";" and depth == 0:
            return index
        elif char == "\n" and depth == 0:
            so_far = code[start:index].rstrip()
            if not (CONTINUES_AFTER.search(so_far) or ANNOTATION_LINE.fullmatch(so_far.strip() + " ") or _next_line_continues(code, index, high)):
                return index
        index += 1
    return high


def spans(code: str, low: int, high: int) -> list[tuple[int, int]]:
    """The start and the end of each member between low and high."""
    found = []
    index = low
    while True:
        while index < high and code[index] in " \t\n;":
            index += 1
        if index >= high:
            return found
        end = max(member_end(code, index, high), index + 1)
        found.append((index, end))
        index = end


def _lead(code: str, start: int, end: int) -> tuple[list[str], set[str], str, int]:
    """The annotations, the modifiers and the keyword in front of a declaration, and the index after the keyword."""
    annotations: list[str] = []
    modifiers: set[str] = set()
    index = start
    while index < end:
        while index < end and code[index] in " \t\n":
            index += 1
        if code.startswith("@", index):
            name = ANNOTATION_NAME.match(code, index)
            if not name:
                break
            annotations.append(name.group(1).split(":")[-1].split(".")[-1])
            index = name.end()
            if code.startswith("(", index):
                index = _matching(code, index, end) + 1
            continue
        word = IDENTIFIER.match(code, index)
        if not word:
            break
        if word.group() == "fun" and re.compile(r"\s+interface\b").match(code, word.end()):
            modifiers.add("fun")
        elif word.group() in KEYWORDS:
            return annotations, modifiers, word.group(), word.end()
        elif word.group() in MODIFIERS:
            modifiers.add(word.group())
        else:
            break
        index = word.end()
    return annotations, modifiers, "other", index


def _name_of(code: str, kind: str, index: int, end: int) -> tuple[str, int, int]:
    """The name that follows the keyword, and where it is."""
    if kind in ("class", "interface", "object", "typealias"):
        found = re.compile(r"\s*(\w+)").match(code, index, end)
    elif kind in ("val", "var"):
        found = re.compile(r"\s*(?:<[^>]*>\s*)?(?:[\w.<>?, ]*?\.)?(\w+)(?=[\s:=,]|$)").match(code, index, end)
    elif kind == "fun":
        found = re.compile(r"\s*(?:<[^>]*>\s*)?(?:[\w.<>?, ]*?\.)?(\w+)\s*\(").match(code, index, end)
    else:
        found = None
    return (found.group(1), found.start(1), found.end(1)) if found else ("", -1, -1)


def _signature(code: str, plain: str, start: int, end: int, skip: tuple[int, int] = (-1, -1)) -> str:
    """The text of code[start:end] without the layout, with the content of its strings, and with the name at skip replaced."""
    segment = list(code[start:end])
    literals = "".join(p for c, p in zip(code[start:end], plain[start:end]) if c != p)
    if skip[0] >= start:
        for position in range(skip[0], skip[1]):
            segment[position - start] = "\x01"
    text = re.sub(r"\s+", " ", "".join(segment))
    text = re.sub(r" ?([^\w ]) ?", r"\1", text)
    text = re.sub(r",(?=[)\]}])", "", text)
    return text.strip() + "\x00" + literals


def _words(plain: str, start: int, end: int) -> frozenset[str]:
    return frozenset(IDENTIFIER.findall(plain[start:end]))


def _member(code: str, plain: str, start: int, end: int) -> Member:
    annotations, modifiers, kind, index = _lead(code, start, end)
    name, name_start, name_end = _name_of(code, kind, index, end)
    if kind == "object" and "companion" in modifiers:
        kind = "companion"
    test = kind == "fun" and "Test" in annotations
    # A member without a name, such as an init block, cannot be told from the others, so it counts for the whole class.
    wide = bool(WIDE_ANNOTATIONS & set(annotations)) or kind in ("init", "companion", "constructor") or "override" in modifiers or (not name and not test)
    return Member(kind=kind, name=name, private="private" in modifiers, wide=wide, test=test, annotated=test, ignored="Ignore" in annotations,
                  signature=_signature(code, plain, start, end), shape=_signature(code, plain, start, end, (name_start, name_end)),
                  words=_words(plain, start, end))


def _remove_brackets(text: str, opening: str, closing: str) -> str:
    result, depth = [], 0
    for char in text:
        if char == opening:
            depth += 1
        elif char == closing and depth:
            depth -= 1
        elif not depth:
            result.append(char)
    return "".join(result)


def _supers(header: str) -> tuple[str, ...]:
    cleaned = _remove_brackets(_remove_brackets(header, "(", ")"), "<", ">")
    found = re.search(r"\b(?:class|interface|object)\s+\w+\s*:\s*([^{]*)", cleaned)
    if not found:
        return ()
    return tuple(IDENTIFIER.findall(item.strip().split(".")[-1])[0] for item in found.group(1).split(",") if IDENTIFIER.search(item))


def _mark_junit3(members: tuple[Member, ...], junit3: bool) -> tuple[Member, ...]:
    """A method of a JUnit 3 class is a test when its name begins with test, as the runner of JUnit 3 reads it."""
    if not junit3:
        return members
    return tuple(dataclasses.replace(member, test=True) if member.kind == "fun" and member.name.startswith("test") and not member.private else member
                 for member in members)


def _declaration(path: str, package: str, code: str, plain: str, start: int, end: int) -> Declaration | None:
    annotations, modifiers, kind, index = _lead(code, start, end)
    if kind not in ("class", "interface", "object", "fun", "val", "var", "typealias"):
        return None
    name, name_start, name_end = _name_of(code, kind, index, end)
    members: tuple[Member, ...] = ()
    header_end = end
    if kind in ("class", "interface", "object"):
        depth = 0
        for position in range(index, end):
            if code[position] in "([":
                depth += 1
            elif code[position] in ")]":
                depth -= 1
            elif code[position] == "{" and depth == 0:
                header_end = position
                body_end = _matching(code, position, end)
                members = tuple(_member(code, plain, low, high) for low, high in spans(code, position + 1, body_end))
                break
    header_text = code[start:header_end]
    supers = _supers(header_text)
    junit3 = bool(JUNIT3_BASES & set(supers))
    return Declaration(
        path=path, name=name, fqn=f"{package}.{name}" if package else name, kind=kind, private="private" in modifiers,
        abstract=bool({"abstract", "sealed"} & modifiers) or kind == "interface",
        parameterized="RunWith" in annotations and "Parameterized" in header_text, junit3=junit3, supers=supers,
        header=_signature(code, plain, start, header_end), header_shape=_signature(code, plain, start, header_end, (name_start, name_end)),
        members=_mark_junit3(members, junit3), words=_words(plain, start, end), text=plain[start:end])


def parse(path: str, text: str) -> list[Declaration]:
    """The declarations of a Kotlin file."""
    code, plain = blank(text)
    package = re.search(r"^\s*package\s+([\w.]+)", code, re.MULTILINE)
    # The package and the import lines are no members, and an import of everything ends with a star that would join the next line.
    code = re.sub(r"^[ \t]*(?:package|import)\b[^\n]*", lambda found: " " * len(found.group()), code, flags=re.MULTILINE)
    declarations = []
    for start, end in spans(code, 0, len(code)):
        declaration = _declaration(path, package.group(1) if package else "", code, plain, start, end)
        if declaration:
            declarations.append(declaration)
    found = sum(1 for declaration in declarations for member in declaration.members if member.annotated)
    expected = len(TEST_ANNOTATION.findall(code))
    if found != expected:
        raise ParseError(f"{path} has {expected} @Test annotations and the reader found {found} tests. A test in a class inside a class, or a "
                         "construct that the reader does not know, is the usual reason.")
    for declaration in declarations:
        for member in declaration.members:
            if member.test and not re.fullmatch(r"\w+", member.name):
                raise ParseError(f"{path}: the test {member.name!r} has a name that the runners cannot select.")
    return declarations
