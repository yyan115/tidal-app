#!/usr/bin/env python3
"""Lists the pictures of the picture tests that differ between the base of a pull request and its head.

Usage: compare_pictures.py BASE_FOLDER HEAD_FOLDER --named FILE --branch BRANCH [--part NUMBERS] [--base-again FOLDER] [--head-again FOLDER] [--changed FOLDER]
       compare_pictures.py BASE_FOLDER HEAD_FOLDER --screens-to-draw-again MOST
       compare_pictures.py FIRST_FOLDER SECOND_FOLDER --same-code

The folders hold the pictures that the picture tests of a commit drew, in one folder for each screen. A picture differs when its file is not
the same, and a picture that only one of the folders holds is added or removed. The list goes to the summary of the job, as Markdown. With
--changed, the base copy and the head copy of every changed picture are put into FOLDER/base and FOLDER/head, so that the artifact holds the
two sides next to each other, and not all pictures twice.

A picture that changed, was added or was removed fails the run, unless the pull request says that it changes the screen. FILE holds the list
changes, whose entries have the branch of a pull request, the screens that it changes and the reason. The screen "*" stands for all of them, as
for a change of the theme. A pull request that moves code and must not change a picture has nothing to switch on, so nobody can forget it, and
one that changes the look of a screen names it in its own diff, where the reviewer reads it. An entry counts for its branch alone, and it can be
taken out once the branch is merged. In a stack one pull request draws the pictures for others that name no screen (scripts/stack_run.py). NUMBERS holds all of
them, such as "#4, #5", and any of them can have changed the picture, so the message names them all.

The drawing of the same code on the same machine gives the same file every time. A picture that does not is of no use: it hides a change, and it
is listed as changed in a pull request that did not touch it. So the job draws the screens that differ a second time, and --screens-to-draw-again
names them, at most MOST of them and the ones with the fewest pictures first, because a picture that is not steady differs alone. The second
drawings are given with --base-again and --head-again. A picture that the head draws in two ways fails the run. A picture that the base draws in
two ways counts as unchanged when the head draws one of them, and the run names it.

With --same-code both folders are drawings of the same code, and every difference fails the run.
Exit code 0, 1 for a picture that is not the same twice or whose screen is not named, and 2 for a call or a file that is wrong.
"""
import argparse
import hashlib
import json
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


class Unusable(Exception):
    """The file with the changes cannot be read, so the check fails."""


def named_screens(settings: pathlib.Path, branch: str) -> set[str]:
    """The screens that the entries of the branch name. Every entry of the file is checked."""
    try:
        entries = json.loads(settings.read_text(encoding="utf-8"))["changes"]
        screens = set()
        for entry in entries:
            texts = [entry["branch"], entry["reason"], *entry["screens"]]
            if not isinstance(entry["screens"], list) or not entry["screens"] or not all(isinstance(text, str) and text.strip() for text in texts):
                raise ValueError(f"an entry needs a branch, a list of screens and a reason, and this one has not: {entry}")
            if entry["branch"] == branch:
                screens.update(entry["screens"])
        return screens
    except (OSError, ValueError, KeyError, TypeError) as error:
        raise Unusable(f"{settings}: {error!r}") from error


def not_named(result: dict[str, list[str]], named: set[str]) -> list[str]:
    """The screens with a difference that the pull request does not name."""
    differing = {screen_of(name) for key, _ in KINDS for name in result[key]}
    return [] if "*" in named else sorted(differing - named)


def how_to_name(screens: list[str], branch: str, settings: pathlib.Path, part: str) -> str:
    several = "," in part
    entry = json.dumps({"branch": "The branch of that pull request" if several else branch, "screens": screens, "reason": "The reason"})
    first = (f"::error::One of the pull requests {part} changes pictures of {', '.join(screens)} and does not say so. This run compares the pictures for all of them."
             if several else f"::error::This pull request changes pictures of {', '.join(screens)} and does not say so.")
    return (f"{first}\nA change of code that must not change a screen has a fault. A pull request that changes the look of these screens adds an entry like this\n"
            f"one to changes in {settings}, with the reason:\n  {entry}")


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
    parser.add_argument("--named", type=pathlib.Path)
    parser.add_argument("--branch")
    parser.add_argument("--part", default="")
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
    if not arguments.named or not arguments.branch:
        print("The comparison with the base needs --named and --branch.", file=sys.stderr)
        return 2
    try:
        named = named_screens(arguments.named, arguments.branch)
    except Unusable as error:
        print(f"::error::{error}", file=sys.stderr)
        return 2
    if not base:
        print("### Pictures that differ between the base and the head\n\nThe base drew no pictures, so nothing says whether a picture changed.")
        print("::error::The base drew no pictures. The log of its drawing says why.", file=sys.stderr)
        return 1
    print(report(result, len(base), len(head)))
    if arguments.changed:
        keep_changed(result["changed"], arguments.base, arguments.head, arguments.changed)
    if result["unsteady"]:
        print(f"::error::{len(result['unsteady'])} pictures are not the same in two drawings of this code. A picture is drawn from data that the "
              "test gives to the screen.", file=sys.stderr)
    unnamed = not_named(result, named)
    if unnamed:
        print(how_to_name(unnamed, arguments.branch, arguments.named, arguments.part), file=sys.stderr)
    return 1 if result["unsteady"] or unnamed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
