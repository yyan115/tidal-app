#!/usr/bin/env python3
"""Chooses the unit tests that scripts/regression_proof.sh has to prove on the code of main.

A unit test that proves a fix is marked with the comment `// Fixes: <fault>` right above it, where <fault> is a line of scripts/fixed_faults.txt. A
test that covers the kind of the fault is marked with `// Fixes the kind (<form>): <fault>` (see scripts/check_fixes.py). The fault is one of its kind,
so this test fails on the code of main as well, and both are proved in the same way.

A test file that a pull request adds or changes can hold marked tests of fixes that were merged long ago, for example when the pull request reformats
every file. Such a test passes on the code of main, because its fault is gone there, so it proves nothing about this pull request. A marked test is
proved only when its fix is new: its line is under Unreleased in scripts/fixed_faults.txt or CHANGELOG.md at the head, and in neither of them at the
base.

The script reads the files of the unit tests of app and core that were added or changed between BASE and HEAD, and prints one line for each marked
test, with the parts separated by a tab:
    prove FILE METHOD    the fix is new, so the test must fail on the code of the base
    skip FILE METHOD     the fix is in the base already, so the test is not run
A file that was renamed counts as added, so that a marker that a renamed file gained is not missed. The marker holds the line of the fault and
the method is the first test within the two lines under it. Several markers can stand above one test.

Usage: scripts/regression_tests.py BASE HEAD
BASE is the commit that the pull request began from, which is the merge base with the branch that it goes into, and HEAD is its last commit.
"""
import re
import subprocess
import sys
from typing import NamedTuple

FORMS = ("rule", "table", "generated")
MARKER = re.compile(rf"// Fixes(?: the kind \(({'|'.join(FORMS)})\))?: (.+)")
# The folders of the tests that run on the build machine alone and see the code of app/src/main and core/src/main. The tests of core/src/brokenInput run
# on a device as well, and a fault of Android itself, such as its parser, does not show on the build machine. So they are not proved there.
UNIT_TESTS = ("app/src/test", "core/src/test")
METHOD = re.compile(r"@(?:Fuzz)?Test\b.*?\bfun (\w+)|\bfun (test[A-Z]\w*)\(", re.DOTALL)
# Every fault that was repaired since the last release. Under each release stands one line for each fault, and after a tab the line under Fixed of
# CHANGELOG.md that stands for it, if one does.
FAULTS = "scripts/fixed_faults.txt"
RELEASE = re.compile(r"## \[([^\]]+)\].*")


class Fault(NamedTuple):
    """A repaired fault and the line under Fixed of the changelog that stands for it, empty when none does."""
    text: str
    line: str


def faults(text: str) -> dict[str, list[Fault]]:
    """The faults of the file by the release that holds their repair, which is "Unreleased" until it is released."""
    found: dict[str, list[Fault]] = {}
    release = None
    for line in text.splitlines():
        heading = RELEASE.fullmatch(line)
        if heading:
            release = heading.group(1)
            found.setdefault(release, [])
        elif release and line.strip() and not line.startswith("#"):
            fault, _, stands_under = line.partition("\t")
            found[release].append(Fault(fault.strip(), stands_under.strip()))
    return found


class Marker(NamedTuple):
    """A marker above a test: the line of the fault, the form of a test of the kind or None for a test of the fault itself, the name of the
    test or None when no test follows, and the number of the line of the file."""
    line: str
    form: str | None
    method: str | None
    number: int


def git(*arguments: str) -> str:
    done = subprocess.run(["git", *arguments], capture_output=True, text=True, errors="replace")
    if done.returncode:
        raise SystemExit(f"git {' '.join(arguments[:2])} failed: {done.stderr.strip()}")
    return done.stdout


def show(commit: str, path: str) -> str:
    """The text of the file at the commit, or an empty text when the commit has no such file."""
    exists = subprocess.run(["git", "cat-file", "-e", f"{commit}:{path}"], capture_output=True)
    return git("show", f"{commit}:{path}") if exists.returncode == 0 else ""


def unreleased(changelog: str) -> set[str]:
    """The lines of the list under Unreleased, in all of its headings."""
    section = changelog.partition("## [Unreleased]")[2].split("\n## [")[0]
    return {line[2:].strip() for line in section.splitlines() if line.startswith("- ")}


def markers(text: str) -> list[Marker]:
    """The markers of a test file."""
    lines = text.splitlines()
    found = []
    for number, line in enumerate(lines):
        marker = MARKER.fullmatch(line.strip())
        if not marker:
            continue
        # The two lines under the marker, and under the markers and the comments that follow it.
        below = number + 1
        while below < len(lines) and lines[below].strip().startswith("//"):
            below += 1
        method = METHOD.search("\n".join(lines[below:below + 2]))
        found.append(Marker(marker.group(2).strip(), marker.group(1), (method.group(1) or method.group(2)) if method else None, number + 1))
    return found


def unreleased_lines(commit: str) -> set[str]:
    """The faults and the lines of the changelog that the commit has not released."""
    return unreleased(show(commit, "CHANGELOG.md")) | {fault.text for fault in faults(show(commit, FAULTS)).get("Unreleased", [])}


def choose(base: str, head: str) -> list[tuple[str, str, str]]:
    new = unreleased_lines(head) - unreleased_lines(base)
    changed = git("diff", "--name-only", "-z", "--no-renames", "--diff-filter=AM", base, head, "--", *(f"{folder}/*.kt" for folder in UNIT_TESTS)).split("\0")
    chosen: dict[tuple[str, str], str] = {}
    for path in sorted(path for path in changed if path):
        for marker in markers(show(head, path)):
            # A test with several markers is run once, and it is run when one of its fixes is new.
            if marker.method and chosen.get((path, marker.method)) != "prove":
                chosen[path, marker.method] = "prove" if marker.line in new else "skip"
    return [(kind, path, method) for (path, method), kind in chosen.items()]


def main(arguments: list[str]) -> int:
    if len(arguments) != 2:
        print("Usage: scripts/regression_tests.py BASE HEAD", file=sys.stderr)
        return 2
    for kind, path, method in choose(*arguments):
        print(f"{kind}\t{path}\t{method}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
