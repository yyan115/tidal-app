#!/usr/bin/env python3
"""Checks the form of CHANGELOG.md, so that a line that breaks the rules of the project is found before it reaches a release.

The file is in the Keep a Changelog form (https://keepachangelog.com/en/1.1.0/):
- The title comes first, and the list of what is not released yet is the first section, named Unreleased.
- Every other section is a version with its date, "## [1.2.3] - 2026-12-31", the newest first and each version once. A version that was taken back
  has [YANKED] behind its date.
- A section holds only the headings Added, Changed, Deprecated, Removed, Fixed and Security, in this order and each of them once. A heading has at
  least one entry, and an entry stands under a heading.
- One empty line stands before and after every heading, the entries of a heading follow each other without one, and two never follow each other.

The rules of the project for its text:
- A line is a short phrase that names the change. It starts with a capital, it has no full stop at the end, and it has no dash and no semicolon.
- A line of Unreleased does not set the new against the old. Words such as "no longer", "instead of" and "used to" are the sign of that.
- A line under Added names something new. One that starts with a comparison, such as "Shorter" or "Same", or that says that something was renamed or
  moved, is about something that was there, and it belongs under Changed.

Only Unreleased is checked for the rules of the text, apart from the dash and the semicolon, because the lines of released versions are history.

The lines under Fixed are written for listeners, and one of them can stand for many repaired faults. scripts/fixed_faults.txt, beside this script,
lists every fault, one on each line, sorted under the release that holds its repair. A tab and the line under Fixed that stands for the fault can
follow. So each line under Fixed of a release that the file has is a fault of it or stands for at least one, and no line is invented. A fault keeps to
the rules of the text as well.

usage: check_changelog.py [CHANGELOG.md]
"""
import datetime
import pathlib
import re
import sys

from regression_tests import FAULTS, faults

ORDER = ("Added", "Changed", "Deprecated", "Removed", "Fixed", "Security")
UNRELEASED = "## [Unreleased]"
VERSION = re.compile(r"## \[(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)\] - (\d{4}-\d{2}-\d{2})( \[YANKED\])?")
CONTRAST = re.compile(r"\b(no longer|instead of|used to|rather than|anymore|previously|formerly)\b", re.IGNORECASE)
COMPARISON = re.compile(
    r"(Shorter|Longer|Faster|Slower|Larger|Smaller|Bigger|Wider|Narrower|Higher|Lower|Louder|Quieter|Clearer|Simpler|Better|Newer|Older|Fewer|Less|More|Same)\b"
    r"|.*\b(renamed|moved)\b"
)


def date_of(text: str) -> datetime.date | None:
    try:
        return datetime.date.fromisoformat(text)
    except ValueError:
        return None


def version_problems(lines: list[str]) -> list[str]:
    """The title, the first section, and the form and the order of the versions."""
    found: list[str] = []
    if not lines or lines[0].strip() != "# Changelog":
        found.append("The first line must be '# Changelog'.")
    sections = [(number, line.strip()) for number, line in enumerate(lines, 1) if line.startswith("## ")]
    if not sections or sections[0][1] != UNRELEASED:
        found.append(f"The first version section must be '{UNRELEASED}'.")
    newer: tuple[tuple[int, ...], datetime.date] | None = None
    for number, line in sections:
        if line == UNRELEASED:
            if number != sections[0][0]:
                found.append(f"Line {number}: '{UNRELEASED}' is the first section and stands in the file once.")
            continue
        match = VERSION.fullmatch(line)
        date = date_of(match.group(4)) if match else None
        if not match or not date:
            found.append(f"Line {number}: '{line}' is not a version with its date, such as '## [1.2.3] - 2026-12-31'.")
            continue
        version = tuple(int(part) for part in match.groups()[:3])
        if newer and version >= newer[0]:
            found.append(f"Line {number}: '{line}' is not older than the version above it. The newest version comes first, and each version once.")
        elif newer and date > newer[1]:
            found.append(f"Line {number}: '{line}' has a later date than the newer version above it.")
        newer = (version, date)
    return found


def heading_problems(lines: list[str]) -> list[str]:
    """The headings of each section: their names, their order, and an entry under each of them."""
    found: list[str] = []
    section = ""
    under_a_heading = False
    seen: list[str] = []
    empty: tuple[int, str] | None = None

    def close() -> None:
        if empty:
            found.append(f"Line {empty[0]}: the heading '{empty[1]}' has no entry.")

    for number, line in enumerate(lines, 1):
        if line.startswith("## "):
            close()
            section, under_a_heading, seen, empty = line, False, [], None
        elif line.startswith("### "):
            close()
            heading = line[4:].strip()
            under_a_heading, empty = True, (number, heading)
            if heading not in ORDER:
                found.append(f"Line {number}: '{line.strip()}' is not a heading of Keep a Changelog.")
                continue
            later = [name for name in seen if ORDER.index(name) > ORDER.index(heading)]
            if heading in seen:
                found.append(f"Line {number}: the heading '{heading}' is in this section twice.")
            elif later:
                found.append(f"Line {number}: the heading '{heading}' belongs above '{later[0]}'. The order is {', '.join(ORDER)}.")
            seen.append(heading)
        elif line.startswith("#") and number > 1:
            found.append(f"Line {number}: '{line.strip()}' is neither a version ('## ') nor a heading of a version ('### ').")
        elif line.startswith("- "):
            if not section:
                found.append(f"Line {number}: an entry outside a version section.")
            elif not under_a_heading:
                found.append(f"Line {number}: an entry without a heading, '{line[2:].strip()}'.")
            empty = None
        elif line.strip() and under_a_heading:
            found.append(f"Line {number}: a line under a heading is an entry that starts with '- ', '{line.strip()}'.")
    close()
    return found


def empty_line_problems(lines: list[str]) -> list[str]:
    """One empty line around every heading, none between two entries, and never two of them together."""
    found: list[str] = []
    for number, line in enumerate(lines, 1):
        before = lines[number - 2] if number > 1 else ""
        after = lines[number] if number < len(lines) else ""
        if line.startswith("#"):
            if before.strip():
                found.append(f"Line {number}: an empty line is missing before '{line.strip()}'.")
            if after.strip():
                found.append(f"Line {number}: an empty line is missing after '{line.strip()}'.")
        elif not line.strip():
            if number > 1 and not before.strip():
                found.append(f"Line {number}: two empty lines follow each other.")
            elif before.startswith("- ") and after.startswith("- "):
                found.append(f"Line {number}: an empty line between two entries of a heading.")
    return found


def text_problems(lines: list[str]) -> list[str]:
    """The text of the entries."""
    found: list[str] = []
    unreleased = False
    heading = ""
    for number, line in enumerate(lines, 1):
        if line.startswith("## "):
            unreleased, heading = line.strip() == UNRELEASED, ""
        elif line.startswith("### "):
            heading = line[4:].strip()
        if not line.startswith("- "):
            continue
        entry = line[2:].strip()
        found += [f"Line {number}: {problem}" for problem in entry_problems(entry, unreleased, heading)]
    return found


def entry_problems(entry: str, unreleased: bool, heading: str) -> list[str]:
    """What is wrong with one entry."""
    found: list[str] = []
    if not entry:
        return ["an empty entry."]
    if re.search(r"[—–;]", entry):
        found.append(f"a dash or a semicolon in '{entry}'.")
    if not unreleased:
        return found
    if not entry[0].isupper() and not entry[0].isdigit():
        found.append(f"an entry starts with a capital letter, '{entry}'.")
    if entry.endswith("."):
        found.append(f"an entry has no full stop at the end, '{entry}'.")
    if CONTRAST.search(entry):
        found.append(f"an entry does not set the new against the old, '{entry}'.")
    if heading == "Added" and COMPARISON.match(entry):
        found.append(f"an entry about something that was there belongs under Changed, '{entry}'.")
    return found


def fixed_lines(lines: list[str]) -> dict[str, list[str]]:
    """The lines under Fixed of each section, by "Unreleased" or the version."""
    found: dict[str, list[str]] = {}
    release, heading = "", ""
    for line in lines:
        if line.startswith("## "):
            release, heading = line[3:].strip().partition("]")[0].lstrip("["), ""
            found[release] = []
        elif line.startswith("### "):
            heading = line[4:].strip()
        elif line.startswith("- ") and heading == "Fixed":
            found[release].append(line[2:].strip())
    return found


def fault_form_problems(text: str) -> list[str]:
    """The form of the list of the repaired faults."""
    found: list[str] = []
    lines = text.splitlines()
    sections: list[str] = []
    before = ""
    for number, line in enumerate(lines, 1):
        where = f"{FAULTS}, line {number}"
        if line.startswith("## "):
            match = VERSION.fullmatch(line)
            if line != UNRELEASED and not match:
                found.append(f"{where}: '{line}' is neither '{UNRELEASED}' nor a version with its date.")
            elif line in sections:
                found.append(f"{where}: the section '{line}' is in the file twice.")
            sections.append(line)
            before = ""
            continue
        if not line.strip() or line.startswith("#"):
            continue
        if not sections:
            found.append(f"{where}: a fault outside a release section.")
        parts = line.split("\t")
        if len(parts) > 2 or line != line.strip() or not all(part and part == part.strip() for part in parts):
            found.append(f"{where}: a line is a fault, and a tab and the line of the changelog that stands for it can follow.")
        found += [f"{where}: {problem}" for problem in entry_problems(parts[0].strip(), sections[-1:] == [UNRELEASED], "Fixed")]
        if before and parts[0] <= before:
            found.append(f"{where}: the faults of a release are sorted and each stands once, and '{parts[0]}' comes before '{before}'.")
        before = parts[0]
    if not sections or sections[0] != UNRELEASED:
        found.append(f"{FAULTS}: the first section must be '{UNRELEASED}'.")
    return found


def fault_problems(changelog: str, fault_list: str) -> list[str]:
    """What is wrong with the list of the faults, and with the lines under Fixed that stand for them."""
    found = fault_form_problems(fault_list)
    fixed = fixed_lines(changelog.splitlines())
    for release, listed in faults(fault_list).items():
        if release not in fixed:
            found.append(f"{FAULTS} has faults of {release}, and CHANGELOG.md has no section for it.")
            continue
        own = {fault.text for fault in listed}
        stood_for = {fault.line for fault in listed if fault.line}
        for line in sorted(stood_for - set(fixed[release])):
            found.append(f"{FAULTS} has faults under '{line}', which is no line under Fixed of {release}.")
        for line in fixed[release]:
            if line not in own and line not in stood_for:
                found.append(f"The line under Fixed of {release} '{line}' stands for no fault of {FAULTS}.")
    return found


def problems(text: str) -> list[str]:
    lines = text.splitlines()
    return version_problems(lines) + heading_problems(lines) + empty_line_problems(lines) + text_problems(lines)


def main(argv: list[str]) -> int:
    path = pathlib.Path(argv[0] if argv else "CHANGELOG.md")
    changelog = path.read_text(encoding="utf-8")
    found = problems(changelog) + fault_problems(changelog, (path.parent / FAULTS).read_text(encoding="utf-8"))
    for line in found:
        print(line)
    if found:
        return 1
    print("The changelog follows the rules of the project.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
