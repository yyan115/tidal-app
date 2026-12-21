#!/usr/bin/env python3
"""Fails when a pull request loosens a limit that the project has set for itself.

The rule of the project is that a limit only gets tighter. A time limit never goes up and a floor never goes down. The registry in
.github/limits.json lists every limit. Each entry gives the file that holds the limit, how to find its value, and the direction in which it
may move, "down" for a time limit and "up" for a floor. An entry finds its value in one of two ways:
- "path" is a list of keys in a JSON file. A * in it stands for all keys of an object, so one entry covers the budget of every job.
- "pattern" is a regular expression with one group for a text file. It must match exactly once, and the group is the value.

The check compares the values at the base of the pull request with the values in the merge of the pull request into its base. The merge is the commit
that the job has checked out, so that a limit that the base tightened after the branch began is not blamed on the pull request, and a limit of the
branch that the base does not have yet is not lost. A value that moved the wrong way fails the check.
A value that is new is allowed, because a new job gets its own budget. A value that is gone fails, unless the entry names a "subject" and that
subject is gone as well:
- "job": the key of the entry is a job name, and no job of .github/workflows/check.yml or of .github/workflows/new-tests.yml has that name, written with *
  for each ${{ }} of the name.
- "test": the key of the entry is a device test, as Class#method, and no class of app/src/androidTest has a method of that name.
When the check cannot tell, the value is not allowed to go.

The registry protects itself. Every entry of the registry at the base must still be in the registry of the merge, with the same direction and
the same subject, and the value of every entry of the merge must be found. Without that, a deleted line would switch the check off. There is
no exception list and no way to switch the check off from inside a pull request. A limit is changed in a pull request of its own that the
owner of the project merges knowingly, or the rule changes.

Usage: scripts/check_limits.py BASE MERGED
BASE is the commit that the pull request goes into, and MERGED is the commit of the merge of the branch into BASE, which GitHub checks out for a
pull request. Both exist in the repository. The files are read from them with git, and not from the working folder.
"""
import json
import re
import subprocess
import sys

REGISTRY = ".github/limits.json"
# The workflows whose jobs have a time budget in .github/time-budgets.json.
WORKFLOWS = (".github/workflows/check.yml", ".github/workflows/new-tests.yml")
TESTS = "app/src/androidTest"
DIRECTIONS = ("down", "up")
SUBJECTS = (None, "job", "test")


class Unusable(Exception):
    """The check cannot compare, so it fails."""


class Missing(Exception):
    """The value of a limit is not in its file."""


def run(*arguments: str) -> subprocess.CompletedProcess:
    return subprocess.run(["git", *arguments], capture_output=True, text=True, errors="replace")


def commit(name: str) -> str:
    done = None if name.startswith("-") else run("rev-parse", "--verify", "--quiet", f"{name}^{{commit}}")
    if done is None or done.returncode:
        raise Unusable(f"The commit {name} is not in this repository, so the limits cannot be compared. Fetch it before this check runs.")
    return done.stdout.strip()


def job_names(text: str) -> set[str]:
    """The names of the jobs of a workflow, with * for each expression of the name."""
    names: set[str] = set()
    identifier: str | None = None
    named = False
    in_jobs = False
    for line in text.splitlines():
        if re.fullmatch(r"jobs:\s*", line):
            in_jobs = True
        elif in_jobs and line[:1].isalpha():
            break
        elif in_jobs and (job := re.fullmatch(r"  ([\w-]+):\s*", line)):
            if identifier and not named:
                names.add(identifier)
            identifier, named = job.group(1), False
        elif in_jobs and (name := re.fullmatch(r"    name:\s*(.+?)\s*", line)):
            names.add(re.sub(r"\$\{\{.*?\}\}", "*", name.group(1).strip("\"'")))
            named = True
    if identifier and not named:
        names.add(identifier)
    return names


class Tree:
    """The files of one commit."""

    def __init__(self, sha: str):
        self.sha = sha
        self.cache: dict[str, str | None] = {}

    def read(self, path: str) -> str | None:
        """The text of the file, or None when the commit has no such file."""
        if path not in self.cache:
            listed = run("ls-tree", "-z", "--name-only", self.sha, "--", path)
            if listed.returncode:
                raise Unusable(f"git ls-tree failed for {path}: {listed.stderr.strip()}")
            if path not in listed.stdout.split("\0"):
                self.cache[path] = None
            else:
                shown = run("show", f"{self.sha}:{path}")
                if shown.returncode:
                    raise Unusable(f"git show failed for {path}: {shown.stderr.strip()}")
                self.cache[path] = shown.stdout
        return self.cache[path]

    def jobs(self) -> set[str] | None:
        """The names of the jobs of the workflows with time budgets, with * for each expression of the name. None when they have no jobs."""
        names: set[str] = set()
        for path in WORKFLOWS:
            names |= job_names(self.read(path) or "")
        return names or None

    def has_test(self, key: str) -> bool | None:
        """Whether a class of the device tests has the test. None when the commit has no device tests to look in."""
        class_name, _, method = re.sub(r"\[[^\]]*\]$", "", key).partition("#")
        simple = re.split(r"[.$]", class_name)[-1]
        listed = run("ls-tree", "-r", "-z", "--name-only", self.sha, "--", TESTS)
        if listed.returncode or not listed.stdout.strip("\0"):
            return None
        # The files that mention the class, as sha:path.
        found = run("grep", "-l", "-F", "-e", f"class {simple}", self.sha, "--", TESTS)
        declaration = re.compile(rf"\bclass\s+{re.escape(simple)}\b")
        call = re.compile(rf"(?<!\w){re.escape(method)}`?\s*\(")
        for line in found.stdout.splitlines():
            text = self.read(line.removeprefix(f"{self.sha}:")) or ""
            if declaration.search(text) and call.search(text):
                return True
        return False


def load(tree: Tree, strict: bool) -> tuple[dict[tuple, dict], list[str]]:
    """The entries of the registry of a commit by their identity, which is the file and the way to find the value, and the problems of the
    registry. A registry that is not at the commit has no entries. The base may have entries that are not valid, and they are left out."""
    text = tree.read(REGISTRY)
    problems: list[str] = []
    entries: dict[tuple, dict] = {}
    if text is None:
        return entries, ([f"{REGISTRY} is not in the merge of the pull request with its base."] if strict else [])
    try:
        listed = json.loads(text)["limits"]
        if not isinstance(listed, list):
            raise TypeError
    except (ValueError, KeyError, TypeError):
        return entries, ([f"{REGISTRY} is not valid: it needs a list called limits."] if strict else [])
    for number, entry in enumerate(listed, 1):
        found = invalid(entry)
        if found:
            problems.append(f"{REGISTRY}: entry {number} {found}.")
            continue
        key = (entry["file"], tuple(entry["path"])) if "path" in entry else (entry["file"], entry["pattern"])
        if key in entries:
            problems.append(f"{REGISTRY}: entry {number} lists {entry['file']} with the same path or pattern as an earlier entry.")
        entries[key] = entry
    return entries, problems if strict else []


def invalid(entry) -> str | None:
    """What is wrong with an entry of the registry, if anything."""
    if not isinstance(entry, dict):
        return "is not an object"
    for field in ("name", "file"):
        if not isinstance(entry.get(field), str) or not entry[field].strip():
            return f"has no {field}"
    if entry.get("direction") not in DIRECTIONS:
        return "has a direction that is not down or up"
    if entry.get("subject") not in SUBJECTS:
        return "has a subject that is not job or test"
    if ("path" in entry) == ("pattern" in entry):
        return "needs a path or a pattern, and not both"
    if "path" in entry:
        if not isinstance(entry["path"], list) or not entry["path"] or not all(isinstance(part, str) for part in entry["path"]):
            return "has a path that is not a list of keys"
    else:
        try:
            if not isinstance(entry["pattern"], str) or re.compile(entry["pattern"]).groups != 1:
                return "has a pattern that does not have exactly one group"
        except re.error:
            return "has a pattern that is not a regular expression"
    return None


def walk(node, path: list[str], keys: tuple[str, ...], trail: tuple[str, ...]):
    """The values at the end of the path, by the keys that each * stood for. The trail is the keys that were followed, for the messages."""
    where = ".".join(trail) or "the file"
    if not path:
        if isinstance(node, bool) or not isinstance(node, (int, float)):
            raise Missing(f"{where} is not a number")
        yield keys, node
        return
    if not isinstance(node, dict):
        raise Missing(f"{where} is not an object")
    if path[0] == "*":
        for key, child in node.items():
            yield from walk(child, path[1:], keys + (key,), trail + (key,))
    elif path[0] in node:
        yield from walk(node[path[0]], path[1:], keys, trail + (path[0],))
    else:
        raise Missing(f"{where} has no {path[0]}")


def values(entry: dict, text: str) -> dict[tuple[str, ...], float]:
    """The values of an entry in the text of its file, by the keys that the * of its path stood for."""
    if "pattern" in entry:
        found = re.findall(entry["pattern"], text, re.MULTILINE)
        if len(found) != 1:
            raise Missing(f"the pattern matches {len(found)} times and must match once")
        try:
            return {(): float(found[0])}
        except ValueError:
            raise Missing(f"'{found[0]}' is not a number") from None
    try:
        return dict(walk(json.loads(text), entry["path"], (), ()))
    except ValueError as error:
        raise Missing(f"the file is not valid JSON: {error}") from error


def number(value: float) -> str:
    return str(int(value)) if float(value).is_integer() else str(value)


def label(entry: dict, keys: tuple[str, ...]) -> str:
    return f"{entry['name']}, {' / '.join(keys)}" if keys else entry["name"]


def compare(base: Tree, merged: Tree) -> tuple[list[str], list[str], int]:
    """The problems, the notes about values that are new or gone with their subject, and the number of values compared."""
    old_entries, _ = load(base, strict=False)
    entries, problems = load(merged, strict=True)
    notes: list[str] = []
    compared = 0
    for key, old in old_entries.items():
        entry = entries.get(key)
        if entry is None:
            problems.append(f"{REGISTRY}: the limit '{old['name']}' of {old['file']} is no longer listed. A limit is never removed from the registry.")
        elif entry["direction"] != old["direction"] or entry.get("subject") != old.get("subject"):
            problems.append(f"{REGISTRY}: the direction or the subject of the limit '{old['name']}' of {old['file']} changed. The registry keeps both.")
    for entry in entries.values():
        file = entry["file"]
        new_text = merged.read(file)
        if new_text is None:
            problems.append(f"{file}: {entry['name']} cannot be found, because the file is not in the merge of the pull request with its base.")
            continue
        try:
            new = values(entry, new_text)
        except Missing as error:
            problems.append(f"{file}: {entry['name']} cannot be found, because {error}.")
            continue
        old_text = base.read(file)
        try:
            old = {} if old_text is None else values(entry, old_text)
        except Missing:
            old = {}
        for keys, value in new.items():
            if keys not in old:
                notes.append(f"{file}: {label(entry, keys)} is new, with {number(value)}.")
                continue
            compared += 1
            before = old[keys]
            if (entry["direction"] == "down" and value > before) or (entry["direction"] == "up" and value < before):
                problems.append(f"{file}: {label(entry, keys)} went from {number(before)} to {number(value)}. This limit may only go {entry['direction']}.")
            elif value != before:
                notes.append(f"{file}: {label(entry, keys)} went {entry['direction']} from {number(before)} to {number(value)}.")
        for keys, before in old.items():
            if keys in new:
                continue
            gone = None
            if entry.get("subject") == "job" and keys:
                gone = merged.jobs() is not None and keys[0] not in merged.jobs()
            elif entry.get("subject") == "test" and keys:
                gone = merged.has_test(keys[0]) is False
            if gone:
                notes.append(f"{file}: {label(entry, keys)} is gone with its {entry['subject']}.")
            else:
                reason = f"the {entry['subject']} is still there, or the check cannot tell" if entry.get("subject") else "only the budget of a job or a test that is gone may be removed"
                problems.append(f"{file}: {label(entry, keys)}, {number(before)} before, is gone from the merge, and {reason}.")
    return problems, notes, compared


def main(arguments: list[str]) -> int:
    if len(arguments) != 2:
        print("Usage: scripts/check_limits.py BASE MERGED", file=sys.stderr)
        return 2
    try:
        base, merged = commit(arguments[0]), commit(arguments[1])
        problems, notes, compared = compare(Tree(base), Tree(merged))
    except Unusable as error:
        print(f"::error::{error}")
        return 1
    for note in notes:
        print(note)
    for problem in problems:
        print(f"::error::{problem}")
    if problems:
        return 1
    print(f"{compared} values of the limits in {REGISTRY} were kept or tightened.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
