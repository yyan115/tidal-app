import pathlib
import subprocess
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
# What stands at the top of the project. A new entry is added here on purpose, so that a file of a tool or of a computer does not get in with a commit.
TOP = {".editorconfig", ".git-blame-ignore-revs", ".gitattributes", ".github", ".gitignore", "CHANGELOG.md", "LICENSE", "NOTICE", "README.md", "VERSION", "app",
       "build.gradle.kts", "buildscript-gradle.lockfile", "config", "core", "docs", "fastlane", "gradle", "gradle.lockfile", "gradle.properties", "gradlew", "gradlew.bat",
       "lint-rules", "scripts", "settings-gradle.lockfile", "settings.gradle.kts"}


class FilesOfTheProject(unittest.TestCase):
    def test_only_what_is_named_here_stands_at_the_top_of_the_project(self):
        listed = subprocess.run(["git", "ls-files", "-z"], cwd=ROOT, check=True, capture_output=True, text=True).stdout.split("\0")
        there = {path.split("/")[0] for path in listed if path}
        self.assertEqual(set(), there - TOP, "Take the file out, or add it to TOP in scripts/test_files_of_the_project.py when it belongs to the project.")
        self.assertEqual(set(), TOP - there, "TOP in scripts/test_files_of_the_project.py names something that is gone.")


if __name__ == "__main__":
    unittest.main()
