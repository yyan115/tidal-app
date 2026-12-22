#!/usr/bin/env python3
"""Shows that each check of the threads finds the fault that it is for: a lock that is missing.

A check that passes says little when it would pass without the lock as well. This script takes the lock out of the code of a class, runs the check of the
class, and fails unless the check fails and says that no order of the calls explains the results. It does so for every entry of LOCKS and puts the code
back at the end, also after an error. Some checks reach a lock of another entry as well, so the locks go out in rounds, and no check meets two of them in
one round. The nightly run starts it. The tests of this script run in every pull request and fail when an entry does not fit the code any more, or when a
check of the threads has no entry.

Usage: scripts/missing_locks.py
"""
import dataclasses
import os
import pathlib
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(os.environ.get("OPENTUNE_ROOT") or pathlib.Path(__file__).resolve().parent.parent)
CODE = "app/src/main/kotlin/io/github/yyan115/opentune/data"
RESULTS = "app/build/test-results/threadChecks"
PACKAGE = "io.github.yyan115.opentune.threads"
# What a check says when the results of the calls fit no order of them: the words of Lincheck and those of ThreadHistories.
FOUND = ("Invalid execution results", "No order explains the results")
SYNCHRONIZED = (("@Synchronized", ""),)


@dataclasses.dataclass(frozen=True)
class Lock:
    round: int
    file: str  # in the folder CODE
    check: str  # the class of the check, in PACKAGE
    changes: tuple[tuple[str, str], ...]  # each text that makes the lock, at every place of the file, and what stands there without it


LOCKS = (
    Lock(1, "DownloadTurn.kt", "DownloadTurnThreadsTest", SYNCHRONIZED),
    Lock(2, "DownloadTurns.kt", "DownloadTurnsThreadsTest", SYNCHRONIZED),
    # The transaction of the database is the lock of the stored queue.
    Lock(1, "DownloadList.kt", "DownloadListThreadsTest", (("beginTransaction()", ""), (".also { setTransactionSuccessful() }", ""), ("endTransaction()", ""))),
    # The log has one thread that writes in place of a lock.
    Lock(1, "DebugLog.kt", "DebugLogThreadsTest", (("newSingleThreadExecutor", "newCachedThreadPool"),)),
    Lock(1, "CachedSession.kt", "CachedSessionThreadsTest", SYNCHRONIZED),
    Lock(2, "SecureSessionStore.kt", "SessionStoreThreadsTest", SYNCHRONIZED),
)


def without_lock(text: str, lock: Lock) -> str:
    for old, new in lock.changes:
        if old not in text:
            raise SystemExit(f"::error::{lock.file} has no {old}, so the lock of {lock.check} cannot be taken out. Change its entry in scripts/missing_locks.py.")
        text = text.replace(old, new)
    return text


def failure_of(check: str) -> str | None:
    """The text of the failures of a check in the results of the run. None when it passed, and an error when it did not run."""
    path = ROOT / RESULTS / f"TEST-{PACKAGE}.{check}.xml"
    if not path.exists():
        raise SystemExit(f"::error::{check} has no result, so the run ended before it. The log above has the reason.")
    cases = list(ET.parse(path).getroot().iter("testcase"))
    if not cases or any(case.find("skipped") is not None for case in cases):
        raise SystemExit(f"::error::{check} did not run.")
    texts = [f"{failure.get('message') or ''}\n{failure.text or ''}" for case in cases for failure in case.findall("failure")]
    return "\n".join(texts) if texts else None


def run_round(locks: list[Lock]) -> list[str]:
    """Runs the checks of the locks without these locks, and gives the errors."""
    paths = {lock: ROOT / CODE / lock.file for lock in locks}
    before = {path: path.read_text(encoding="utf-8") for path in paths.values()}
    changed = {paths[lock]: without_lock(before[paths[lock]], lock) for lock in locks}
    for old in (ROOT / RESULTS).glob("*.xml"):
        old.unlink()
    try:
        for path, text in changed.items():
            path.write_text(text, encoding="utf-8")
        names = [word for lock in locks for word in ("--tests", f"{PACKAGE}.{lock.check}")]
        subprocess.run(["scripts/gradle_with_retry.sh", "--no-daemon", ":app:threadChecks", *names], cwd=ROOT, env={**os.environ, "LINCHECK_ANDROID": "1"})
    finally:
        for path, text in before.items():
            path.write_text(text, encoding="utf-8")
    errors = []
    for lock in locks:
        text = failure_of(lock.check)
        if text is None:
            errors.append(f"{lock.check} passes without the lock of {lock.file}")
        elif not any(words in text for words in FOUND):
            errors.append(f"{lock.check} fails without the lock of {lock.file} for another reason: {text.strip().splitlines()[0][:200]}")
        else:
            print(f"{lock.check} finds the missing lock of {lock.file}", flush=True)
    return errors


def main() -> int:
    errors = [error for number in sorted({lock.round for lock in LOCKS}) for error in run_round([lock for lock in LOCKS if lock.round == number])]
    for error in errors:
        print(f"::error::{error}")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
