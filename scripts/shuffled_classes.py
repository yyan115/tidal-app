#!/usr/bin/env python3
"""Prints the classes of the device tests in an order that a seed gives, with a comma between the classes, as the runner takes them.

The runner of the device tests has no setting for the order of the classes. It runs the classes that it is given in the order that it is given them, so the
nightly run gives it every class, in the order of its seed. The same seed always gives the same order, and another seed gives another one, whatever the
version of Python is. The tests of a class stay in their order.

The classes come from the Kotlin files of the device tests, which scripts/changed_tests.py reads (GROUPS). A class that extends one with tests runs those
too, and a class that is abstract runs none. A file that the reader cannot place fails the script, so that no class is left out unseen.

Usage: scripts/shuffled_classes.py SEED
"""
import hashlib
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import changed_tests  # noqa: E402
import kotlin_tests  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parent.parent


def device_classes(root: pathlib.Path = ROOT) -> dict[str, list[str]]:
    """The classes of the device tests with their tests."""
    group = next(group for group in changed_tests.GROUPS if group.kind == "device")
    declarations = []
    for folder in group.sources:
        for path in sorted((root / folder).rglob("*.kt")):
            declarations += kotlin_tests.parse(path.relative_to(root).as_posix(), path.read_text(encoding="utf-8"))
    return changed_tests.test_classes(declarations)


def shuffled(names: list[str], seed: str) -> list[str]:
    """The names in the order of the checksums of the seed with each name."""
    return sorted(names, key=lambda name: hashlib.sha256(f"{seed}:{name}".encode()).hexdigest())


def main(arguments: list[str]) -> int:
    if len(arguments) != 1 or not arguments[0].strip():
        print("Usage: scripts/shuffled_classes.py SEED", file=sys.stderr)
        return 2
    classes = shuffled(sorted(device_classes()), arguments[0])
    if not classes:
        print("::error::No class of the device tests was found.", file=sys.stderr)
        return 1
    print(",".join(classes))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
