import json
import os
import pathlib
import shutil
import subprocess
import tempfile
import unittest

SCRIPTS = pathlib.Path(__file__).resolve().parent

# Stands in for Gradle: notes how it was called, and puts the pictures of the second drawing of this side where the build would put them.
GRADLE = """#!/usr/bin/env bash
echo "$(basename "$PWD") $*" >> "$CALLS"
echo "what Gradle prints"
if [ -d again ]; then mkdir -p app/build/picture-tests && cp -r again app/build/picture-tests/again; fi
"""


def draw(folder: pathlib.Path, pictures: dict[str, str]) -> None:
    for name, content in pictures.items():
        path = folder / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content)


class ChangedPictures(unittest.TestCase):
    """The job of the picture tests draws a screen a second time when one of its pictures differs from the base. A picture that is not the same
    twice has to fail the job of the pull request that draws it, and a pull request that changes no picture has to pay nothing for it. A change
    fails the job unless the pull request names its screen."""

    def setUp(self):
        folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, folder, True)
        self.calls, self.head, self.base = folder / "calls", folder / "head", folder / "base"
        for name in ("changed_pictures.sh", "compare_pictures.py"):
            (self.head / "scripts").mkdir(parents=True, exist_ok=True)
            shutil.copy(SCRIPTS / name, self.head / "scripts" / name)
        gradle = self.head / "scripts" / "gradle_with_retry.sh"
        gradle.write_text(GRADLE)
        gradle.chmod(0o755)
        (self.head / ".github").mkdir()
        (self.head / ".github" / "picture-changes.json").write_text(
            json.dumps({"changes": [{"branch": "new-search", "screens": ["Search"], "reason": "A new field"}]}))
        (self.base / "app").mkdir(parents=True)
        (self.base / "app" / "build.gradle.kts").write_text("picturesScreens")

    def pictures(self, base: dict[str, str], head: dict[str, str], base_again: dict[str, str], head_again: dict[str, str]) -> None:
        draw(self.base.parent / "base-pictures", base)
        draw(self.head / "pictures", head)
        draw(self.base / "again", base_again)
        draw(self.head / "again", head_again)

    def run_script(self, branch: str = "new-search") -> subprocess.CompletedProcess:
        return subprocess.run(["scripts/changed_pictures.sh", str(self.base), "SmallScreenPictures*", "pictures", "changes"], cwd=self.head,
                              env={**os.environ, "CALLS": str(self.calls), "BRANCH": branch}, capture_output=True, text=True)

    def called(self) -> list[str]:
        return self.calls.read_text().splitlines() if self.calls.exists() else []

    def test_nothing_is_drawn_again_when_no_picture_differs(self):
        self.pictures({"Search/a.png": "1"}, {"Search/a.png": "1"}, {}, {})
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertEqual([], self.called())
        self.assertIn("No picture differs.", done.stdout)

    def test_a_planted_picture_that_is_not_the_same_twice_fails_the_job(self):
        self.pictures({"Planted/a.png": "read", "Search/a.png": "1"}, {"Planted/a.png": "not read yet", "Search/a.png": "1"},
                      {"Planted/a.png": "read"}, {"Planted/a.png": "read"})
        done = self.run_script()
        self.assertEqual(1, done.returncode)
        self.assertIn("**Not the same twice, Planted** (1)", done.stdout)

    def test_the_screens_that_differ_are_drawn_again_by_the_code_of_each_side(self):
        self.pictures({"Queue/a.png": "1", "Search/a.png": "1"}, {"Queue/a.png": "1", "Search/a.png": "2"}, {"Search/a.png": "1"}, {"Search/a.png": "2"})
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertIn("| Changed | 1 |", done.stdout)
        switches = "--daemon :app:pictureTests -PpicturesFilter=SmallScreenPictures* -PpicturesScreens=Search -PpicturesFolder=again -PpicturesRules=off"
        self.assertEqual([f"head {switches}", f"base {switches}"], self.called())
        self.assertEqual("2", (self.head / "changes" / "head" / "Search" / "a.png").read_text())
        # The output goes into the summary of the job, which holds the list and nothing of Gradle.
        self.assertNotIn("Gradle", done.stdout)

    def test_a_change_of_a_screen_that_the_branch_does_not_name_fails_the_job(self):
        self.pictures({"Search/a.png": "1"}, {"Search/a.png": "2"}, {"Search/a.png": "1"}, {"Search/a.png": "2"})
        done = self.run_script(branch="move-the-search")
        self.assertEqual(1, done.returncode)
        self.assertIn("changes pictures of Search and does not say so", done.stderr)

    def test_the_top_of_a_stack_gives_the_branches_of_all_its_pull_requests(self):
        self.pictures({"Search/a.png": "1"}, {"Search/a.png": "2"}, {"Search/a.png": "1"}, {"Search/a.png": "2"})
        done = self.run_script(branch="new-search move-the-search")
        self.assertEqual(0, done.returncode, done.stderr)

    def test_a_base_that_does_not_know_the_switches_is_not_drawn_again(self):
        (self.base / "app" / "build.gradle.kts").write_text("picturesFilter")
        self.pictures({"Search/a.png": "1"}, {"Search/a.png": "2"}, {}, {"Search/a.png": "2"})
        self.assertEqual(0, self.run_script().returncode)
        self.assertEqual(["head"], [call.split()[0] for call in self.called()])

    def test_a_second_drawing_without_pictures_fails_the_job(self):
        self.pictures({"Search/a.png": "1"}, {"Search/a.png": "2"}, {}, {})
        done = self.run_script()
        self.assertEqual(1, done.returncode)
        self.assertIn("left no picture", done.stderr)

    def test_a_head_without_pictures_fails_the_job(self):
        self.pictures({"Search/a.png": "1"}, {}, {}, {})
        self.assertEqual(2, self.run_script().returncode)


if __name__ == "__main__":
    unittest.main()
