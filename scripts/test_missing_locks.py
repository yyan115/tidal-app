import contextlib
import io
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

import yaml

FOLDER = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(FOLDER))
import missing_locks  # noqa: E402

ROOT = FOLDER.parent
CHECKS = ROOT / "app" / "src" / "test" / "kotlin" / "io" / "github" / "yyan115" / "opentune" / "threads"
CASE = '<testsuite><testcase name="stress" classname="a.B">{}</testcase></testsuite>'
LOST = CASE.format('<failure message="No order explains the results of a scenario">at a.B</failure>')


class MissingLocks(unittest.TestCase):
    """Each check of the threads fails when the lock that it is for is gone, and the script that shows it knows every check."""

    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        code = self.folder / missing_locks.CODE
        code.mkdir(parents=True)
        for lock in missing_locks.LOCKS:
            shutil.copy2(ROOT / missing_locks.CODE / lock.file, code / lock.file)
        self.code = {path: path.read_text(encoding="utf-8") for path in code.iterdir()}
        self.results = {lock.check: LOST for lock in missing_locks.LOCKS}
        self.seen: list[dict[str, str]] = []

    def gradle(self, command, cwd, env):
        """A stand-in for Gradle. It keeps the code that it was given and writes the result of each check that it was asked for."""
        self.assertEqual("1", env["LINCHECK_ANDROID"])
        self.seen.append({path.name: path.read_text(encoding="utf-8") for path in self.code})
        folder = self.folder / missing_locks.RESULTS
        folder.mkdir(parents=True, exist_ok=True)
        for name in command[command.index("--tests") + 1::2]:
            result = self.results[name.rsplit(".", 1)[-1]]
            if result:
                (folder / f"TEST-{name}.xml").write_text(result, encoding="utf-8")
        return subprocess.CompletedProcess(command, 1)

    def run_script(self) -> int:
        with mock.patch.object(missing_locks, "ROOT", self.folder), mock.patch.object(missing_locks.subprocess, "run", self.gradle), \
                contextlib.redirect_stdout(io.StringIO()) as self.printed:
            try:
                return missing_locks.main()
            finally:
                self.assertEqual(self.code, {path: path.read_text(encoding="utf-8") for path in self.code}, "The code is back as it was")

    def test_every_round_runs_the_code_without_its_locks_and_with_the_locks_of_the_other_rounds(self):
        self.assertEqual(0, self.run_script())
        self.assertEqual(sorted({lock.round for lock in missing_locks.LOCKS}), list(range(1, len(self.seen) + 1)))
        for number, code in enumerate(self.seen, 1):
            for lock in missing_locks.LOCKS:
                for old, _ in lock.changes:
                    self.assertEqual(lock.round != number, old in code[lock.file], f"{lock.file} in round {number}")

    def test_a_check_that_passes_without_its_lock_fails_the_script(self):
        self.results["CachedSessionThreadsTest"] = CASE.format("")
        self.assertEqual(1, self.run_script())
        self.assertIn("::error::CachedSessionThreadsTest passes without the lock of CachedSession.kt", self.printed.getvalue())

    def test_a_failure_for_another_reason_is_no_proof(self):
        self.results["DebugLogThreadsTest"] = CASE.format('<failure message="java.io.IOException: No space left">at a.B</failure>')
        self.assertEqual(1, self.run_script())

    def test_a_check_that_did_not_run_ends_the_script_with_an_error(self):
        for result in (None, CASE.format("<skipped/>"), "<testsuite/>"):
            self.results["DownloadTurnThreadsTest"] = result
            with self.assertRaisesRegex(SystemExit, "DownloadTurnThreadsTest"):
                self.run_script()

    def test_a_lock_that_is_not_in_the_code_any_more_ends_the_script_before_the_run(self):
        path = next(path for path in self.code if path.name == "CachedSession.kt")
        self.code[path] = self.code[path].replace("@Synchronized", "")
        path.write_text(self.code[path], encoding="utf-8")
        with self.assertRaisesRegex(SystemExit, "CachedSession.kt has no @Synchronized"):
            self.run_script()

    def test_every_check_of_the_threads_has_a_lock_that_it_must_find(self):
        checks = sorted(path.stem for path in CHECKS.glob("*ThreadsTest.kt"))
        self.assertEqual(checks, sorted(lock.check for lock in missing_locks.LOCKS))
        for lock in missing_locks.LOCKS:
            self.assertIn(f"class {lock.check}", (CHECKS / f"{lock.check}.kt").read_text(encoding="utf-8"))
            text = missing_locks.without_lock((ROOT / missing_locks.CODE / lock.file).read_text(encoding="utf-8"), lock)
            self.assertIsNone(re.search(r"@Synchronized|\bsynchronized\(|withLock", text), f"{lock.file} has a lock that the entry leaves in")

    def test_the_nightly_run_starts_the_script_after_it_has_kept_the_results_of_the_checks(self):
        steps = yaml.safe_load((ROOT / ".github" / "workflows" / "nightly.yml").read_text(encoding="utf-8"))["jobs"]["long-runs"]["steps"]
        self.assertEqual("scripts/missing_locks.py", steps[-1]["run"])
        self.assertEqual("always()", steps[-1]["if"])


if __name__ == "__main__":
    unittest.main()
