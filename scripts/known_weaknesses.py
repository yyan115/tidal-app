#!/usr/bin/env python3
"""Asks the open database OSV (https://osv.dev) which of the locked libraries have a known weakness.

A weakness of a library becomes known months or years after the library was added, so the nightly run asks every night, and the release workflow asks
before it builds anything.

The libraries are the ones of the lists that hold the build to its libraries (see build.gradle.kts): every library and plugin of the lock files, and
those that only gradle/verification-metadata.xml holds, such as ktlint. A library that is part of the release app and has a known weakness fails the
check. A library that only builds or tests the app gives a warning, because it reads the files of the project and is not on the device of anybody.

Most findings end with a newer version. A constraint raises a library that another library brings (see the version catalog), and
scripts/update_locked_libraries.sh writes the lists again. Where no newer version can be used, scripts/known-weaknesses.txt names the library, the
weaknesses and the reason why it may stay. The reason holds for these weaknesses of this version only, so the next weakness of the same library is
found again. scripts/test_known_weaknesses.py fails for a reason whose library is not in the lists any more.

The request to OSV holds the names and the versions of the libraries and nothing else. An answer that does not come after four attempts, or that is not
complete, fails the check as well, because nothing is known then.

Usage: scripts/known_weaknesses.py
The exit code is 0 when no library of the app has a weakness without a reason, 1 when one has, and 2 when the lists or the answer cannot be read.
"""
import http.client
import json
import os
import pathlib
import sys
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parent.parent
CHECKSUMS = "gradle/verification-metadata.xml"
REASONS = "scripts/known-weaknesses.txt"
# The configuration of the module app that holds what the release app is made of.
APP_LOCKS, APP_CONFIGURATION = "app/gradle.lockfile", "releaseRuntimeClasspath"
NAMESPACE = "{https://schema.gradle.org/dependency-verification}"
SERVICE = "https://api.osv.dev/v1/querybatch"
PAGE = "https://osv.dev/vulnerability/"
# OSV takes up to 1,000 questions in one request, and it gives a long answer in several pages.
QUESTIONS = 1000
PAGES = 20
SECONDS = 60
# The seconds before each further attempt. OSV answers with the status 503 now and then.
WAITS = (5, 20, 60)


class Unreadable(Exception):
    """The lists, the reasons or the answer of OSV cannot be read, so nothing is known."""


def lock_lines(path: pathlib.Path) -> dict[str, set[str]]:
    """The configurations of each library of a lock file, by group, name and version."""
    lines = [line for line in path.read_text(encoding="utf-8").splitlines() if line and not line.startswith(("#", "empty="))]
    return {library: set(configurations.split(",")) for library, _, configurations in (line.partition("=") for line in lines)}


def libraries(root: pathlib.Path) -> tuple[set[str], set[str]]:
    """Every library of the lists, and those of them that are in the release app."""
    listed: set[str] = set()
    for path in root.rglob("*gradle.lockfile"):
        if "build" not in path.relative_to(root).parts:
            listed |= lock_lines(path).keys()
    app = {library for library, configurations in lock_lines(root / APP_LOCKS).items() if APP_CONFIGURATION in configurations}
    if not app:
        raise Unreadable(f"{APP_LOCKS} names no library of {APP_CONFIGURATION}, so the libraries of the app are not known.")
    for component in ET.parse(root / CHECKSUMS).getroot().iter(NAMESPACE + "component"):
        # Gradle also records the description of a version that it read and did not choose. Only a version with a file of its own is used.
        if any(artifact.get("name", "").endswith((".jar", ".aar")) for artifact in component.iter(NAMESPACE + "artifact")):
            listed.add(":".join(component.get(part, "") for part in ("group", "name", "version")))
    return listed, app


def reasons(root: pathlib.Path) -> dict[str, set[str]]:
    """The weaknesses that scripts/known-weaknesses.txt accepts, by the library with its version."""
    found: dict[str, set[str]] = {}
    for line in (root / REASONS).read_text(encoding="utf-8").splitlines():
        if not line.strip() or line.startswith("#"):
            continue
        parts = [part.strip() for part in line.split(" | ")]
        if len(parts) != 3 or not all(parts) or parts[0].count(":") != 2 or parts[0] in found:
            raise Unreadable(f"{REASONS} needs one line for each library, with the library, the weaknesses and the reason, and not: {line}")
        found[parts[0]] = set(parts[1].split())
    return found


def request(questions: list[dict]) -> list[dict]:
    """The answers of OSV to the questions, in the same order."""
    body = json.dumps({"queries": questions}).encode()
    for wait in (*WAITS, None):
        try:
            asked = urllib.request.Request(SERVICE, body, {"Content-Type": "application/json"})
            with urllib.request.urlopen(asked, timeout=SECONDS) as answer:
                results = json.load(answer)["results"]
            if len(results) != len(questions):
                raise Unreadable(f"OSV answered {len(results)} of {len(questions)} questions.")
            return results
        except (OSError, http.client.HTTPException, ValueError, KeyError, TypeError) as error:
            refused = isinstance(error, urllib.error.HTTPError) and error.code < 500 and error.code != 429
            if refused or wait is None:
                raise Unreadable(f"OSV gave no answer that can be read: {error!r}") from None
            print(f"OSV did not answer ({error!r}). The next attempt starts in {wait} s.", flush=True)
            time.sleep(wait)
    raise AssertionError("The last attempt returns or raises.")


def weaknesses(asked: list[str]) -> dict[str, set[str]]:
    """The known weaknesses of each library that has one, as the names that OSV gives them."""
    found: dict[str, set[str]] = {}
    open_questions = [(library, "") for library in asked]
    for _ in range(PAGES):
        if not open_questions:
            return found
        now, open_questions = open_questions[:QUESTIONS], open_questions[QUESTIONS:]
        questions = []
        for library, page in now:
            name, _, version = library.rpartition(":")
            questions.append({"package": {"ecosystem": "Maven", "name": name}, "version": version} | ({"page_token": page} if page else {}))
        for (library, _), result in zip(now, request(questions)):
            if result.get("vulns"):
                found.setdefault(library, set()).update(weakness["id"] for weakness in result["vulns"])
            if result.get("next_page_token"):
                open_questions.append((library, result["next_page_token"]))
    raise Unreadable(f"OSV had more to say after {PAGES} requests.")


def judge(root: pathlib.Path) -> int:
    """Prints what is known about the libraries and gives the exit code."""
    listed, app = libraries(root)
    accepted = reasons(root)
    found = weaknesses(sorted(listed))
    open_ones = {library: sorted(names - accepted.get(library, set())) for library, names in sorted(found.items())}
    failed = False
    for library, names in open_ones.items():
        if not names:
            print(f"{library} has a known weakness and a reason in {REASONS}.")
            continue
        links = " ".join(PAGE + name for name in names)
        if library in app:
            failed = True
            print(f"::error title=Weak library in the app::{library} is in the app and has a known weakness: {links} Raise it, or give the reason in {REASONS}.")
        else:
            print(f"::warning title=Weak library of the build::{library} builds or tests the app and has a known weakness: {links}")
    for library, names in sorted(accepted.items()):
        for name in sorted(names - found.get(library, set())):
            print(f"::warning title=Reason without a weakness::OSV does not name {name} for {library} any more. Take it out of {REASONS}.")
    line = (f"OSV was asked about {len(listed)} libraries, {len(app)} of them in the app. With a known weakness: {len(found)}. "
            f"Without a reason: {sum(map(bool, open_ones.values()))}.")
    print(line)
    if summary := os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(summary, "a", encoding="utf-8") as file:
            print(line, file=file)
    return 1 if failed else 0


def main() -> int:
    try:
        return judge(ROOT)
    except (Unreadable, OSError, ET.ParseError) as error:
        print(f"::error title=Known weaknesses of the libraries::{error}")
        return 2


if __name__ == "__main__":
    sys.exit(main())
