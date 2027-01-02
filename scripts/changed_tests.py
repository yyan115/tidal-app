#!/usr/bin/env python3
"""Lists the tests that a pull request adds or changes, and divides them into the parts of the job "New tests, many runs".

A new or changed test runs many times before a pull request may merge: each unit test 50 times, each device test 10 times. Each device test also
runs once on every other Android version of the night, so that it cannot break on a version that it never ran on. The script reads the
Kotlin files of the tests at the base and at the head of the pull request, and lists a test when
- it is new, or its text differs from the text at the base (a difference of layout or of a comment is none),
- a member that sets up every test of its class changed, such as @Before, @After, @Rule, a companion object or the header of the class,
- a private member of its class changed and the test uses it, directly or through another member of the class,
- its class uses a helper that changed. A helper is a class, a function or a property of the test folders that no test is in. A helper counts as
  changed when it, or a helper that uses it, changed. The class counts as changed as a whole, and all of its tests are listed,
- its class names a file of the test data that changed (a fixture, an asset).
A check of the threads is only named and not listed. It runs its scenarios many times by itself in the job "Thread checks", and it changes the classes of
its process, which the tests that are repeated share. The picture tests are only named as well, because they need a job of their own (see PICTURE_TESTS).
A test that only got a new name, with the same text, is not listed: its text ran under the old name. A deleted test is not listed. The test data
that no test names, such as robolectric.properties, belongs to the whole run, and the script says so. A test that reaches a changed helper through a
value, without naming the helper or another changed helper, is not found.

The listed tests are divided into parts by the seconds that their runs take (scripts/unit_test_seconds.tsv, scripts/device_test_seconds.tsv and the
seconds of a test that neither names), so that each part ends within the time of its job. A test whose runs take longer than a part is shared by
several parts, and whole unit tests fill the room that a share leaves in its part. The job of a part compares the times with these
(scripts/check_repeat_times.py).

Usage: scripts/changed_tests.py BASE HEAD [--number N] [--api VERSION] [--screen SCREEN] [--plan FILE]
BASE and HEAD are commits. The Android version and the screen of the ten device runs come from N, by turns (see VERSIONS and SCREENS). When @SdkSuppress
keeps a listed test off that version, the next one that runs all of them takes its place. The single runs on the other versions leave out on each version
the tests that their @SdkSuppress keeps off it, and take the screens in turn from the screen of the ten runs. --api asks for that one version alone, as a run
by hand does, --screen sets the screen of every run, and a listed test that the version of --api does not run fails the script. --plan writes the jobs of the
device tests to a file, from which the run names the versions on which a test never ran (scripts/tests_by_version.py). The other checks of a pull request use a small screen on which a dp is a pixel, and a test that measures wrong by a few dp passes there and
fails at night. The script prints what it found and why. It writes the plan to the file that GITHUB_OUTPUT names and a table to GITHUB_STEP_SUMMARY, when
they are set. A file that it cannot read fails it, and so does a list that needs more parts than MAX_PARTS.
"""
import argparse
import collections
import dataclasses
import functools
import json
import math
import os
import pathlib
import re
import subprocess
import sys
from collections.abc import Collection

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import kotlin_tests  # noqa: E402

UNIT_RUNS = 50
DEVICE_RUNS = 10
# The seconds that the fifty runs of one unit test take, for a test that was never measured: a test of the core module, a test with Robolectric and a
# test of the rules of Lint. A part has 150 seconds of tests, so that it fits its time budget with its build.
UNIT_SECONDS = {"plain": 1, "robolectric": 20, "lint-rules": 100}
UNIT_SECONDS_PER_PART = 150
# A change that lists nearly every test needs more parts of that length than a run may have (MAX_PARTS). Its parts are longer then, by as much as it
# takes to fit, and up to these seconds, with which a job still fits its time budget.
UNIT_SECONDS_PER_LONG_PART = 200
# What the tests of a part may take on the runner before the part fails. A few runners of GitHub are up to four times slower than the others, and a part
# that ends there within its job is no fault of a test. So this stands just below the time after which scripts/repeat_unit_tests.sh begins no further run.
UNIT_SECONDS_LIMIT = 700
# The measured seconds of the fifty runs of each unit test that takes other than the guess of its kind, on a runner of the checks. A test with more
# seconds than a part holds is shared by several parts, and each of them runs a share of its runs (RepeatRunner.kt). scripts/write_unit_test_seconds.py
# writes the rows from the reports of runs of main. No row has to be found by hand: the job of a part compares the times with these and prints the row
# of a test that took much longer (scripts/check_repeat_times.py).
UNIT_TEST_TIMES = pathlib.Path(__file__).resolve().parent / "unit_test_seconds.tsv"


def read_seconds(path: pathlib.Path) -> dict[str, int]:
    """The rows of a file of times, each a test, a tab and whole seconds. A line that starts with # is a comment."""
    rows = [line for line in path.read_text(encoding="utf-8").splitlines() if line and not line.startswith("#")]
    seconds: dict[str, int] = {}
    for row in rows[1:]:
        name, _, value = row.partition("\t")
        if not value.isdecimal() or not int(value) or name in seconds:
            raise SystemExit(f"::error::{path.name}: the row {row!r} is not a test, a tab and a number of seconds, or its test has a row already.")
        seconds[name] = int(value)
    return seconds


@functools.cache
def times_of(path: pathlib.Path) -> dict[str, int]:
    """The rows of one of the files of times of this repository. Each is read once, and only by what needs its times."""
    return read_seconds(path)


# The device tests are divided into parts by the seconds that their ten runs take. A test that DEVICE_TEST_TIMES does not name counts DEVICE_SECONDS. A
# part has DEVICE_SECONDS_PER_PART of tests. It fails above DEVICE_SECONDS_LIMIT, which stands just below the 1,200 seconds after which its runs are cut,
# because a few runners are much slower than the others. A job needs up to 150 seconds around its tests for the emulator.
DEVICE_SECONDS = 30
DEVICE_SECONDS_PER_PART = 360
DEVICE_SECONDS_LIMIT = 1100
# The device tests whose ten runs take more than 10 seconds, on the screen and the Android version where they take longest. The values come from the
# logs of the runs of 2026-12-26 and of the nightly run of that day. Many tests are left out by an assumption on some screens and take minutes on
# others, so a value is that of the slow ones. A test with more seconds than a part holds is shared by several parts.
DEVICE_TEST_TIMES = pathlib.Path(__file__).resolve().parent / "device_test_seconds.tsv"
# The tests whose share is not worked out from their time, with the number of parts that share them. Each share is a part of its own and runs some of
# the parameters of each run (RepeatRunner.kt). The screens of the app are 43 tests of very different lengths. One share of their ten runs was measured
# on 2026-12-26 on 1440x3120@560, the largest screen of the nightly run, with Android 14 and 16, where one run of all of them takes up to 1,860
# seconds. The longest of 57 parts has 440 seconds of tests then. The longest of 60 parts would have 480, because more of the slow screens meet in
# it. A change that lists every device test needs 157 parts beside these (see MAX_PARTS).
SHARED_DEVICE_TESTS = {"io.github.yyan115.opentune.ScreenMatrixTest#everyScreenInEveryStateKeepsTheRulesOnEverySetting": 57}
# The seconds of one run of all of each of these tests, on that screen and version. The plan of the jobs of the nightly run (scripts/test_nightly_jobs.py)
# counts them, because a job there runs each test once.
SHARED_DEVICE_SECONDS = {"io.github.yyan115.opentune.ScreenMatrixTest#everyScreenInEveryStateKeepsTheRulesOnEverySetting": 1860}
# The checks of the threads, which are not repeated here.
THREAD_CHECKS = "io.github.yyan115.opentune.threads."
# The picture tests, which are not repeated here. They need the job of their own, which draws every screen at each size.
PICTURE_TESTS = "io.github.yyan115.opentune.pictures."
# The number of parts of a kind that a run may have. A change of a helper that every test uses lists every test and cannot be split, so the number is
# far above the runners of the account. GitHub starts at most 256 jobs for one job of a workflow.
MAX_PARTS = 250
# The parts of each kind that run at the same time. The account runs 40 jobs at once, and four of them stay for the short checks. The device parts take
# the longest by far, and a change waits for all of them. The jobs of their ten runs and of their single runs share the number of the device parts.
PARTS_AT_A_TIME = {"unit": 16, "device": 36}
# The Android versions of the nightly run, in order. The device runs of a pull request use one of them, by the number of the pull request.
VERSIONS = ["29", "30", "31", "32", "33", "34", "35", "36", "37.0"]
# The runner of Android leaves a test out, without a result, on a version that its @SdkSuppress excludes, and a part with such tests only ends without a
# single test. The runner reads the annotation of the test, and the one of the class only when the test has none.
SDK_LIMIT = re.compile(r"@SdkSuppress\(([^)]*)\)")
ANY_VERSION = (0, 999)  # the first and the last version of a test without the annotation
VERSION_NAMES = {"Q": 29, "R": 30, "S": 31, "S_V2": 32, "TIRAMISU": 33, "UPSIDE_DOWN_CAKE": 34, "VANILLA_ICE_CREAM": 35, "BAKLAVA": 36}
# The screens of the nightly run, with their size and density. Their number and that of the versions have no common divisor, so 45 pull requests in a row
# use every row of the night once.
SCREENS = ["720x1280@320", "1080x2400@420", "1440x3120@560", "1840x2208@420", "1600x2560@320"]
SAFE_NAME = re.compile(r"[A-Za-z_][\w.]*#\w+")


@dataclasses.dataclass(frozen=True)
class Group:
    kind: str  # unit or device
    module: str
    sources: tuple[str, ...]  # the folders with the Kotlin files that the tests of the group are built from
    resources: tuple[str, ...]  # the folders and files with the data that they read


GROUPS = (
    Group("unit", "core", ("core/src/test/kotlin", "core/src/brokenInput/kotlin", "core/src/sourceText/kotlin", "core/src/networkFaults/kotlin",
                           "core/src/repeat/kotlin", "core/src/repeatUnit/kotlin"), ("core/src/test/resources",)),
    Group("unit", "app", ("app/src/test/kotlin", "app/src/sharedTest/kotlin", "core/src/sourceText/kotlin", "core/src/networkFaults/kotlin",
                          "core/src/repeat/kotlin", "core/src/repeatUnit/kotlin"), ("app/src/test/resources",)),
    Group("unit", "lint-rules", ("lint-rules/src/test/kotlin", "core/src/repeat/kotlin", "core/src/repeatUnit/kotlin"), ()),
    Group("device", "device", ("app/src/androidTest/kotlin", "app/src/sharedTest/kotlin", "core/src/brokenInput/kotlin", "core/src/repeat/kotlin"),
          ("app/src/androidTest/assets", "app/src/androidTest/AndroidManifest.xml", "core/src/test/resources/fixtures")),
)


def git(*arguments: str, data: bytes | None = None) -> bytes:
    done = subprocess.run(["git", *arguments], input=data, capture_output=True)
    if done.returncode:
        raise SystemExit(f"::error::git {' '.join(arguments[:2])} failed: {done.stderr.decode(errors='replace').strip()}")
    return done.stdout


def list_files(commit: str, folders: tuple[str, ...]) -> list[str]:
    return [path for path in git("ls-tree", "-r", "--name-only", "-z", commit, "--", *folders).decode().split("\0") if path]


def read_files(commit: str, paths: list[str]) -> dict[str, str]:
    """The text of each file at the commit. A file that the commit does not have is left out."""
    if not paths:
        return {}
    answer = git("cat-file", "--batch", data="".join(f"{commit}:{path}\n" for path in paths).encode())
    texts, position = {}, 0
    for path in paths:
        end = answer.index(b"\n", position)
        header = answer[position:end].split()
        position = end + 1
        if header[-1] == b"missing":
            continue
        size = int(header[2])
        texts[path] = answer[position:position + size].decode(errors="replace")
        position += size + 1
    return texts


def changed_files(base: str, head: str) -> dict[str, str]:
    """The status of each changed file under the folders of the tests, A, M or D. A renamed file is a deleted one and an added one."""
    roots = sorted({folder for group in GROUPS for folder in (*group.sources, *group.resources)})
    fields = git("diff", "--name-status", "-z", "--no-renames", base, head, "--", *roots).decode().split("\0")
    return {path: status for status, path in zip(fields[0::2], fields[1::2]) if path}


def under(path: str, folders: tuple[str, ...]) -> bool:
    return any(path == folder or path.startswith(folder + "/") for folder in folders)


def declarations_of(commit: str, paths: list[str], cache: dict[str, list[kotlin_tests.Declaration]] | None = None) -> list[kotlin_tests.Declaration]:
    """The declarations of the Kotlin files among the paths. The cache holds the files that were read before, such as a file of two groups."""
    cache = cache if cache is not None else {}
    wanted = [path for path in paths if path.endswith(".kt")]
    for path, text in read_files(commit, [path for path in wanted if path not in cache]).items():
        cache[path] = kotlin_tests.parse(path, text)
    return [declaration for path in wanted for declaration in cache.get(path, [])]


@dataclasses.dataclass
class Change:
    """What changed in a class that exists at the head."""
    new: bool = False
    wide: str = ""  # why every test of the class counts as changed, or an empty text
    tests: dict[str, str] = dataclasses.field(default_factory=dict)  # the name of a test that is new or changed -> new or changed
    members: set[str] = dataclasses.field(default_factory=set)  # the names of the other members that changed


@dataclasses.dataclass(frozen=True)
class Helper:
    """A declaration without tests that changed: a helper class, or a function or property outside of a class."""
    fqn: str
    name: str
    path: str
    private: bool


def _key(declaration: kotlin_tests.Declaration) -> tuple[str, str]:
    return declaration.fqn, "class" if declaration.kind in ("class", "interface", "object") else declaration.kind


def _group_by_key(declarations: list[kotlin_tests.Declaration]) -> dict[tuple[str, str], list[kotlin_tests.Declaration]]:
    found: dict[tuple[str, str], list[kotlin_tests.Declaration]] = collections.defaultdict(list)
    for declaration in declarations:
        found[_key(declaration)].append(declaration)
    return found


def _members(declarations: list[kotlin_tests.Declaration]) -> dict[tuple[str, str], list[kotlin_tests.Member]]:
    found: dict[tuple[str, str], list[kotlin_tests.Member]] = collections.defaultdict(list)
    for declaration in declarations:
        for member in declaration.members:
            found[(member.kind, member.name)].append(member)
    return found


def _headers(declarations: list[kotlin_tests.Declaration]) -> list[str]:
    return sorted(declaration.header for declaration in declarations)


def _compare_members(change: Change, before: list[kotlin_tests.Declaration], after: list[kotlin_tests.Declaration], gone: dict) -> None:
    old, new = _members(before), _members(after)
    for member_key, members in new.items():
        known = {member.signature for member in old.get(member_key, [])}
        for member in members:
            if member.signature in known:
                continue
            if member.test:
                change.tests[member.name] = "changed" if old.get(member_key) else "new"
            elif member.wide:
                change.wide = change.wide or f"{member.name or member.kind} changed, and it sets up every test of the class"
            else:
                change.members.add(member.name)
    for member_key, members in old.items():
        if member_key in new:
            continue
        for member in members:
            if member.test:
                gone[member.shape].append(f"{before[0].fqn}#{member.name}")
            elif member.wide:
                change.wide = change.wide or f"{member.name or member.kind} was removed, and it set up every test of the class"


def compare(base: list[kotlin_tests.Declaration], head: list[kotlin_tests.Declaration]):
    """What changed between the declarations of the changed files at the base and at the head: the changes of the classes by their full name, the
    helpers that changed, and the tests that went by the shape of their text."""
    old, new = _group_by_key(base), _group_by_key(head)
    changes: dict[str, Change] = {}
    helpers: list[Helper] = []
    gone: dict[str, list[str]] = collections.defaultdict(list)
    for key, after in new.items():
        before = old.get(key, [])
        if any(declaration.tests for declaration in after):
            change = changes.setdefault(key[0], Change(new=not before))
            if not before:
                change.tests.update({member.name: "new" for declaration in after for member in declaration.tests})
                continue
            if _headers(after) != _headers(before):
                change.wide = "the header of the class changed"
            _compare_members(change, before, after, gone)
        elif before:
            # A class that lost all of its tests has tests that went.
            gone_here = [(declaration.fqn, member) for declaration in before for member in declaration.tests]
            for fqn, member in gone_here:
                gone[member.shape].append(f"{fqn}#{member.name}")
            if _headers(after) != _headers(before) or sorted(m.signature for m in _flat(after)) != sorted(m.signature for m in _flat(before)):
                helpers.append(Helper(key[0], after[0].name, after[0].path, all(declaration.private for declaration in after)))
    for key, before in old.items():
        if key not in new:
            for declaration in before:
                for member in declaration.tests:
                    gone[member.shape].append(f"{declaration.fqn}#{member.name}")
    return changes, helpers, gone


def _flat(declarations: list[kotlin_tests.Declaration]) -> list[kotlin_tests.Member]:
    return [member for declaration in declarations for member in declaration.members]


def _chain(declaration: kotlin_tests.Declaration, by_name: dict[str, list[kotlin_tests.Declaration]], seen: set[str] | None = None) -> list:
    """The declaration and the classes that it extends, as far as they are in the folders of the tests."""
    seen = seen if seen is not None else set()
    if declaration.fqn in seen:
        return []
    seen.add(declaration.fqn)
    found = [declaration]
    for name in declaration.supers:
        for parent in by_name.get(name, []):
            found.extend(_chain(parent, by_name, seen))
    return found


def uses_robolectric(chain: list[kotlin_tests.Declaration]) -> bool:
    """Whether a test of the class that the chain begins with runs with Robolectric."""
    return any(word.startswith("Robolectric") for parent in chain for word in parent.words)


def robolectric_classes(declarations: list[kotlin_tests.Declaration]) -> set[str]:
    """The classes that use Robolectric, by their full name."""
    by_name: dict[str, list[kotlin_tests.Declaration]] = collections.defaultdict(list)
    for declaration in declarations:
        by_name[declaration.name].append(declaration)
    return {declaration.fqn for declaration in declarations if uses_robolectric(_chain(declaration, by_name))}


def _changed_helpers(head_all, helpers: list[Helper], resources: list[str], by_name) -> tuple[set[str], dict[str, set[str]], list[str]]:
    """The names of the helpers that changed, those of every file and those that are private to a file, and the changed data that no class names."""
    present = {declaration.fqn for declaration in head_all}
    names = {helper.name for helper in helpers if not helper.private and helper.fqn in present}
    private: dict[str, set[str]] = collections.defaultdict(set)
    for helper in helpers:
        if helper.private and helper.fqn in present:
            private[helper.path].add(helper.name)
    unmapped = []
    for resource in resources:
        users = [declaration for declaration in head_all if resource.rsplit("/", 1)[-1] in declaration.text]
        unmapped += [] if users else [resource]
        names.update(declaration.name for declaration in users if not any(d.tests for d in _chain(declaration, by_name)))
    # A helper that uses a changed helper counts as changed too.
    grew = True
    while grew:
        grew = False
        for declaration in head_all:
            scope = names | private.get(declaration.path, set())
            if declaration.name in scope or any(d.tests for d in _chain(declaration, by_name)):
                continue
            if (declaration.words - {declaration.name}) & scope:
                # A private helper is known to its file only.
                (private[declaration.path] if declaration.private else names).add(declaration.name)
                grew = True
    return names, private, unmapped


def _narrow(chain: list[kotlin_tests.Declaration], changes: dict[str, Change]) -> set[str]:
    """The members of the class that changed, and the members that use them."""
    narrow: set[str] = set().union(*(changes[parent.fqn].members for parent in chain if parent.fqn in changes))
    grew = bool(narrow)
    while grew:
        grew = False
        for parent in chain:
            for member in parent.members:
                if member.name and not member.test and member.name not in narrow and member.words & narrow:
                    narrow.add(member.name)
                    grew = True
    return narrow


def test_classes(declarations: list[kotlin_tests.Declaration]) -> dict[str, list[str]]:
    """The classes that run tests, by their full name, with the names of their tests. A class that extends one with tests runs those tests too."""
    by_name: dict[str, list[kotlin_tests.Declaration]] = collections.defaultdict(list)
    for declaration in declarations:
        by_name[declaration.name].append(declaration)
    found = {}
    for declaration in declarations:
        tests = sorted({member.name for parent in _chain(declaration, by_name) for member in parent.tests})
        if tests and not declaration.abstract:
            found[declaration.fqn] = tests
    return found


def android_versions(test: kotlin_tests.Member, owner: kotlin_tests.Declaration) -> tuple[int, int]:
    """The first and the last Android version that run a device test of the class owner. A limit that this cannot read fails the script."""
    limit = SDK_LIMIT.search(test.signature) or SDK_LIMIT.search(owner.header)
    if not limit:
        return ANY_VERSION
    ends = dict(zip(("minSdkVersion", "maxSdkVersion"), ANY_VERSION))
    for argument in filter(None, limit.group(1).split(",")):
        end, _, value = argument.partition("=")
        name = value.rsplit(".", 1)[-1]
        version = int(name) if name.isdigit() else VERSION_NAMES.get(name)
        if end not in ends or version is None:
            raise SystemExit(f"::error::{owner.path}: @SdkSuppress({argument}) of {owner.name} cannot be read. scripts/changed_tests.py knows minSdkVersion and "
                             "maxSdkVersion with a number or a name of VERSION_NAMES.")
        ends[end] = version
    return ends["minSdkVersion"], ends["maxSdkVersion"]


def select(head_all: list[kotlin_tests.Declaration], changes: dict[str, Change], helpers: list[Helper], resources: list[str]):
    """The tests of one group that count as changed, by their name, with the reason, then the changed data that no class of the group names, then
    the shape of the text of each listed test, then the tests of the classes that use Robolectric, then the Android versions of the tests that run
    on some versions only."""
    by_name: dict[str, list[kotlin_tests.Declaration]] = collections.defaultdict(list)
    for declaration in head_all:
        by_name[declaration.name].append(declaration)
    names, private, unmapped = _changed_helpers(head_all, helpers, resources, by_name)
    selected: dict[str, str] = {}
    shapes: dict[str, str] = {}
    heavy: set[str] = set()
    versions: dict[str, tuple[int, int]] = {}
    for declaration in head_all:
        chain = _chain(declaration, by_name)
        tests: dict[str, kotlin_tests.Member] = {}
        for parent in reversed(chain):
            tests.update({member.name: member for member in parent.tests})
        if declaration.abstract or not tests:
            continue
        own = changes.get(declaration.fqn)
        wide = next((changes[parent.fqn].wide for parent in chain if parent.fqn in changes and changes[parent.fqn].wide), "")
        used = sorted((declaration.words & (names | private.get(declaration.path, set()))) - {declaration.name})
        files = sorted(resource.rsplit("/", 1)[-1] for resource in resources if resource.rsplit("/", 1)[-1] in declaration.text)
        narrow = _narrow(chain, changes)
        for name, member in tests.items():
            owner = next(parent for parent in chain if name in {m.name for m in parent.tests})
            declared = changes[owner.fqn].tests.get(name) if owner.fqn in changes else None
            if own and own.new:
                reason = "new test"
            elif declared:
                reason = f"{declared} test"
            elif wide:
                reason = wide
            elif used:
                reason = f"uses the changed {', '.join(used[:3])}"
            elif files:
                reason = f"names the changed file {', '.join(files[:3])}"
            elif member.words & narrow:
                reason = f"uses {', '.join(sorted(member.words & narrow)[:3])}, which changed in its class"
            else:
                continue
            selected[f"{declaration.fqn}#{name}"] = reason
            shapes[f"{declaration.fqn}#{name}"] = member.shape
            if uses_robolectric(chain):
                heavy.add(f"{declaration.fqn}#{name}")
            limit = android_versions(member, declaration)
            if limit != ANY_VERSION:
                versions[f"{declaration.fqn}#{name}"] = limit
    return selected, unmapped, shapes, heavy, versions


@dataclasses.dataclass
class Found:
    listed: dict[str, dict[str, str]]  # module -> test -> reason
    renamed: list[str]
    deleted: list[str]
    unmapped: list[str]
    heavy: set[str] = dataclasses.field(default_factory=set)  # the tests that use Robolectric
    threads: list[str] = dataclasses.field(default_factory=list)  # the checks of the threads
    versions: dict[str, tuple[int, int]] = dataclasses.field(default_factory=dict)  # test -> the first and the last Android version that run it
    pictures: list[str] = dataclasses.field(default_factory=list)  # the picture tests


def find(base: str, head: str) -> Found:
    """The tests of every group that count as changed between the commits."""
    status = changed_files(base, head)
    kotlin = [path for path in status if path.endswith(".kt")]
    changes, helpers, gone = compare(declarations_of(base, [path for path in kotlin if status[path] in ("M", "D")]),
                                     declarations_of(head, [path for path in kotlin if status[path] in ("M", "A")]))
    listed: dict[str, dict[str, str]] = {}
    candidates: set[str] = set()
    named: set[str] = set()
    shapes: dict[str, str] = {}
    heavy: set[str] = set()
    versions: dict[str, tuple[int, int]] = {}
    existing: set[str] = set()
    cache: dict[str, list[kotlin_tests.Declaration]] = {}
    for group in GROUPS:
        head_all = declarations_of(head, list_files(head, group.sources), cache)
        resources = sorted(path for path, state in status.items() if state in ("A", "M") and under(path, group.resources))
        listed[group.module], missing, found_shapes, found_heavy, found_versions = select(head_all, changes, helpers, resources)
        candidates.update(resources)
        named.update(set(resources) - set(missing))
        shapes.update(found_shapes)
        heavy.update(found_heavy)
        versions.update(found_versions)
        for declaration in head_all:
            existing.update(f"{declaration.fqn}#{member.name}" for member in declaration.tests)
    # A new test with the text of a test that went is that test under a new name, and its text ran before.
    renamed = []
    remaining = {shape: [name for name in names if name not in existing] for shape, names in gone.items()}
    for name in sorted({name for tests in listed.values() for name, reason in tests.items() if reason == "new test"}):
        old = remaining.get(shapes[name])
        if old:
            renamed.append(f"{old.pop(0)} is now {name}")
            for tests in listed.values():
                tests.pop(name, None)
    deleted = sorted(name for names in remaining.values() for name in names)
    threads, pictures = take_out(listed, THREAD_CHECKS), take_out(listed, PICTURE_TESTS)
    return Found(listed, sorted(renamed), deleted, sorted(candidates - named), heavy, threads, versions, pictures)


def take_out(listed: dict[str, dict[str, str]], prefix: str) -> list[str]:
    """Takes the tests whose names begin with the prefix out of every group, and gives their names."""
    names = sorted({name for tests in listed.values() for name in tests if name.startswith(prefix)})
    for tests in listed.values():
        for name in names:
            tests.pop(name, None)
    return names


def runs_on(version: str, versions: tuple[int, int]) -> bool:
    return versions[0] <= float(version) <= versions[1]


def version_for(number: int, limits: Collection[tuple[int, int]] = ()) -> str:
    """The version whose turn it is, or the next one by turns that runs every test with these limits."""
    turns = [VERSIONS[(number + step) % len(VERSIONS)] for step in range(len(VERSIONS))]
    fitting = [version for version in turns if all(runs_on(version, limit) for limit in limits)]
    if not fitting:
        raise SystemExit("::error::No Android version runs every device test that is new or changed, because of their @SdkSuppress. The change has to be split.")
    return fitting[0]


def screen_for(number: int) -> str:
    return SCREENS[number % len(SCREENS)]


def chunks(entries: list[str], seconds: dict[str, float], budget: float) -> list[list[str]]:
    """The entries in parts of nearly the same time, each with entries next to each other, so that a class stays in one part. No part takes more than
    the budget of seconds, unless it is a single entry that does."""
    total = sum(seconds[entry] for entry in entries)
    parts = max(1, math.ceil(total / budget)) if entries else 0
    result: list[list[str]] = [[] for _ in range(parts)]
    done = 0.0
    for entry in entries:
        result[min(parts - 1, int((done + seconds[entry] / 2) / (total / parts)))].append(entry)
        done += seconds[entry]
    if all(len(part) < 2 or sum(seconds[entry] for entry in part) <= budget for part in result):
        return [part for part in result if part]
    # Dividing by the middle of each entry can put long tests next to each other into one part. Filling one part after the other to the budget needs
    # the fewest parts, and the smallest time of a part that needs no more of them than that divides the entries most evenly.
    fewest = len(filled(entries, seconds, budget))
    low, high = 0, int(budget)
    while low < high:
        middle = (low + high) // 2
        if len(filled(entries, seconds, middle)) <= fewest:
            high = middle
        else:
            low = middle + 1
    return filled(entries, seconds, high)


def filled(entries: list[str], seconds: dict[str, float], capacity: float) -> list[list[str]]:
    """The entries in parts that are filled one after the other, each up to the capacity of seconds. A longer entry is a part of its own."""
    parts: list[list[str]] = []
    used = 0.0
    for entry in entries:
        if not parts or used + seconds[entry] > capacity:
            parts.append([])
            used = 0.0
        parts[-1].append(entry)
        used += seconds[entry]
    return parts


def guessed_seconds(entry: str, heavy: bool) -> int:
    """The guess for the fifty runs of a unit test, named with its module. heavy says that its class uses Robolectric."""
    module = entry.split(":")[0]
    return UNIT_SECONDS[module if module in UNIT_SECONDS else "robolectric" if heavy else "plain"]


def counted_seconds(entry: str, heavy: bool) -> int:
    """What the plan counts for the fifty runs of a unit test: what was measured, or the guess of its kind."""
    return times_of(UNIT_TEST_TIMES).get(entry, guessed_seconds(entry, heavy))


def unit_parts(seconds: dict[str, float], budget: float, apart: bool = False) -> list[list[str]]:
    """The unit tests in parts of the budget of seconds at the most. A test whose runs take longer is shared by several parts. A part holds one share
    at the most, because the report names the cases of a share after their method alone, and whole tests fill the room that a share leaves, the longest
    first. The other tests are divided as chunks does. With apart they fill the parts in the same way instead, which needs fewer parts and lets the
    tests of a class run in several of them."""
    whole = {entry: value for entry, value in seconds.items() if value <= budget}
    parts, room = [], []
    for entry, value in sorted(seconds.items()):
        if value > budget:
            shares = math.ceil(value / budget)
            parts += [[f"{entry}@{share}of{shares}"] for share in range(1, shares + 1)]
            room += [budget - value / shares] * shares
    for entry in sorted(whole, key=lambda name: (-whole[name], name)):
        index = next((index for index, left in enumerate(room) if whole[entry] <= left), None)
        if index is not None:
            room[index] -= whole.pop(entry)
            parts[index].append(entry)
        elif apart:
            room.append(budget - whole.pop(entry))
            parts.append([entry])
    return chunks(sorted(whole), whole, budget) + parts


def fitting_unit_parts(seconds: dict[str, float]) -> list[list[str]]:
    """The unit tests in parts of UNIT_SECONDS_PER_PART, or in longer ones when a run may not have so many parts. When the longest are still too many,
    the tests of a class are no longer kept together."""
    for budget in range(UNIT_SECONDS_PER_PART, UNIT_SECONDS_PER_LONG_PART, 10):
        parts = unit_parts(seconds, budget)
        if len(parts) <= MAX_PARTS:
            return parts
    parts = unit_parts(seconds, UNIT_SECONDS_PER_LONG_PART)
    return parts if len(parts) <= MAX_PARTS else unit_parts(seconds, UNIT_SECONDS_PER_LONG_PART, apart=True)


def counted_device_seconds(name: str) -> int:
    """What the plan counts for the ten runs of a device test. A test of SHARED_DEVICE_TESTS counts a whole part for each of its shares."""
    if name in SHARED_DEVICE_TESTS:
        return SHARED_DEVICE_TESTS[name] * DEVICE_SECONDS_PER_PART
    return times_of(DEVICE_TEST_TIMES).get(name, DEVICE_SECONDS)


def once_parts(names: list[str]) -> list[str]:
    """The device tests in parts that run each of them once, each part as the names of its tests with a space between them. A test of
    SHARED_DEVICE_TESTS is shared by as many parts as one run of all of it needs."""
    shares = {name: math.ceil(SHARED_DEVICE_SECONDS[name] / DEVICE_SECONDS_PER_PART) for name in names if name in SHARED_DEVICE_SECONDS}
    seconds = {name: math.ceil(counted_device_seconds(name) / DEVICE_RUNS) for name in names if name not in shares}
    parts = [" ".join(part) for part in chunks(sorted(seconds), seconds, DEVICE_SECONDS_PER_PART)]
    return parts + [f"{name}@{share}of{count}" for name, count in sorted(shares.items()) for share in range(1, count + 1)]


def device_jobs(parts: list[list[str]], names: list[str], limits: dict[str, tuple[int, int]], number: int, turn: str, screen: str | None,
                every_version: bool) -> tuple[list[str], dict[str, list[dict]]]:
    """The jobs that run the device tests, and the parts that they run, each as a text of names. The parts of the ten runs are jobs on the version whose
    turn it is. With every_version, each other version then runs every test once that its @SdkSuppress allows there. The screens go on from the screen of
    the turn, so that the eight versions use every screen. Versions with the same tests share the parts."""
    texts = [" ".join(part) for part in parts]
    jobs: dict[str, list[dict]] = {"device": [{"part": part, "api": turn, "screen": screen or screen_for(number), "runs": DEVICE_RUNS}
                                              for part in range(1, len(texts) + 1)], "once": []}
    start = VERSIONS.index(turn)
    for step in range(1, len(VERSIONS)) if every_version and names else ():
        version = VERSIONS[(start + step) % len(VERSIONS)]
        for text in once_parts([name for name in names if runs_on(version, limits.get(name, ANY_VERSION))]):
            if text not in texts:
                texts.append(text)
            jobs["once"].append({"part": texts.index(text) + 1, "api": version, "screen": screen or SCREENS[(number + step) % len(SCREENS)], "runs": 1})
    return texts, jobs


def at_a_time(ten: int, once: int) -> dict[str, int]:
    """How many jobs of the ten runs and of the single runs may run at the same time. They share the runners for the device parts by their numbers of jobs."""
    total = PARTS_AT_A_TIME["device"]
    if not ten or not once:
        return {"device": total, "once": total}
    device = min(total - 1, max(1, round(total * ten / (ten + once))))
    return {"device": device, "once": total - device}


def plan(found: Found, number: int, api: str | None = None, screen: str | None = None) -> dict:
    """The tests of each kind in parts. A unit test is named with its module, such as core:io.github.Class#method. The device tests also run once on every
    version that is not the one of the ten runs, unless a run by hand asks for one version with api."""
    entries: dict[str, dict[str, float]] = {"unit": {}, "device": {}}
    # The device tests that are divided into shares, with the number of their shares.
    shared: dict[str, int] = {}
    for group in GROUPS:
        for name in found.listed[group.module]:
            if not SAFE_NAME.fullmatch(name):
                raise SystemExit(f"::error::The test name {name} has characters that the runners cannot select.")
            if group.kind == "unit":
                entry = f"{group.module}:{name}"
                entries["unit"][entry] = counted_seconds(entry, name in found.heavy)
            elif counted_device_seconds(name) > DEVICE_SECONDS_PER_PART:
                shared[name] = SHARED_DEVICE_TESTS.get(name) or math.ceil(counted_device_seconds(name) / DEVICE_SECONDS_PER_PART)
            else:
                entries["device"][name] = counted_device_seconds(name)
    device = chunks(sorted(entries["device"]), entries["device"], DEVICE_SECONDS_PER_PART)
    device += [[f"{name}@{share}of{shares}"] for name, shares in sorted(shared.items()) for share in range(1, shares + 1)]
    result = {}
    for kind, runs, parts, count in (("unit", UNIT_RUNS, fitting_unit_parts(entries["unit"]), len(entries["unit"])),
                                     ("device", DEVICE_RUNS, device, len(entries["device"]) + len(shared))):
        if len(parts) > MAX_PARTS:
            raise SystemExit(f"::error::{count} {kind} tests changed, which needs {len(parts)} parts, and a run may have {MAX_PARTS}. "
                             "The change has to be split so that fewer tests are affected.")
        result[kind] = {"count": count, "runs": runs, "parts": parts}
    limits = {name: found.versions[name] for name in (*entries["device"], *shared) if name in found.versions}
    refused = sorted(name for name, limit in limits.items() if api and not runs_on(api, limit))
    if refused:
        raise SystemExit(f"::error::Android {api} does not run {', '.join(refused)}, because of @SdkSuppress.")
    result["device"]["api"] = api or version_for(number, limits.values())
    result["device"]["screen"] = screen or screen_for(number)
    names = sorted({*entries["device"], *shared})
    texts, jobs = device_jobs(result["device"]["parts"], names, limits, number, result["device"]["api"], screen, not api)
    if len(jobs["once"]) > MAX_PARTS:
        raise SystemExit(f"::error::{len(names)} device tests changed, which needs {len(jobs['once'])} jobs on the other Android versions, and a run may have "
                         f"{MAX_PARTS}. The change has to be split so that fewer tests are affected.")
    result["device"].update(names=names, texts=texts, jobs=jobs)
    return result


def outputs(plan_: dict) -> dict[str, str]:
    """The lines for GITHUB_OUTPUT. Each part is the names of its tests with a space between them. The device jobs are the entries of the matrix of
    their job, each with its part, its Android version, its screen and its runs."""
    unit, device = plan_["unit"], plan_["device"]
    jobs = device["jobs"]
    together = at_a_time(len(jobs["device"]), len(jobs["once"]))
    return {"unit_count": str(unit["count"]), "unit_runs": str(unit["runs"]), "unit_parts": json.dumps(list(range(1, len(unit["parts"]) + 1))),
            "unit_tests": json.dumps({str(number): " ".join(tests) for number, tests in enumerate(unit["parts"], start=1)}),
            "device_count": str(device["count"]), "device_jobs": json.dumps(jobs["device"]), "once_count": str(len(jobs["once"])),
            "once_jobs": json.dumps(jobs["once"]), "device_tests": json.dumps({str(number): text for number, text in enumerate(device["texts"], start=1)}),
            "device_at_a_time": str(together["device"]), "once_at_a_time": str(together["once"])}


def written_plan(plan_: dict) -> dict:
    """What the job that names the versions of each test reads (scripts/tests_by_version.py): the tests, the versions of the run and the tests of each job."""
    device = plan_["device"]
    jobs = [job for kind in ("device", "once") for job in device["jobs"][kind]]
    return {"tests": device["names"], "versions": sorted({job["api"] for job in jobs}, key=float),
            "jobs": [{"api": job["api"], "tests": device["texts"][job["part"] - 1].split()} for job in jobs]}


def report(found: Found, plan_: dict) -> str:
    rows = [(module, name, reason) for module, tests in found.listed.items() for name, reason in sorted(tests.items())]
    text = []
    if not rows:
        text.append(f"No {'other ' if found.threads or found.pictures else ''}test was added or changed, so no test runs again.")
    else:
        unit, device = plan_["unit"], plan_["device"]
        once = device["jobs"]["once"]
        text.append(f"{unit['count']} unit tests run {unit['runs']} times, in {len(unit['parts'])} parts. "
                    f"{device['count']} device tests run {device['runs']} times on Android {device['api']} with the screen {device['screen']}, "
                    f"in {len(device['parts'])} parts"
                    + (f", and once on each of the Android versions {', '.join(sorted({job['api'] for job in once}, key=float))}, in {len(once)} jobs" if once else "")
                    + ".\n")
        text += ["| Group | Test | Reason |", "| --- | --- | --- |"]
        text += [f"| {module} | {name.removeprefix('io.github.yyan115.opentune.')} | {reason} |" for module, name, reason in rows]
    for title, items in (("Checks of the threads, which the job Thread checks runs", found.threads),
                         ("Picture tests, which the job Picture tests runs", found.pictures),
                         ("Renamed with the same text, so not listed", found.renamed), ("Deleted", found.deleted),
                         ("Test data that no test names, so it belongs to the whole run", found.unmapped)):
        if items:
            text.append(f"\n{title}:\n" + "\n".join(f"- {item}" for item in items))
    return "\n".join(text) + "\n"


def main(arguments: list[str]) -> int:
    parser = argparse.ArgumentParser(description="Lists the tests that a pull request adds or changes.")
    parser.add_argument("base")
    parser.add_argument("head")
    parser.add_argument("--number", type=int, default=0)
    parser.add_argument("--api", choices=VERSIONS)
    parser.add_argument("--screen", choices=SCREENS)
    parser.add_argument("--plan", type=pathlib.Path, help="write the jobs of the device tests to this file")
    options = parser.parse_args(arguments)
    try:
        found = find(options.base, options.head)
        plan_ = plan(found, options.number, options.api, options.screen)
    except kotlin_tests.ParseError as error:
        print(f"::error::{error}")
        return 1
    if options.plan:
        options.plan.write_text(json.dumps(written_plan(plan_)), encoding="utf-8")
    text = report(found, plan_)
    print(text)
    if os.environ.get("GITHUB_OUTPUT"):
        with open(os.environ["GITHUB_OUTPUT"], "a") as output:
            output.writelines(f"{key}={value}\n" for key, value in outputs(plan_).items())
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
            summary.write("### Tests that are new or changed\n\n" + text + "\n")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
