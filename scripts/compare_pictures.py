#!/usr/bin/env python3
"""Lists the pictures of the picture tests that differ between the base of a pull request and its head.

Usage: compare_pictures.py BASE_FOLDER HEAD_FOLDER [--base-again FOLDER] [--head-again FOLDER] [--changed FOLDER]
       compare_pictures.py BASE_FOLDER HEAD_FOLDER --screens-to-draw-again MOST
       compare_pictures.py FIRST_FOLDER SECOND_FOLDER --same-code

The folders hold the pictures that the picture tests of a commit drew, in one folder for each screen. A picture differs when its file is not
the same, and a picture that only one of the folders holds is added or removed. The list goes to the summary of the job, as Markdown. A change
never fails the run: whether it is wanted is for the reviewer to say. With --changed, the base copy and the head copy of every changed picture
are put into FOLDER/base and FOLDER/head, so that the artifact holds the two sides next to each other, and not all pictures twice.

The drawing of the same code on the same machine gives the same file every time. A picture that does not is of no use: it hides a change, and it
is listed as changed in a pull request that did not touch it. So the job draws the screens that differ a second time, and --screens-to-draw-again
names them, at most MOST of them and the ones with the fewest pictures first, because a picture that is not steady differs alone. The second
drawings are given with --base-again and --head-again. A picture that the head draws in two ways fails the run. A picture that the base draws in
two ways counts as unchanged when the head draws one of them, and the run names it.

With --same-code both folders are drawings of the same code, and every difference fails the run.
Exit code 0, 1 for a picture that is not the same twice, and 2 for a call that is wrong.
"""
import argparse
import hashlib
import pathlib
import shutil
import sys

LIST_LIMIT = 40
KINDS = (("changed", "Changed"), ("added", "Added"), ("removed", "Removed"))


def pictures(folder: pathlib.Path | None) -> dict[str, str]:
    """The name of each picture in the folder with the digest of its file."""
    if folder is None or not folder.is_dir():
        return {}
    return {str(path.relative_to(folder)): hashlib.sha256(path.read_bytes()).hexdigest() for path in sorted(folder.rglob("*.png"))}


def screen_of(name: str) -> str:
    return name.split("/")[0]


def unsteady(first: dict[str, str], again: dict[str, str]) -> list[str]:
    """The pictures of the screens that were drawn again whose two drawings are not the same."""
    screens = {screen_of(name) for name in again}
    return sorted(name for name in first.keys() | again.keys() if screen_of(name) in screens and first.get(name) != again.get(name))


def compare(base: dict[str, str], head: dict[str, str], base_again: dict[str, str], head_again: dict[str, str]) -> dict[str, list[str]]:
    in_head, in_base = unsteady(head, head_again), unsteady(base, base_again)
    left = sorted(base.keys() & head.keys() - set(in_head))
    same = [name for name in left if head[name] in (base[name], base_again.get(name))]
    return {
        "changed": [name for name in left if name not in same],
        "added": sorted(head.keys() - base.keys() - set(in_head)),
        "removed": sorted(base.keys() - head.keys() - set(in_head)),
        "same": same,
        "unsteady": in_head,
        "unsteady in the base": in_base,
    }


def by_screen(names: list[str]) -> dict[str, list[str]]:
    screens: dict[str, list[str]] = {}
    for name in names:
        screens.setdefault(screen_of(name), []).append(name)
    return screens


def listing(title: str, names: list[str]) -> list[str]:
    lines = []
    for screen, of_screen in by_screen(names).items():
        lines += ["", f"**{title}, {screen}** ({len(of_screen)})", ""]
        lines += [f"- {name.split('/', 1)[1]}" for name in of_screen[:LIST_LIMIT]]
        if len(of_screen) > LIST_LIMIT:
            lines.append(f"- and {len(of_screen) - LIST_LIMIT} more")
    return lines


def report(result: dict[str, list[str]], base_count: int, head_count: int) -> str:
    lines = [
        "### Pictures that differ between the base and the head",
        "",
        f"The base drew {base_count} pictures and the head drew {head_count}.",
        "",
        "| | Pictures |",
        "|---|---|",
    ]
    lines += [f"| {title} | {len(result[key])} |" for key, title in (*KINDS, ("same", "Unchanged"), ("unsteady", "Not the same twice"))]
    for key, title in (("unsteady", "Not the same twice"), *KINDS, ("unsteady in the base", "Not the same twice in the base")):
        lines += listing(title, result[key])
    if not any(result[key] for key in ("changed", "added", "removed", "unsteady")):
        lines += ["", "No picture differs."]
    return "\n".join(lines) + "\n"


def screens_to_draw_again(result: dict[str, list[str]], most: int) -> tuple[list[str], list[str]]:
    """The screens with a changed or an added picture, the ones with the fewest first, and the ones that are too many."""
    screens = by_screen(result["changed"] + result["added"])
    ordered = sorted(screens, key=lambda screen: (len(screens[screen]), screen))
    return ordered[:most], ordered[most:]


def keep_changed(names: list[str], base: pathlib.Path, head: pathlib.Path, folder: pathlib.Path) -> None:
    for name in names:
        for side, source in (("base", base), ("head", head)):
            target = folder / side / name
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source / name, target)


def same_code(first: dict[str, str], second: dict[str, str]) -> int:
    result = compare(first, second, {}, {})
    differing = sorted(result["changed"] + result["added"] + result["removed"])
    print(f"### Two drawings of the same code\n\nThe first drew {len(first)} pictures and the second {len(second)}. {len(differing)} are not the same.")
    print("\n".join(listing("Not the same twice", differing)))
    if differing:
        print(f"::error::{len(differing)} pictures are not the same in two drawings of the same code.", file=sys.stderr)
    return 1 if differing or not first else 0


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("base", type=pathlib.Path)
    parser.add_argument("head", type=pathlib.Path)
    parser.add_argument("--base-again", type=pathlib.Path)
    parser.add_argument("--head-again", type=pathlib.Path)
    parser.add_argument("--changed", type=pathlib.Path)
    parser.add_argument("--screens-to-draw-again", type=int)
    parser.add_argument("--same-code", action="store_true")
    arguments = parser.parse_args(argv)
    if not arguments.head.is_dir():
        print(f"No pictures of the head in {arguments.head}.", file=sys.stderr)
        return 2
    base, head = pictures(arguments.base), pictures(arguments.head)
    if arguments.same_code:
        return same_code(base, head)
    result = compare(base, head, pictures(arguments.base_again), pictures(arguments.head_again))
    if arguments.screens_to_draw_again is not None:
        again, left_out = screens_to_draw_again(result, arguments.screens_to_draw_again) if base else ([], [])
        if left_out:
            print(f"Too many screens to draw all of them again. These are drawn once: {', '.join(left_out)}", file=sys.stderr)
        print(",".join(again))
        return 0
    if not base:
        print("### Pictures that differ between the base and the head\n\nThe base drew no pictures, so there is nothing to compare with.")
        return 0
    print(report(result, len(base), len(head)))
    if arguments.changed:
        keep_changed(result["changed"], arguments.base, arguments.head, arguments.changed)
    if result["unsteady"]:
        print(f"::error::{len(result['unsteady'])} pictures are not the same in two drawings of this code. A picture is drawn from data that the "
              "test gives to the screen.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
