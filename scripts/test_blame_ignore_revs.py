"""Checks .git-blame-ignore-revs, the list of the commits that changed only the layout of the code and that git blame skips.

A line that is not the full hash of a commit stops git blame with an error for everyone who has set the file, so every line is checked.
"""
import pathlib
import subprocess
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
FILE = ROOT / ".git-blame-ignore-revs"


def revisions() -> list[str]:
    lines = (line.strip() for line in FILE.read_text(encoding="utf-8").splitlines())
    return [line for line in lines if line and not line.startswith("#")]


def git(*arguments: str) -> subprocess.CompletedProcess:
    return subprocess.run(["git", "-C", str(ROOT), *arguments], capture_output=True, text=True, check=False)


class BlameIgnoreRevsTest(unittest.TestCase):
    def test_every_line_is_a_full_hash(self):
        self.assertTrue(revisions())
        for revision in revisions():
            self.assertRegex(revision, r"^[0-9a-f]{40}$")

    def test_every_hash_is_a_commit_of_the_history(self):
        if git("rev-parse", "--is-shallow-repository").stdout.strip() != "false":
            self.skipTest("The history is not complete here, as in a shallow checkout.")
        for revision in revisions():
            self.assertEqual(0, git("merge-base", "--is-ancestor", revision, "HEAD").returncode, revision)


if __name__ == "__main__":
    unittest.main()
