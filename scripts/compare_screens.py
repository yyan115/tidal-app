#!/usr/bin/env python3
"""Compares the place and the size of every element of every screen on a phone with the same screen on the build machine.

The picture tests draw the screens on the build machine. They tell the truth about a phone only when both put every element in the same place. ScreenMatrixTest writes the
places on an emulator, and the picture tests write them on the build machine, each in dp and in the same lines (ScreenPlaces.kt).

Usage: scripts/compare_screens.py PHONE_FOLDER BUILD_FOLDER
An element differs when its left or upper edge, its width or its height is more than 1 dp away, when it says something else, or when only one side has it. A difference that
is right stands in scripts/screen_differences.tsv with its reason. A row that no screen needs any more fails too, so the list only gets shorter (.github/limits.json).
"""
import collections
import pathlib
import sys

KNOWN = pathlib.Path(__file__).resolve().parent / "screen_differences.tsv"
MOST_DP = 1.0
SIDES = ("left", "top", "width", "height")

# A render is the screen, its state, the theme, the size of the text, the screen of the phone and the direction. Its elements are known by their way from the window.
Render = tuple[str, ...]
Element = tuple[str, tuple[float, ...]]


def read(folder: pathlib.Path) -> dict[Render, dict[str, Element]]:
    """The elements of each render in the files of a folder."""
    renders: dict[Render, dict[str, Element]] = {}
    for file in sorted(folder.rglob("*.tsv")):
        current: dict[str, Element] = {}
        for line in file.read_text(encoding="utf-8").splitlines():
            cells = line.split("\t")
            if cells[0] == "#":
                current = renders[tuple(cells[1:])] = {}
            elif line:
                current[cells[0]] = cells[1], tuple(map(float, cells[2:]))
    return renders


def difference(phone: Element | None, build: Element | None) -> str | None:
    """How an element of the build machine differs from the one of the phone, or None."""
    if phone is None:
        return "only on the build machine"
    if build is None:
        return "only on the phone"
    if phone[0] != build[0]:
        return f"says \"{build[0]}\" on the build machine"
    away = [f"{side} {there:g} and not {here:g} dp" for side, here, there in zip(SIDES, phone[1], build[1]) if abs(here - there) > MOST_DP]
    return ", ".join(away) or None


def differences(phone: dict[Render, dict[str, Element]], build: dict[Render, dict[str, Element]]) -> dict[tuple[str, str], list[str]]:
    """What differs, by the screen and the element. An element that says nothing is named by its way, and a state that one side did not draw by its name."""
    found = collections.defaultdict(list)
    for screen, state in {render[:2] for render in phone} ^ {render[:2] for render in build}:
        found[screen, f"[{state}]"].append("drawn on one side only")
    for render in phone.keys() & build.keys():
        for way in phone[render].keys() | build[render].keys():
            here, there = phone[render].get(way), build[render].get(way)
            if said := difference(here, there):
                found[render[0], (here or there)[0] or f"({way})"].append(f"{said} ({', '.join(render[1:])})")
    return {key: sorted(value) for key, value in sorted(found.items())}


def known(text: str) -> dict[tuple[str, str], str]:
    """The reason of each difference that is right, by the screen and the element."""
    rows = [line.split("\t") for line in text.splitlines() if line and not line.startswith("#")]
    for row in rows:
        if len(row) != 3 or not row[2].strip():
            raise ValueError(f"This is no row with a screen, an element and a reason: {row}")
    return {(screen, element): reason for screen, element, reason in rows}


def problems(phone: dict[Render, dict[str, Element]], build: dict[Render, dict[str, Element]], reasons: dict[tuple[str, str], str]) -> list[str]:
    if not phone.keys() & build.keys():
        return ["No screen was written on both sides, so nothing was compared."]
    found = differences(phone, build)
    said = [f"{screen}, {element}: {texts[0]}, in {len(texts)} renders" for (screen, element), texts in found.items() if (screen, element) not in reasons]
    return said + [f"{screen}, {element}: nothing differs any more. Take the row out of {KNOWN.name}." for screen, element in reasons if (screen, element) not in found]


def main(phone: str, build: str) -> int:
    here, there = read(pathlib.Path(phone)), read(pathlib.Path(build))
    found = problems(here, there, known(KNOWN.read_text(encoding="utf-8")))
    print("\n".join(found))
    shared = here.keys() & there.keys()
    print(f"{len(shared)} renders of {len({render[0] for render in shared})} screens with {sum(len(here[render]) for render in shared)} elements were compared. {len(found)} problems.")
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:]))
