#!/usr/bin/env python3
"""Lists the pictures of the picture tests that differ between the base of a pull request and its head.

Usage: compare_pictures.py BASE_FOLDER HEAD_FOLDER [--changed FOLDER]

Both folders hold the pictures that the picture tests of a commit drew, in one folder for each screen. A picture differs when its file is not
the same. The picture tests draw every picture from data that they give to the screen, so the same code always gives the same file. A picture
that only one of the folders holds is added or removed. The list goes to the summary of the job, as Markdown. A difference never fails the
run: whether it is wanted is for the reviewer to say. With --changed, the base copy and the head copy of every changed picture are put into
FOLDER/base and FOLDER/head, so that the artifact holds the two sides next to each other, and not all pictures twice.
Exit code 0 always, except 2 for a call that is wrong.
"""
import argparse
import hashlib
import pathlib
import shutil
import sys

LIST_LIMIT = 40


def pictures(folder: pathlib.Path) -> dict[str, pathlib.Path]:
    return {str(path.relative_to(folder)): path for path in sorted(folder.rglob("*.png"))}


def digest(path: pathlib.Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def compare(base: dict[str, pathlib.Path], head: dict[str, pathlib.Path]) -> dict[str, list[str]]:
    shared = sorted(base.keys() & head.keys())
    return {
        "changed": [name for name in shared if digest(base[name]) != digest(head[name])],
        "added": sorted(head.keys() - base.keys()),
        "removed": sorted(base.keys() - head.keys()),
        "same": [name for name in shared if digest(base[name]) == digest(head[name])],
    }


def by_screen(names: list[str]) -> dict[str, list[str]]:
    screens: dict[str, list[str]] = {}
    for name in names:
        screens.setdefault(name.split("/")[0], []).append(name)
    return screens


def report(result: dict[str, list[str]], base_count: int, head_count: int) -> str:
    lines = [
        "### Pictures that differ between the base and the head",
        "",
        f"The base drew {base_count} pictures and the head drew {head_count}.",
        "",
        "| | Pictures |",
        "|---|---|",
    ]
    lines += [f"| {title} | {len(result[key])} |" for key, title in
              (("changed", "Changed"), ("added", "Added"), ("removed", "Removed"), ("same", "Unchanged"))]
    for key, title in (("changed", "Changed"), ("added", "Added"), ("removed", "Removed")):
        for screen, names in by_screen(result[key]).items():
            lines += ["", f"**{title}, {screen}** ({len(names)})", ""]
            lines += [f"- {name.split('/', 1)[1]}" for name in names[:LIST_LIMIT]]
            if len(names) > LIST_LIMIT:
                lines.append(f"- and {len(names) - LIST_LIMIT} more")
    if not any(result[key] for key in ("changed", "added", "removed")):
        lines += ["", "No picture differs."]
    return "\n".join(lines) + "\n"


def keep_changed(result, base, head, folder: pathlib.Path) -> None:
    for name in result["changed"]:
        for side, pictures_of in (("base", base), ("head", head)):
            target = folder / side / name
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(pictures_of[name], target)


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("base", type=pathlib.Path)
    parser.add_argument("head", type=pathlib.Path)
    parser.add_argument("--changed", type=pathlib.Path)
    arguments = parser.parse_args(argv)
    if not arguments.head.is_dir():
        print(f"No pictures of the head in {arguments.head}.", file=sys.stderr)
        return 2
    base = pictures(arguments.base) if arguments.base.is_dir() else {}
    head = pictures(arguments.head)
    result = compare(base, head)
    if not base:
        print("### Pictures that differ between the base and the head\n\nThe base drew no pictures, so there is nothing to compare with.")
        return 0
    print(report(result, len(base), len(head)))
    if arguments.changed:
        keep_changed(result, base, head, arguments.changed)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
