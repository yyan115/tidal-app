#!/usr/bin/env python3
"""Keeps the caches of the CI small, so that a job takes less time to restore them.

The Gradle cache of a job is restored from the newest earlier entry when the build files have changed, and the entry that is saved after it holds
everything that was restored. So the entry kept the folders of every earlier version of Gradle, which no build reads, and the build cache of the
earlier builds, and it grew with each change of the build files. Each job downloaded all of it.

Usage:
  scripts/gradle_cache_housekeeping.py home GRADLE_USER_HOME VERSION
      Deletes what the Gradle of the version VERSION does not read: the caches and the distributions of other versions of Gradle, and the
      build cache of the home folder, which the build job replaces with a build cache of its own.
  scripts/gradle_cache_housekeeping.py snapshot FOLDER LIST
      Writes the names of the files of the build cache FOLDER to the file LIST.
  scripts/gradle_cache_housekeeping.py changed FOLDER LIST
      Prints true when FOLDER holds a file that LIST does not name, which is a result that this build added, and false when not.
  scripts/gradle_cache_housekeeping.py expire FOLDER DAYS
      Deletes the files of the build cache FOLDER that nobody has read or written for DAYS days.
"""
import pathlib
import re
import shutil
import sys
import time

VERSION_FOLDER = re.compile(r"\d+(\.\d+)+(-\w+)?")


def home(folder: pathlib.Path, version: str) -> list[pathlib.Path]:
    """Deletes the folders of other versions of Gradle and the build cache of the home folder, and returns what it deleted."""
    removed: list[pathlib.Path] = []
    caches = folder / "caches"
    candidates = [path for path in caches.iterdir() if path.is_dir() and VERSION_FOLDER.fullmatch(path.name) and path.name != version] if caches.is_dir() else []
    distributions = folder / "wrapper" / "dists"
    if distributions.is_dir():
        # A distribution is in dists/gradle-VERSION-bin/HASH/.
        candidates += [path for path in distributions.iterdir() if path.is_dir() and path.name not in (f"gradle-{version}-bin", f"gradle-{version}-all")]
    candidates += [path for path in [caches / "build-cache-1"] if path.is_dir()]
    for path in candidates:
        shutil.rmtree(path)
        removed.append(path)
    return removed


def names(folder: pathlib.Path) -> set[str]:
    return {str(path.relative_to(folder)) for path in folder.rglob("*") if path.is_file()} if folder.is_dir() else set()


def expire(folder: pathlib.Path, days: float, now: float | None = None) -> int:
    """Deletes the files that were not read or written for more than days days, and returns their number."""
    limit = (time.time() if now is None else now) - days * 86400
    count = 0
    for path in list(folder.rglob("*")) if folder.is_dir() else []:
        if path.is_file() and max(path.stat().st_mtime, path.stat().st_atime) < limit:
            path.unlink()
            count += 1
    return count


def main(arguments: list[str]) -> int:
    try:
        command, *rest = arguments
        if command == "home" and len(rest) == 2:
            for path in home(pathlib.Path(rest[0]), rest[1]):
                print(f"Deleted {path}")
        elif command == "snapshot" and len(rest) == 2:
            pathlib.Path(rest[1]).write_text("\n".join(sorted(names(pathlib.Path(rest[0])))), encoding="utf-8")
        elif command == "changed" and len(rest) == 2:
            known = set(pathlib.Path(rest[1]).read_text(encoding="utf-8").split("\n"))
            print("true" if names(pathlib.Path(rest[0])) - known else "false")
        elif command == "expire" and len(rest) == 2:
            print(f"Deleted {expire(pathlib.Path(rest[0]), float(rest[1]))} files that nobody used for {rest[1]} days")
        else:
            raise ValueError
    except ValueError:
        print(__doc__, file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
