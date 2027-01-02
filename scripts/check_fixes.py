#!/usr/bin/env python3
"""Fails when a fix has no test that covers the kind of its fault, or no test that is proved on the code of main.

A test of one fault keeps that fault away. The same mistake in another place, or with another value, comes back as the next fault. So a fault under
Unreleased in scripts/fixed_faults.txt names two kinds of tests, each with a comment above the test that holds the line word for word:
    // Fixes: <line>                    the test of the fault itself. The unit test FixedLinesTest asks for it.
    // Fixes the kind (<form>): <line>  the test that covers every fault of the kind. This check asks for it.
One test can have both markers. The form says how the test covers the kind, and the check looks for the sign of the form, so that a second test of
the same single case does not count:
    rule       a test that reads the code and fails for each place that breaks a rule: a test of lint-rules, a test class with Rule in its name, or a
               test that reads the files of src/main
    table      a test that goes through the cases of the kind in a loop: every value at a limit, every answer, every place that does the same. The loop
               is in the test, or in a function that it calls and that is in the same file or in the file of an object, such as Faults.each(rows)
    generated  a test that makes its cases itself: with Random, Lincheck, the covering array or the fuzzer, or a test of core/src/brokenInput
The kind is what the fault has in common with faults that are still possible: another reader that parses the same text, another field that is restored
without a check, another list that is cut at the same limit. Look for them in the code before the test is written, and fix the ones that are found.

With BASE, two more rules hold for what the pull request changes:
- A fault that the base does not have has at least one marked unit test in app/src/test or core/src/test. scripts/regression_proof.sh runs it on
  the code of main, where it must fail. A test on a device is not run there, so it proves nothing by itself.
- scripts/fixes-without-kind.txt lists the lines whose kind no test covers, because they were fixed before this rule. The list only gets shorter. A line
  is added only in the place of one whose text changed.

A marker can also name a line of the changelog, which keeps the markers of released fixes and of entries under Added and Changed.

Usage: scripts/check_fixes.py [BASE]
BASE is the commit that the pull request goes into. The files are read from the folder of the repository.
"""
import pathlib
import re
import subprocess
import sys

from regression_tests import FAULTS, FORMS, UNIT_TESTS, Marker, faults, markers

ROOT = pathlib.Path(__file__).resolve().parent.parent
CHANGELOG = "CHANGELOG.md"
WITHOUT_KIND = "scripts/fixes-without-kind.txt"
MODULES = ("app", "core", "lint-rules")
# The folders of the code of the app itself. Every other folder of a module holds tests or what they use, also one that is added later.
CODE = ("main", "debug", "preview")
LOOP = re.compile(r"\bfor \(|\brepeat\(|\.(?:forEach|map|filter|all|any|none|associate)\w*\b")
GENERATED = re.compile(r"\bRandom\b|\bCoveringArray\b|\bLincheck\b|\bModelCheckingOptions\b|\bStressOptions\b|@FuzzTest\b")


def entries(section: str) -> list[str]:
    return [line[2:].strip() for line in section.splitlines() if line.startswith("- ")]


def fixed(fault_list: str) -> list[str]:
    """The faults that are repaired and not released."""
    return [fault.text for fault in faults(fault_list).get("Unreleased", [])]


def named(changelog: str, fault_list: str) -> set[str]:
    """Every line that a marker can name: each fault, and each line of the changelog."""
    return set(entries(changelog)) | {fault.text for release in faults(fault_list).values() for fault in release}


def listed(text: str) -> list[str]:
    return [line.strip() for line in text.splitlines() if line.strip() and not line.startswith("#")]


def test_files(root: pathlib.Path) -> dict[str, str]:
    """The text of each Kotlin file of the tests, by its path."""
    folders = [folder for module in MODULES for folder in sorted((root / module / "src").glob("*")) if folder.name not in CODE]
    return {path.relative_to(root).as_posix(): path.read_text(encoding="utf-8") for folder in folders for path in sorted(folder.rglob("*.kt"))}


def body(text: str, marker: Marker) -> str:
    """The code from the marked test to the next test of the file."""
    below = "\n".join(text.splitlines()[marker.number:])
    begin = re.search(rf"\bfun {marker.method}\b", below).end()
    end = re.search(r"\n\s*(?:@Test\b|@FuzzTest\b|// Fixes)", below[begin:])
    return below[begin:begin + end.start()] if end else below[begin:]


def functions(text: str, name: str) -> list[str]:
    """The code of each function of the file with this name, up to the next function."""
    found = []
    for start in re.finditer(rf"\bfun (?:<[^>]+> )?(?:[\w.<>?]+\.)?{name}\(", text):
        end = re.search(r"\n\s*(?:@\w+[^\n]*\s)?(?:(?:private|internal|override|suspend|inline) )*fun ", text[start.end():])
        found.append(text[start.end():start.end() + end.start()] if end else text[start.end():])
    return found


def goes_through_cases(files: dict[str, str], text: str, marker: Marker) -> bool:
    code = body(text, marker)
    if LOOP.search(code):
        return True
    called = [(text, name) for name in re.findall(r"(?<![.\w])(\w+)\(", code)]
    for owner, name in re.findall(r"\b([A-Z]\w*)\.(\w+)\(", code):
        called += [(other, name) for path, other in files.items() if pathlib.PurePosixPath(path).stem == owner]
    return any(LOOP.search(function) for source, name in called for function in functions(source, name))


def has_the_form(files: dict[str, str], path: str, marker: Marker) -> bool:
    text = files[path]
    if marker.form == "rule":
        return path.startswith("lint-rules/") or "Rule" in pathlib.PurePosixPath(path).stem or "src/main" in text
    if marker.form == "generated":
        return path.startswith(("core/src/brokenInput/", "core/src/fuzz/")) or bool(GENERATED.search(text))
    return goes_through_cases(files, text, marker)


SIGNS = {
    "rule": "is no test of lint-rules, has no Rule in the name of its class and reads no file of src/main",
    "table": "goes through no cases in a loop",
    "generated": "makes no cases with Random, Lincheck, CoveringArray or the fuzzer",
}


def problems(changelog: str, fault_list: str, files: dict[str, str], without_kind: list[str]) -> list[str]:
    """What is wrong with the markers of the kind and with the list of the lines without one."""
    found = []
    lines, covered = named(changelog, fault_list), set()
    for path, text in files.items():
        if "// Fixes" not in text:
            continue
        for number, line in enumerate(text.splitlines(), 1):
            if re.match(r"\s*// Fixes the\b", line) and not markers(line):
                found.append(f"{path}:{number}: a marker of the kind is '// Fixes the kind (<form>): <line>', and the form is one of {', '.join(FORMS)}.")
        for marker in markers(text):
            if not marker.form:
                continue
            where = f"{path}:{marker.number}"
            if marker.line not in lines:
                found.append(f"{where}: the marker names no fault of {FAULTS} and no line of the changelog, '{marker.line}'.")
            elif not marker.method:
                found.append(f"{where}: no test follows the marker.")
            elif not has_the_form(files, path, marker):
                found.append(f"{where}: {marker.method} is marked as a test of the form {marker.form}, and it {SIGNS[marker.form]}.")
            else:
                covered.add(marker.line)
    for line in fixed(fault_list):
        if line not in covered and line not in without_kind:
            found.append(f"No test covers the kind of the fault '{line}'. Mark one with '// Fixes the kind (<form>): {line}'. The forms are "
                         f"{', '.join(FORMS)}, see scripts/check_fixes.py.")
    for line in without_kind:
        if without_kind.count(line) > 1:
            found.append(f"{WITHOUT_KIND} holds '{line}' more than once.")
        if line not in lines:
            found.append(f"{WITHOUT_KIND} holds a line that is not in {FAULTS} or the changelog, '{line}'. Remove it, or write it as they do.")
        elif line in covered:
            found.append(f"A test covers the kind of '{line}' now. Remove the line from {WITHOUT_KIND}.")
    # A line that the list holds twice is found twice.
    return list(dict.fromkeys(found))


def problems_of_the_change(changelog: str, fault_list: str, files: dict[str, str], without_kind: list[str], base_changelog: str, base_faults: str,
                           base_list: list[str] | None) -> list[str]:
    """What is wrong with the faults that the pull request adds. base_list is None when the base has no such list yet."""
    found = []
    unit = {path: text for path, text in files.items() if path.startswith(tuple(f"{folder}/" for folder in UNIT_TESTS))}
    proved = {marker.line for text in unit.values() for marker in markers(text) if marker.method}
    before = named(base_changelog, base_faults)
    for line in fixed(fault_list):
        if line not in before and line not in proved:
            found.append(f"No unit test proves '{line}' on the code of main. A test on a device is not run there. Mark a test of app/src/test or "
                         f"core/src/test with '// Fixes: {line}', or the test of its kind with '// Fixes the kind (<form>): {line}'.")
    if base_list is not None:
        added = [line for line in without_kind if line not in base_list]
        reworded = [line for line in base_list if line not in named(changelog, fault_list)]
        if len(added) > len(reworded):
            found.append(f"{WITHOUT_KIND} only gets shorter. These lines are new in it: {'; '.join(added)}. Write a test of their kind.")
    return found


def at(root: pathlib.Path, commit: str, path: str) -> str | None:
    """The text of the file at the commit, or None when the commit has no such file."""
    def git(*arguments: str) -> subprocess.CompletedProcess:
        return subprocess.run(["git", "-C", str(root), *arguments], capture_output=True, text=True)
    there = git("ls-tree", "--name-only", commit, "--", path)
    if there.returncode:
        raise SystemExit(f"The commit {commit} cannot be read: {there.stderr.strip()}")
    if not there.stdout.strip():
        return None
    shown = git("show", f"{commit}:{path}")
    if shown.returncode:
        raise SystemExit(f"{path} of {commit} cannot be read: {shown.stderr.strip()}")
    return shown.stdout


def main(arguments: list[str], root: pathlib.Path = ROOT) -> int:
    if len(arguments) > 1:
        print("Usage: scripts/check_fixes.py [BASE]", file=sys.stderr)
        return 2
    changelog, files = (root / CHANGELOG).read_text(encoding="utf-8"), test_files(root)
    fault_list = (root / FAULTS).read_text(encoding="utf-8")
    without_kind = listed((root / WITHOUT_KIND).read_text(encoding="utf-8"))
    found = problems(changelog, fault_list, files, without_kind)
    if arguments:
        base_changelog, base_list = at(root, arguments[0], CHANGELOG) or "", at(root, arguments[0], WITHOUT_KIND)
        found += problems_of_the_change(changelog, fault_list, files, without_kind, base_changelog, at(root, arguments[0], FAULTS) or "",
                                        None if base_list is None else listed(base_list))
    for line in found:
        print(line)
    if found:
        return 1
    print(f"Every fix has a test of its kind. Older fixes without one, listed in {WITHOUT_KIND}: {len(without_kind)}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
