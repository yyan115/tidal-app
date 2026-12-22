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
commit that the job has checked out, which is what the base will be after the merge, and from the base. A large pull request carries its own
exception, because the change of the settings file is in the merge, and its reason shows in its diff. An exception without a reason, or for another
branch, does not count. The check names an exception that it used, with its reason, in a warning and in the summary of the job.

A pull request does not loosen the check for itself in another way:
- An exception counts once, in the pull request that adds it. One that the base has already was used, and a later branch or the branch of a fork
  with the same name gets nothing from it.
- The smaller limit of the base and the merge counts, so a higher limit counts from the next pull request on.
- A pattern of ignored_paths counts when the base has it too, so a new one counts from the next pull request on.
- The attributes of git are left out, because a .gitattributes file that calls a text file binary would take its lines out of the count. Git sees
  by the content whether a file is binary.

Usage: scripts/check_change_size.py BASE HEAD MERGED BRANCH
BASE is the commit that the pull request goes into, and HEAD is the last commit of its branch. The lines are counted between them.
MERGED is the commit of the merge of HEAD into BASE, which GitHub checks out for a pull request, and the settings are read from it.
BRANCH is the name of the branch of the pull request.
"""
import fnmatch
import json
import os
import subprocess
import sys

SETTINGS = ".github/change-size.json"
LARGEST = 5
# The empty tree, which every repository of git knows. It holds no .gitattributes file.
NO_ATTRIBUTES = "--attr-source=4b825dc642cb6eb9a060e54bf8d69288fbee4904"


class Unusable(Exception):
    """The check cannot count, so it fails."""


def git(*arguments: str) -> str:
    done = subprocess.run(["git", *arguments], capture_output=True, text=True, errors="replace")
    if done.returncode:
        raise Unusable(f"git {' '.join(arguments[:3])} failed: {done.stderr.strip()}")
    return done.stdout


def commit(name: str) -> str:
    done = None if name.startswith("-") else subprocess.run(
        ["git", "rev-parse", "--verify", "--quiet", f"{name}^{{commit}}"], capture_output=True, text=True)
    if done is None or done.returncode:
        raise Unusable(f"The commit {name} is not in this repository, so the size of the change cannot be counted. Fetch it before this check runs.")
    return done.stdout.strip()


def exists(at: str) -> bool:
    listed = subprocess.run(["git", "ls-tree", "--name-only", at, "--", SETTINGS], capture_output=True, text=True)
    return listed.returncode == 0 and bool(listed.stdout.strip())


def settings(at: str) -> dict:
    """The settings of a commit, checked, with the limit and the lists in the form that the check uses."""
    if not exists(at):
        raise Unusable(f"{SETTINGS} is not in the merge of the pull request with its base.")
    try:
        data = json.loads(git("show", f"{at}:{SETTINGS}"))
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


def in_force(base: dict, merged: dict) -> tuple[dict, list[str]]:
    """The settings that count for this pull request, and what of its settings does not count for it."""
    used = [entry.get("branch") for entry in base["exceptions"] if isinstance(entry, dict)]
    new = [pattern for pattern in merged["ignored"] if pattern not in base["ignored"]]
    notes = [f"The files of {pattern} are counted, because this pull request adds the pattern to ignored_paths. It counts from the next one on." for pattern in new]
    if merged["limit"] > base["limit"]:
        notes.append(f"The limit of {merged['limit']} lines counts from the next pull request on. This one has the limit of its base.")
    return {
        "limit": min(base["limit"], merged["limit"]),
        "ignored": [pattern for pattern in merged["ignored"] if pattern in base["ignored"]],
        "exceptions": [entry for entry in merged["exceptions"] if isinstance(entry, dict) and entry.get("branch") not in used],
        "used": used,
    }, notes


def changes(base: str, head: str) -> list[tuple[int, int, str]]:
    """The added lines, the removed lines and the path of each file that the pull request changes. A binary file has 0 and 0."""
    output = git(NO_ATTRIBUTES, "diff", "--numstat", "-z", "-M", "--no-ext-diff", f"{base}...{head}")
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


def summarize(text: str) -> None:
    """Writes a line into the summary of the job on GitHub, where the page of the run shows it."""
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
            summary.write(f"### Size of the change\n\n{text}\n\n")


def main(arguments: list[str]) -> int:
    if len(arguments) != 4:
        print("Usage: scripts/check_change_size.py BASE HEAD MERGED BRANCH", file=sys.stderr)
        return 2
    branch = arguments[3]
    try:
        base, head, merged = commit(arguments[0]), commit(arguments[1]), commit(arguments[2])
        merged_rules = settings(merged)
        rules, notes = in_force(settings(base) if exists(base) else {**merged_rules, "exceptions": []}, merged_rules)
        counted = [item for item in changes(base, head) if not any(fnmatch.fnmatchcase(item[2], pattern) for pattern in rules["ignored"])]
    except Unusable as error:
        print(f"::error::{error}")
        return 1
    added = sum(item[0] for item in counted)
    removed = sum(item[1] for item in counted)
    total, limit = added + removed, rules["limit"]
    summary = f"This pull request changes {total} lines ({added} added, {removed} removed)"
    for note in notes:
        print(note)
    if total <= limit:
        print(f"{summary}, within the limit of {limit} lines.")
        return 0
    reason = exception_of(branch, rules["exceptions"])
    if reason:
        text = f"{summary}, over the limit of {limit} lines. It has an exception for the branch {branch}: {reason}"
        # The script of the base runs without a summary after this one, and one warning is enough.
        warning = "::warning title=Exception to the size limit::" if os.environ.get("GITHUB_STEP_SUMMARY") else ""
        print(warning + " ".join(text.split()))
        summarize(text)
        return 0
    print(f"::error::{summary}, over the limit of {limit} lines in {SETTINGS}.")
    if branch in rules["used"]:
        print(f"The base has an exception for the branch {branch}. An exception counts once, in the pull request that adds it, and this one was used. Give the "
              "branch another name when this change cannot be split either.")
    print(f"The {LARGEST} largest files:")
    for lines, path in sorted(((item[0] + item[1], item[2]) for item in counted), key=lambda item: (-item[0], item[1]))[:LARGEST]:
        print(f"  {lines:>6}  {path}")
    print("Split the pull request into smaller ones. A change that cannot be split gets an exception. Add an entry like this one to exceptions in")
    print(f"{SETTINGS} in this pull request, with the reason why the change cannot be split:")
    print(f"  {json.dumps({'branch': branch, 'reason': 'The reason'})}")
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
