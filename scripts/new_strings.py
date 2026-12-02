#!/usr/bin/env python3
"""Lists the interface texts that differ between two commits.

A change that adds or rewords text names every such text in its report, word for word, so that
each one is read before the change is released. This script prints them from the string resources:

    python3 scripts/new_strings.py v0.8.1          # from a tag to the working tree
    python3 scripts/new_strings.py v0.8.1 HEAD     # between two commits
"""
import pathlib
import subprocess
import sys
import xml.etree.ElementTree as ElementTree

ROOT = pathlib.Path(__file__).resolve().parent.parent
STRINGS = "app/src/main/res/values/strings.xml"


def texts(xml: str) -> dict[str, str]:
    """The texts of a strings file by name. A plural has one entry for each quantity, such as "track_count[one]"."""
    result: dict[str, str] = {}
    for element in ElementTree.fromstring(xml):
        name = element.get("name")
        if name is None:
            continue
        if element.tag == "string":
            result[name] = "".join(element.itertext())
        elif element.tag == "plurals":
            for item in element.findall("item"):
                result[f"{name}[{item.get('quantity')}]"] = "".join(item.itertext())
    return result


def differences(before: dict[str, str], after: dict[str, str]) -> dict[str, list[str]]:
    """The texts that were added, changed and removed, as lines for the report, in the order of their names."""
    added = [f'{name}: "{after[name]}"' for name in sorted(after) if name not in before]
    changed = [f'{name}: "{before[name]}" -> "{after[name]}"' for name in sorted(after) if name in before and before[name] != after[name]]
    removed = [f'{name}: "{before[name]}"' for name in sorted(before) if name not in after]
    return {"Added": added, "Changed": changed, "Removed": removed}


def report(before: dict[str, str], after: dict[str, str]) -> str:
    lines: list[str] = []
    for heading, entries in differences(before, after).items():
        lines.append(f"{heading} ({len(entries)})")
        lines.extend(f"  {entry}" for entry in entries)
    return "\n".join(lines)


def at(commit: str | None) -> str:
    if commit is None:
        return (ROOT / STRINGS).read_text(encoding="utf8")
    return subprocess.run(["git", "show", f"{commit}:{STRINGS}"], cwd=ROOT, check=True, capture_output=True, text=True).stdout


def main(arguments: list[str]) -> int:
    if not 1 <= len(arguments) <= 2:
        print(__doc__)
        return 2
    print(report(texts(at(arguments[0])), texts(at(arguments[1] if len(arguments) == 2 else None))))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
