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
A value that is gone fails, unless the entry names a "subject" and that subject is gone as well:
- "job": the key of the entry is a job name, and no job of a workflow has that name, written with * for each ${{ }} of the name.
- "test": the key of the entry is a device test, as Class#method, and no class of app/src/androidTest has a method of that name.
When the check cannot tell, the value is not allowed to go.

A value that is new, such as the budget of a new job, may not be looser than what the base allows, or a new name would be a way to a looser limit:
- A job that has a new name keeps the budget of its old name. The job is known by its key in the workflow.
- When the change takes away the value of a job or a test, a new value is held to the loosest one that goes. A job that has nothing to do with
  the one that goes is added in a pull request of its own.
- "bound" of an entry is the path of a value in the same file. A new value is held to it, as the budget of one test is to that of every test.
- Every other new value is held to the loosest value that the entry has at the base. An entry that is new in the registry has none.
waits_for of the time budgets takes the wait for another job off the time of a job, so a job that has a budget at the base may not be added there.

A value counts only when the program that uses the file can read it: a number in a comment is not a value, and neither is NaN, which is not
above or below any other number.

The way in which a limit is measured is part of the limit, and no comparison of numbers sees a change of it. The check names every file of
GATES that the pull request changes, in the summary of the job and in a warning, so that the change is read as a change of the checks.

The registry protects itself. Every entry of the registry at the base must still be in the registry of the merge, with the same direction, the
same subject and the same bound, and the value of every entry of the merge must be found. Without that, a deleted line would switch the check off. There is
no exception list and no way to switch the check off from inside a pull request. A limit is changed in a pull request of its own that the
owner of the project merges knowingly, or the rule changes. The workflow runs the version of this script that the base has as well, so that a
change of the script does not judge itself. A new kind of entry therefore needs two pull requests, the script first and the entry after it.

Usage: scripts/check_limits.py BASE MERGED
BASE is the commit that the pull request goes into, and MERGED is the commit of the merge of the branch into BASE, which GitHub checks out for a
pull request. Both exist in the repository. The files are read from them with git, and not from the working folder.
"""
import fnmatch
import json
import math
import os
import re
import subprocess
import sys

import yaml

REGISTRY = ".github/limits.json"
BUDGETS = ".github/time-budgets.json"
WORKFLOWS = ".github/workflows"
TESTS = "app/src/androidTest"
# The files that decide what the checks allow and how they measure it.
GATES = (".github/actions/*", ".github/workflows/*", ".github/*.json", ".github/*required-checks.txt", "config/detekt/*", "scripts/check_*", "scripts/limits.tsv",
         "scripts/large_composables.*", "scripts/long_functions.*", "scripts/unit_test_seconds.tsv", "scripts/device_test_seconds.tsv", "scripts/changed_tests.py", "scripts/new_tests_result.py", "scripts/device_result.sh",
         "scripts/regression_*", "scripts/test_check_*", "scripts/test_detekt_limits.py", "scripts/stack_run.py", "scripts/test_stack_run.py", "scripts/nightly_state.py",
         "scripts/nightly_halves.py", "scripts/test_nightly_jobs.py",
         "scripts/test_nightly_state.py", "scripts/test_large_composables.py", "scripts/test_limits_table.py", "scripts/test_mutation_floor.py",
         "scripts/test_pull_request_checks.py", "scripts/test_required_*")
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

    def files(self, folder: str) -> list[str]:
        """The paths of the files in a folder."""
        listed = run("ls-tree", "-r", "-z", "--name-only", self.sha, "--", folder)
        return [path for path in listed.stdout.split("\0") if path] if not listed.returncode else []

    def jobs(self) -> dict[str, set[tuple[str, str]]] | None:
        """The names of the jobs of every workflow, with * for each expression of the name, and for each name the workflow and the key of the jobs
        that have it. None when a workflow cannot be read or when there is none."""
        names: dict[str, set[tuple[str, str]]] = {}
        for path in self.files(WORKFLOWS):
            try:
                jobs = yaml.safe_load(self.read(path) or "")["jobs"]
                for key, job in jobs.items():
                    names.setdefault(re.sub(r"\$\{\{.*?\}\}", "*", str(job.get("name") or key)), set()).add((path, key))
            except (yaml.YAMLError, KeyError, TypeError, AttributeError):
                return None
        return names or None

    def has_test(self, key: str) -> bool | None:
        """Whether a class of the device tests has the test. None when the commit has no device tests to look in."""
        class_name, _, method = re.sub(r"\[[^\]]*\]$", "", key).partition("#")
        simple = re.split(r"[.$]", class_name)[-1]
        if not self.files(TESTS):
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
    if "bound" in entry and not is_path(entry["bound"]):
        return "has a bound that is not a list of keys"
    if ("path" in entry) == ("pattern" in entry):
        return "needs a path or a pattern, and not both"
    if "path" in entry:
        if not is_path(entry["path"]):
            return "has a path that is not a list of keys"
    else:
        try:
            if not isinstance(entry["pattern"], str) or re.compile(entry["pattern"]).groups != 1:
                return "has a pattern that does not have exactly one group"
        except re.error:
            return "has a pattern that is not a regular expression"
    return None


def is_path(value) -> bool:
    return isinstance(value, list) and bool(value) and all(isinstance(part, str) for part in value)


def walk(node, path: list[str], keys: tuple[str, ...], trail: tuple[str, ...]):
    """The values at the end of the path, by the keys that each * stood for. The trail is the keys that were followed, for the messages."""
    where = ".".join(trail) or "the file"
    if not path:
        if isinstance(node, bool) or not isinstance(node, (int, float)) or not math.isfinite(node):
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


def without_comments(file: str, text: str) -> str:
    """The text of a file without its comments. A string of Kotlin that holds // or /* is kept."""
    if file.endswith((".kts", ".kt")):
        return re.sub(r'("""[\s\S]*?"""|"(?:\\.|[^"\\\n])*")|//[^\n]*|/\*[\s\S]*?\*/', lambda match: match.group(1) or "", text)
    if file.endswith((".yml", ".yaml")):
        return re.sub(r"(?m)^\s*#.*\n|[ \t]+#.*$", "", text)
    return text


def values(entry: dict, text: str) -> dict[tuple[str, ...], float]:
    """The values of an entry in the text of its file, by the keys that the * of its path stood for."""
    if "pattern" in entry:
        found = re.findall(entry["pattern"], without_comments(entry["file"], text), re.MULTILINE)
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


def looser(entry: dict, value: float, limit: float) -> bool:
    return value > limit if entry["direction"] == "down" else value < limit


def loosest(entry: dict, found) -> float:
    return max(found) if entry["direction"] == "down" else min(found)


def values_at(tree: Tree, entry: dict) -> dict[tuple[str, ...], float]:
    """The values of an entry at the base, and none when the base does not have them."""
    text = tree.read(entry["file"])
    try:
        return {} if text is None else values(entry, text)
    except Missing:
        return {}


def ceiling(entry: dict, keys: tuple[str, ...], old: dict, gone: dict, base: Tree, merged: Tree) -> tuple[float, str] | None:
    """The loosest value that a new value may have, and what it is held to. None when the base has nothing to hold it to."""
    if entry.get("subject") == "job" and gone:
        places = (merged.jobs() or {}).get(keys[0], set())
        for before, value in gone.items():
            if places & (base.jobs() or {}).get(before[0], set()):
                return value, f"the value that this job had under the name {before[0]}"
    held = []
    if gone:
        held.append((loosest(entry, gone.values()), "the loosest value that this change takes away. Add a new job in a pull request of its own"))
    if "bound" in entry:
        path = ".".join(entry["bound"])
        held += [(value, f"the value of {path}") for value in values_at(base, {"file": entry["file"], "path": entry["bound"]}).values()]
    if not held and old:
        held.append((loosest(entry, old.values()), "the loosest value that the base has"))
    return (max if entry["direction"] == "down" else min)(held, key=lambda item: item[0]) if held else None


def waits(base: Tree, merged: Tree) -> list[str]:
    """The jobs whose wait for another job is newly taken off their time, although the base counts it."""
    def section(tree: Tree, name: str) -> dict:
        try:
            found = json.loads(tree.read(BUDGETS) or "{}").get(name)
        except (ValueError, AttributeError):
            return {}
        return found if isinstance(found, dict) else {}

    problems = []
    before, budgets = section(base, "waits_for"), section(base, "job_minutes")
    for pattern, source in section(merged, "waits_for").items():
        if before.get(pattern) == source:
            continue
        # A job that waits for the same job under a new name is no change.
        if pattern in before and before[pattern] not in (merged.jobs() or {before[pattern]: None}):
            continue
        held = [name for name in budgets if name == pattern or fnmatch.fnmatchcase(name, pattern)]
        if held:
            problems.append(f"{BUDGETS}: waits_for takes the wait for '{source}' off the time of {', '.join(held)}. The base counts that time, so the budget would be looser.")
    return problems


def compare(base: Tree, merged: Tree) -> tuple[list[str], list[str], int]:
    """The problems, the notes about values that are new, that moved or that are gone with their subject, and the number of values compared."""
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
        elif "bound" in old and entry.get("bound") != old["bound"]:
            problems.append(f"{REGISTRY}: the bound of the limit '{old['name']}' of {old['file']} changed. The registry keeps it.")
    problems += waits(base, merged)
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
        old = values_at(base, entry)
        gone = {}
        for keys, before in old.items():
            if keys in new:
                continue
            without_subject = False
            if entry.get("subject") == "job" and keys:
                without_subject = merged.jobs() is not None and keys[0] not in merged.jobs()
            elif entry.get("subject") == "test" and keys:
                without_subject = merged.has_test(keys[0]) is False
            if without_subject:
                gone[keys] = before
                notes.append(f"{file}: {label(entry, keys)} is gone with its {entry['subject']}.")
            else:
                reason = f"the {entry['subject']} is still there, or the check cannot tell" if entry.get("subject") else "only the budget of a job or a test that is gone may be removed"
                problems.append(f"{file}: {label(entry, keys)}, {number(before)} before, is gone from the merge, and {reason}.")
        for keys, value in new.items():
            if keys not in old:
                held = ceiling(entry, keys, old, gone, base, merged)
                if held and looser(entry, value, held[0]):
                    problems.append(f"{file}: {label(entry, keys)} is new, with {number(value)}. A new value may not be looser than {number(held[0])}, {held[1]}.")
                else:
                    notes.append(f"{file}: {label(entry, keys)} is new, with {number(value)}.")
                continue
            compared += 1
            before = old[keys]
            if looser(entry, value, before):
                problems.append(f"{file}: {label(entry, keys)} went from {number(before)} to {number(value)}. This limit may only go {entry['direction']}.")
            elif value != before:
                notes.append(f"{file}: {label(entry, keys)} went {entry['direction']} from {number(before)} to {number(value)}.")
    return problems, notes, compared


def changed_gates(base: str, merged: str) -> list[str]:
    """The files that the pull request changes and that decide what the checks allow or how they measure it."""
    listed = run("diff", "--name-only", "-z", "--no-renames", base, merged)
    if listed.returncode:
        raise Unusable(f"git diff failed: {listed.stderr.strip()}")
    return [path for path in listed.stdout.split("\0") if path and any(fnmatch.fnmatchcase(path, pattern) for pattern in GATES)]


def summarize(problems: list[str], notes: list[str], gates: list[str]) -> None:
    """Writes what the pull request does to the limits and to the checks into the summary of the job on GitHub."""
    target = os.environ.get("GITHUB_STEP_SUMMARY")
    if not target or not (problems or notes or gates):
        return
    parts = ["### Limits"]
    if problems or notes:
        parts.append("\n".join(f"- {text}" for text in problems + notes))
    if gates:
        parts.append("Files of the checks that this pull request changes. Read them as a change of what the checks allow:")
        parts.append("\n".join(f"- `{path}`" for path in gates))
    with open(target, "a", encoding="utf-8") as summary:
        summary.write("\n\n".join(parts) + "\n\n")


def main(arguments: list[str]) -> int:
    if len(arguments) != 2:
        print("Usage: scripts/check_limits.py BASE MERGED", file=sys.stderr)
        return 2
    try:
        base, merged = commit(arguments[0]), commit(arguments[1])
        problems, notes, compared = compare(Tree(base), Tree(merged))
        gates = changed_gates(base, merged)
    except Unusable as error:
        print(f"::error::{error}")
        return 1
    summarize(problems, notes, gates)
    for note in notes:
        print(note)
    if gates:
        # The script of the base runs without a summary after this one, and one warning is enough.
        warning = "::warning title=Files of the checks::" if os.environ.get("GITHUB_STEP_SUMMARY") else ""
        print(f"{warning}This pull request changes what the checks allow or how they measure it: {', '.join(gates)}")
    for problem in problems:
        print(f"::error::{problem}")
    if problems:
        return 1
    print(f"{compared} values of the limits in {REGISTRY} were kept or tightened.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))