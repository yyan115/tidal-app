#!/usr/bin/env python3
"""Chooses the unit tests that scripts/regression_proof.sh has to prove on the code of main.

A unit test that proves a fix is marked with the comment `// Fixes: <line of the changelog>` right above it. A test file that a pull request adds
or changes can hold marked tests of fixes that were merged long ago, for example when the pull request reformats every file. Such a test passes on
the code of main, because its fault is gone there, so it proves nothing about this pull request. A marked test is proved only when its fix is new:
its line is in the section Unreleased of CHANGELOG.md at the head, and it is not in that section at the base.

The script reads the test files of app/src/test and core/src/test that were added or changed between BASE and HEAD, and prints one line for each
marked test, with the parts separated by a tab:
    prove FILE METHOD    the fix is new, so the test must fail on the code of the base
    skip FILE METHOD     the fix is in the base already, so the test is not run
A file that was renamed counts as added, so that a marker that a renamed file gained is not missed. The marker holds the line of the changelog and
the method is the first `@Test fun` within the two lines under it.

Usage: scripts/regression_tests.py BASE HEAD
BASE is the commit that the pull request began from, which is the merge base with the branch that it goes into, and HEAD is its last commit.
"""
import re
import subprocess
import sys

MARKER = "// Fixes: "
TEST_FILES = ("app/src/test/*.kt", "core/src/test/*.kt")
METHOD = re.compile(r"@Test fun ([A-Za-z0-9_]+)")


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


def markers(text: str) -> list[tuple[str, str]]:
    """The line of the changelog and the method of each marked test of a file."""
    lines = text.splitlines()
    found = []
    for number, line in enumerate(lines):
        if line.strip().startswith(MARKER):
            method = METHOD.search("\n".join(lines[number:number + 3]))
            if method:
                found.append((line.strip().removeprefix(MARKER).strip(), method.group(1)))
    return found


def choose(base: str, head: str) -> list[tuple[str, str, str]]:
    new = unreleased(show(head, "CHANGELOG.md")) - unreleased(show(base, "CHANGELOG.md"))
    changed = git("diff", "--name-only", "-z", "--no-renames", "--diff-filter=AM", base, head, "--", *TEST_FILES).split("\0")
    chosen = []
    for path in sorted(path for path in changed if path):
        for line, method in markers(show(head, path)):
            chosen.append(("prove" if line in new else "skip", path, method))
    return chosen


def main(arguments: list[str]) -> int:
    if len(arguments) != 2:
        print("Usage: scripts/regression_tests.py BASE HEAD", file=sys.stderr)
        return 2
    for kind, path, method in choose(*arguments):
        print(f"{kind}\t{path}\t{method}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
