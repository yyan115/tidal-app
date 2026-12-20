#!/usr/bin/env python3
"""Fails when a pull request changes too many lines, because a change that large cannot be reviewed well.

Google's engineering practices call a change of 100 lines usually a reasonable size and a change of 1000 lines usually too large
(https://google.github.io/eng-practices/review/developer/small-cls.html). The limit of this project is in .github/change-size.json.

The check counts the lines that the pull request adds and removes against its base, as git diff --numstat gives them for BASE...HEAD, so a
change that the base branch got after the pull request began is not counted. Every file counts, with these rules:
- A file that git reports as binary counts as nothing.
- A renamed file counts only the lines that changed in it.
- A file that matches a pattern of ignored_paths in the settings counts as nothing. Such a file is written by a tool, and the settings give the
  reason of each pattern. A pattern holds * for any text, also across folders.

A pull request over the limit fails, unless the settings name its branch in exceptions and give a reason. The settings are read from MERGED, the
commit that the job has checked out, which is what the base will be after the merge. A pull request that was opened before the settings existed
has them there, and a limit that the base tightened after the branch began counts. A large pull request carries its own exception, because the
change of the settings file is in the merge, and its reason shows in its diff. An exception without a reason, or for another branch, does not
count. The check prints the reason of an exception that it used, so that the log of the run names it.

Usage: scripts/check_change_size.py BASE HEAD MERGED BRANCH
BASE is the commit that the pull request goes into, and HEAD is the last commit of its branch. The lines are counted between them.
MERGED is the commit of the merge of HEAD into BASE, which GitHub checks out for a pull request, and the settings are read from it.
BRANCH is the name of the branch of the pull request.
"""
import fnmatch
import json
import subprocess
import sys

SETTINGS = ".github/change-size.json"
LARGEST = 5


class Unusable(Exception):
    """The check cannot count, so it fails."""


def git(*arguments: str) -> str:
    done = subprocess.run(["git", *arguments], capture_output=True, text=True, errors="replace")
    if done.returncode:
        raise Unusable(f"git {' '.join(arguments[:2])} failed: {done.stderr.strip()}")
    return done.stdout


def commit(name: str) -> str:
    done = None if name.startswith("-") else subprocess.run(
        ["git", "rev-parse", "--verify", "--quiet", f"{name}^{{commit}}"], capture_output=True, text=True)
    if done is None or done.returncode:
        raise Unusable(f"The commit {name} is not in this repository, so the size of the change cannot be counted. Fetch it before this check runs.")
    return done.stdout.strip()


def settings(merged: str) -> dict:
    """The settings in the merge of the pull request, checked, with the limit and the lists in the form that the check uses."""
    listed = subprocess.run(["git", "ls-tree", "--name-only", merged, "--", SETTINGS], capture_output=True, text=True)
    if listed.returncode or not listed.stdout.strip():
        raise Unusable(f"{SETTINGS} is not in the merge of the pull request with its base.")
    try:
        data = json.loads(git("show", f"{merged}:{SETTINGS}"))
    except ValueError as error:
        raise Unusable(f"{SETTINGS} is not valid JSON: {error}") from error
    limit = data.get("limit") if isinstance(data, dict) else None
    if isinstance(limit, bool) or not isinstance(limit, int) or limit < 1:
        raise Unusable(f"{SETTINGS}: limit must be a whole number above zero, and it is {limit!r}.")
    ignored = data.get("ignored_paths", [])
    for entry in ignored if isinstance(ignored, list) else [None]:
        if not isinstance(entry, dict) or not str(entry.get("pattern", "")).strip() or not str(entry.get("reason", "")).strip():
            raise Unusable(f"{SETTINGS}: every entry of ignored_paths needs a pattern and a reason, and this one has not: {entry!r}.")
    exceptions = data.get("exceptions", [])
    if not isinstance(exceptions, list):
        raise Unusable(f"{SETTINGS}: exceptions must be a list.")
    return {"limit": limit, "ignored": [entry["pattern"] for entry in ignored], "exceptions": exceptions}


def changes(base: str, head: str) -> list[tuple[int, int, str]]:
    """The added lines, the removed lines and the path of each file that the pull request changes. A binary file has 0 and 0."""
    output = git("diff", "--numstat", "-z", "-M", "--no-ext-diff", f"{base}...{head}")
    parts = output.split("\0")
    files = []
    index = 0
    while index < len(parts) and parts[index]:
        added, removed, path = parts[index].split("\t", 2)
        # A renamed file has an empty path here, followed by its old path and its new path.
        index += 1
        if not path:
            path = parts[index + 1]
            index += 2
        binary = added == "-" or removed == "-"
        files.append((0 if binary else int(added), 0 if binary else int(removed), path))
    return files


def exception_of(branch: str, exceptions: list) -> str | None:
    """The reason of the first exception for the branch that has a reason."""
    for entry in exceptions:
        if isinstance(entry, dict) and entry.get("branch") == branch and isinstance(entry.get("reason"), str) and entry["reason"].strip():
            return entry["reason"].strip()
    return None


def main(arguments: list[str]) -> int:
    if len(arguments) != 4:
        print("Usage: scripts/check_change_size.py BASE HEAD MERGED BRANCH", file=sys.stderr)
        return 2
    branch = arguments[3]
    try:
        base, head, merged = commit(arguments[0]), commit(arguments[1]), commit(arguments[2])
        rules = settings(merged)
        counted = [item for item in changes(base, head) if not any(fnmatch.fnmatchcase(item[2], pattern) for pattern in rules["ignored"])]
    except Unusable as error:
        print(f"::error::{error}")
        return 1
    added = sum(item[0] for item in counted)
    removed = sum(item[1] for item in counted)
    total, limit = added + removed, rules["limit"]
    summary = f"This pull request changes {total} lines ({added} added, {removed} removed)"
    if total <= limit:
        print(f"{summary}, within the limit of {limit} lines.")
        return 0
    reason = exception_of(branch, rules["exceptions"])
    if reason:
        print(f"{summary}, over the limit of {limit} lines. It has an exception for the branch {branch}: {reason}")
        return 0
    print(f"::error::{summary}, over the limit of {limit} lines in {SETTINGS}.")
    print(f"The {LARGEST} largest files:")
    for lines, path in sorted(((item[0] + item[1], item[2]) for item in counted), key=lambda item: (-item[0], item[1]))[:LARGEST]:
        print(f"  {lines:>6}  {path}")
    print("Split the pull request into smaller ones. A change that cannot be split gets an exception. Add an entry like this one to exceptions in")
    print(f"{SETTINGS} in this pull request, with the reason why the change cannot be split:")
    print(f"  {json.dumps({'branch': branch, 'reason': 'The reason'})}")
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
