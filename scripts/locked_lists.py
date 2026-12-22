#!/usr/bin/env python3
"""Reads the lists of the locked libraries: the lock files of Gradle and the checksums in gradle/verification-metadata.xml (see build.gradle.kts).

Usage:
  scripts/locked_lists.py compare OLD NEW
    Compares two files with checksums for scripts/update_locked_libraries.sh and prints which libraries came and went. It fails when a file changed
    under the same version.
  scripts/locked_lists.py accept LISTS BRANCH
    Copies the lists in the folder LISTS over those of the checkout BRANCH, for the workflow "Locked libraries". The lists come from a job that ran a
    new version of a library or a plugin, so they are read as data that anybody could have written. Nothing is copied unless all of this holds:
    - LISTS holds the lists that BRANCH has and no other file
    - each line of a lock file has the form that Gradle writes
    - the settings of the checksums are those of BRANCH, so that no check is switched off and no file is exempt from it
    - each file of a library has one SHA-256 value, and the value of BRANCH when BRANCH knows the file under the same version
"""
import pathlib
import re
import shutil
import sys
import xml.etree.ElementTree as ET

METADATA = "gradle/verification-metadata.xml"
NAMESPACE = "{https://schema.gradle.org/dependency-verification}"
# A library with its version and the configurations that have it, the configurations without a library, or a comment.
LOCK_LINE = re.compile(r"[\w.-]+:[\w.-]+:[\w.+-]+=[\w.,-]+|empty=[\w.,-]*|#[ -~]*", re.ASCII)
PART_OF_A_NAME = re.compile(r"[\w.+-]+", re.ASCII)
SHA256 = re.compile(r"[0-9a-f]{64}")


class Refused(Exception):
    """The lists are not what scripts/update_locked_libraries.sh writes, or they contradict the lists that they replace."""


def checksums(path: pathlib.Path) -> dict[tuple, set]:
    """The SHA-256 values of each file, by group, name, version and file name. A file with two contents has a second value below the first."""
    found: dict[tuple, set] = {}
    if not path.is_file():
        return found
    for component in ET.parse(path).getroot().iter(NAMESPACE + "component"):
        for artifact in component.iter(NAMESPACE + "artifact"):
            key = (component.get("group"), component.get("name"), component.get("version"), artifact.get("name"))
            found.setdefault(key, set()).update(value.get("value") for value in artifact.iter() if value.get("value"))
    return found


def changes(before: dict[tuple, set], after: dict[tuple, set]) -> list[str]:
    """The libraries that came and went, one on each line, and the number of files."""
    changed = sorted(key for key in after if len(after[key]) != 1 or before.get(key, after[key]) != after[key])
    if changed:
        raise Refused("\n".join(f"The checksum of {file} ({group}:{name}:{version}) is not the one of the list, so the file changed under the same "
                                "version. Find out why before you trust it." for group, name, version, file in changed))
    lines = []
    for title, more, less in (("Added", after, before), ("Removed", before, after)):
        lines += [f"{title} {':'.join(library)}" for library in sorted({key[:3] for key in more} - {key[:3] for key in less})]
    return lines + [f"{len(after.keys() - before.keys())} files added to the checksums, {len(before.keys() - after.keys())} removed, {len(after)} in all."]


def changes_of_the_locks(name: str, before: str, after: str, named: set[str]) -> list[str]:
    """The versions that a lock file gained and lost without a change of the checksums, because another part of the build has the same version."""
    old, new = ({line.split("=")[0] for line in text.splitlines() if ":" in line and not line.startswith("#")} for text in (before, after))
    return [f"{title} {library} in {name}" for title, libraries in (("Added", new - old), ("Removed", old - new)) for library in sorted(libraries - named)]


def names_of_the_lists(folder: pathlib.Path) -> set[str]:
    return {METADATA, *(path.relative_to(folder).as_posix() for path in folder.rglob("*gradle.lockfile"))}


def check_locks(name: str, text: str) -> None:
    for number, line in enumerate(text.splitlines(), 1):
        if not LOCK_LINE.fullmatch(line):
            raise Refused(f"{name}:{number} is not a line of a lock file: {line[:200]!r}")


def expect(element: ET.Element, tag: str, required: set[str], optional: frozenset[str] = frozenset()) -> None:
    given = set(element.attrib)
    if element.tag != NAMESPACE + tag or not required <= given <= required | optional:
        raise Refused(f"{METADATA} has the element {element.tag!r} with {sorted(given)} where {tag} with {sorted(required)} belongs")


def settings(root: ET.Element) -> str:
    """The part of the file that says what is checked, in a form that does not depend on its layout."""
    return ET.canonicalize(ET.tostring(root[0], encoding="unicode"), strip_text=True)


def check_checksums(text: str, trusted: str) -> None:
    # Gradle writes no declaration of this kind. One can define words that stand for other text.
    if "<!" in text:
        raise Refused(f"{METADATA} holds a declaration or a comment")
    try:
        root = ET.fromstring(text)
    except ET.ParseError as error:
        raise Refused(f"{METADATA} is not a file that can be read: {error}") from error
    if root.tag != NAMESPACE + "verification-metadata" or [part.tag for part in root] != [NAMESPACE + "configuration", NAMESPACE + "components"]:
        raise Refused(f"{METADATA} does not hold the settings and the libraries, in this order")
    if settings(root) != settings(ET.fromstring(trusted)):
        raise Refused(f"{METADATA} has other settings than the branch, which say what is checked. Only a person changes them")
    for component in root[1]:
        expect(component, "component", {"group", "name", "version"})
        for artifact in component:
            expect(artifact, "artifact", {"name"})
            for name in (*component.attrib.values(), artifact.get("name", "")):
                if not PART_OF_A_NAME.fullmatch(name):
                    raise Refused(f"{METADATA} has a name that no library has: {name[:200]!r}")
            if len(artifact) != 1:
                raise Refused(f"{METADATA} has {len(artifact)} checksums for {artifact.get('name')}")
            expect(artifact[0], "sha256", {"value"}, frozenset({"origin", "reason"}))
            if len(artifact[0]) or not SHA256.fullmatch(artifact[0].get("value", "")):
                raise Refused(f"{METADATA} has no plain SHA-256 value for {artifact.get('name')}")


def accept(lists: pathlib.Path, branch: pathlib.Path) -> list[str]:
    given = {path.relative_to(lists).as_posix() for path in lists.rglob("*") if path.is_symlink() or not path.is_dir()}
    expected = names_of_the_lists(branch)
    if given != expected:
        raise Refused(f"The lists are not those of the branch. Missing: {sorted(expected - given)}. New: {sorted(given - expected)}")
    links = sorted(name for name in given if (lists / name).is_symlink())
    if links:
        raise Refused(f"The lists hold links in the place of files: {links}")
    for name in sorted(given):
        try:
            text = (lists / name).read_text(encoding="utf-8")
        except UnicodeDecodeError as error:
            raise Refused(f"{name} is not a text: {error}") from error
        if name == METADATA:
            check_checksums(text, (branch / name).read_text(encoding="utf-8"))
        else:
            check_locks(name, text)
    lines = changes(checksums(branch / METADATA), checksums(lists / METADATA))
    named = {line.partition(" ")[2] for line in lines}
    for name in sorted(given):
        if name != METADATA:
            before, after = ((folder / name).read_text(encoding="utf-8") for folder in (branch, lists))
            lines += changes_of_the_locks(name, before, after, named)
    for name in given:
        shutil.copyfile(lists / name, branch / name)
    return lines


def main(arguments: list[str]) -> int:
    if len(arguments) != 3 or arguments[0] not in ("compare", "accept"):
        print(__doc__, file=sys.stderr)
        return 2
    first, second = (pathlib.Path(argument) for argument in arguments[1:])
    try:
        lines = accept(first, second) if arguments[0] == "accept" else changes(checksums(first), checksums(second))
    except Refused as error:
        print(error, file=sys.stderr)
        return 1
    print("\n".join(lines))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
