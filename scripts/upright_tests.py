#!/usr/bin/env python3
"""Lists the device tests that a run on a device on its side leaves out (scripts/upright_tests.tsv), for scripts/run_device_tests.sh.

Usage: scripts/upright_tests.py SCREEN
SCREEN is the screen as it stands upright, such as 1080x2400@420. Prints the tests with commas, as the argument notClass of the test runner takes them.
"""
import pathlib
import re
import sys

TABLE = pathlib.Path(__file__).resolve().parent / "upright_tests.tsv"
PACKAGE = "io.github.yyan115.opentune."
LARGE_DP = 600


def read() -> list[tuple[str, str, str]]:
    """The test, the screens and the reason of each row."""
    rows = [tuple(line.split("\t")) for line in TABLE.read_text(encoding="utf-8").splitlines() if line and not line.startswith("#")]
    for row in rows:
        if len(row) != 3 or "#" not in row[0] or row[1] not in ("phone", "every") or not row[2].strip():
            raise ValueError(f"This is no row with a test, its screens and a reason: {row}")
    return rows


def left_out(screen: str) -> list[str]:
    width, height, density = map(int, re.fullmatch(r"(\d+)x(\d+)@(\d+)", screen).groups())
    large = min(width, height) * 160 // density >= LARGE_DP
    return [PACKAGE + test for test, screens, _ in read() if screens == "every" or not large]


if __name__ == "__main__":
    print(",".join(left_out(sys.argv[1])))
