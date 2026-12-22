#!/usr/bin/env python3
"""The files that cannot reach the device tests, as .github/outside-device-tests.txt lists them.

The jobs that build the app for the device tests and run them start with this script, which deletes the files from their checkout. A device test that passes
then passes without them, so a change of one of them cannot change its result. A file that a build or a script of these jobs needs makes them fail from the
moment it is put on the list. scripts/device_tests_of_main.py reads the same list and leaves the device tests out for a change of these files alone.

Usage: scripts/outside_device_tests.py remove
It deletes files of the checkout that it is started in, so it is not for a folder with work in it.
"""
import pathlib
import re
import subprocess
import sys

LIST = ".github/outside-device-tests.txt"
ROOT = pathlib.Path(__file__).resolve().parent.parent


class Outside:
    """The paths of the list."""

    def __init__(self, text: str):
        self.entries: dict[str, re.Pattern] = {}
        for number, line in enumerate(text.splitlines(), 1):
            if not line.strip() or line.startswith("#"):
                continue
            path, _, reason = line.partition(" | ")
            parts = path.removesuffix("/").split("/")
            if not reason.strip() or path in self.entries or any(part in ("", ".", "..", "*") or part != part.strip() for part in parts):
                raise ValueError(f"Line {number} of {LIST} is not a new path with a reason: {line}")
            # A * stays inside its part of the path. Only a path that ends with a slash covers what is below it.
            pattern = "[^/]*".join(re.escape(piece) for piece in path.split("*"))
            self.entries[path] = re.compile(pattern + (".+" if path.endswith("/") else ""), re.DOTALL)

    def covers(self, path: str) -> bool:
        return any(pattern.fullmatch(path) for pattern in self.entries.values())


def remove(root: pathlib.Path) -> list[str]:
    """Deletes the files of the list from a checkout, and names them."""
    outside = Outside((root / LIST).read_text(encoding="utf-8"))
    files = subprocess.run(["git", "ls-files", "-z"], cwd=root, check=True, capture_output=True, text=True).stdout.split("\0")
    found = [path for path in files if path and outside.covers(path)]
    for path in found:
        (root / path).unlink()
    return found


def main(arguments: list[str]) -> int:
    if arguments != ["remove"]:
        print("Usage: scripts/outside_device_tests.py remove", file=sys.stderr)
        return 2
    print(f"{len(remove(ROOT))} files that the device tests never read are deleted from this checkout.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
