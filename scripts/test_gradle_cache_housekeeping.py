import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parent / "gradle_cache_housekeeping.py"


def touch(path: pathlib.Path, age_days: float = 0) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("x", encoding="utf-8")
    if age_days:
        moment = path.stat().st_mtime - age_days * 86400
        os.utime(path, (moment, moment))


def run(*arguments: object) -> subprocess.CompletedProcess:
    return subprocess.run([sys.executable, str(SCRIPT), *map(str, arguments)], capture_output=True, text=True)


class Housekeeping(unittest.TestCase):
    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)

    def test_the_home_keeps_what_the_current_gradle_and_the_libraries_need(self):
        for kept in ("caches/9.9.4/transforms/a", "caches/modules-2/files-2.1/b", "caches/jars-9/c", "caches/journal-1/d",
                     "wrapper/dists/gradle-9.9.4-bin/hash/gradle-9.9.4/bin/gradle"):
            touch(self.folder / kept)
        done = run("home", self.folder, "9.9.4")
        self.assertEqual(done.returncode, 0, done.stderr)
        for kept in ("caches/9.9.4/transforms/a", "caches/modules-2/files-2.1/b", "caches/jars-9/c", "caches/journal-1/d",
                     "wrapper/dists/gradle-9.9.4-bin/hash/gradle-9.9.4/bin/gradle"):
            self.assertTrue((self.folder / kept).is_file(), kept)

    def test_the_home_loses_the_folders_of_other_versions_of_gradle_and_its_build_cache(self):
        gone = ("caches/8.14.8/transforms/a", "caches/8.14.9/generated-gradle-jars/b", "caches/build-cache-1/entry",
                "wrapper/dists/gradle-8.14.9-bin/hash/gradle-8.14.9/bin/gradle")
        for path in gone + ("caches/9.9.4/transforms/a",):
            touch(self.folder / path)
        done = run("home", self.folder, "9.9.4")
        self.assertEqual(done.returncode, 0, done.stderr)
        for path in gone:
            self.assertFalse((self.folder / path).exists(), path)
        self.assertIn("caches/8.14.8", done.stdout)

    def test_an_empty_home_is_no_error(self):
        self.assertEqual(run("home", self.folder / "missing", "9.9.4").returncode, 0)

    def test_a_result_that_the_build_added_is_found_and_one_that_it_only_read_is_not(self):
        touch(self.folder / "cache" / "one")
        list_file = self.folder / "list.txt"
        self.assertEqual(run("snapshot", self.folder / "cache", list_file).returncode, 0)
        self.assertEqual(run("changed", self.folder / "cache", list_file).stdout.strip(), "false")
        # Reading an entry only changes its time.
        os.utime(self.folder / "cache" / "one", (1, 1))
        self.assertEqual(run("changed", self.folder / "cache", list_file).stdout.strip(), "false")
        touch(self.folder / "cache" / "two")
        self.assertEqual(run("changed", self.folder / "cache", list_file).stdout.strip(), "true")

    def test_a_build_cache_that_does_not_exist_yet_has_nothing_that_changed(self):
        list_file = self.folder / "list.txt"
        self.assertEqual(run("snapshot", self.folder / "none", list_file).returncode, 0)
        self.assertEqual(run("changed", self.folder / "none", list_file).stdout.strip(), "false")

    def test_results_that_nobody_used_for_the_given_days_are_deleted(self):
        touch(self.folder / "old", 5)
        touch(self.folder / "new", 1)
        done = run("expire", self.folder, 3)
        self.assertEqual(done.returncode, 0, done.stderr)
        self.assertFalse((self.folder / "old").exists())
        self.assertTrue((self.folder / "new").exists())

    def test_a_result_that_was_read_lately_stays(self):
        touch(self.folder / "read", 5)
        os.utime(self.folder / "read", (self.folder.stat().st_mtime, (self.folder / "read").stat().st_mtime))
        self.assertEqual(run("expire", self.folder, 3).returncode, 0)
        self.assertTrue((self.folder / "read").exists())

    def test_wrong_arguments_are_refused(self):
        for arguments in ((), ("home",), ("expire", "x", "many"), ("other", "a", "b")):
            self.assertEqual(run(*arguments).returncode, 2, arguments)


if __name__ == "__main__":
    unittest.main()
