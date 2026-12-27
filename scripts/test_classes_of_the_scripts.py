"""Fails when a script or a workflow names a class of the project that neither the app nor the test app has.

A script names a class to the test runner, such as a filter or a test, and to Android, such as an activity. A name without a class ends the run only when the
line that holds it runs, and some lines run in no pull request, such as the second start after a lost emulator.
"""
import pathlib
import re
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
# Where a script writes the name of a class: after the package, after PACKAGE of a Python script, or after $code of a shell script.
NAME = re.compile(r"(?:io\.github\.yyan115\.opentune\.|\{PACKAGE\}\.?|\$code\.)((?:[a-z]\w*\.)*[A-Z]\w*)")
DECLARED = re.compile(r"^(?:(?:public|internal|private|abstract|open|data|sealed|final|enum|annotation|value)\s+)*(?:class|object|interface)\s+([A-Z]\w*)", re.M)
PACKAGE = re.compile(r"^package\s+io\.github\.yyan115\.opentune\.?([\w.]*)", re.M)
# Names under which scripts record the results of their own runs. No runner and no device loads them.
RECORDED_AS = {"LongPlay", "Monkey"}


def named(texts: dict[str, str]) -> dict[str, set[str]]:
    """The names of classes in the texts, each with the files that name it, without the package of the app."""
    found: dict[str, set[str]] = {}
    for file, text in texts.items():
        for name in NAME.findall(text):
            found.setdefault(name, set()).add(file)
    return found


def declared(folders: list[pathlib.Path]) -> set[str]:
    """The classes of the Kotlin and Java files of the folders, with their package below the one of the app."""
    found = set()
    for folder in folders:
        for path in [*folder.rglob("*.kt"), *folder.rglob("*.java")]:
            text = path.read_text(encoding="utf-8")
            if package := PACKAGE.search(text):
                found.update(f"{package.group(1)}.{name}".lstrip(".") for name in DECLARED.findall(text))
    return found


def absent(texts: dict[str, str]) -> list[str]:
    """The names that no class of the app or of the test app has. A name of the package core may be one of the unit tests of that module."""
    installed = [*(folder for folder in (ROOT / "app" / "src").iterdir() if folder.name != "test"),
                 *(ROOT / "core" / "src" / part for part in ("main", "brokenInput", "repeat"))]
    on_device = declared(installed)
    on_machine = declared([ROOT / "core" / "src" / part for part in ("test", "repeatUnit")])
    return sorted(f"{name}, named by {', '.join(sorted(files))}" for name, files in named(texts).items()
                  if name not in RECORDED_AS and name not in on_device and not (name.startswith("core.") and name in on_machine))


def scripts() -> dict[str, str]:
    """The text of every script and workflow, without the tests of the scripts, which name classes that are absent on purpose."""
    files = [path for pattern in ("scripts/*.py", "scripts/*.sh", ".github/workflows/*.yml", ".github/actions/*/action.yml") for path in ROOT.glob(pattern)
             if not path.name.startswith("test_")]
    return {path.relative_to(ROOT).as_posix(): path.read_text(encoding="utf-8") for path in files}


class ClassesOfTheScripts(unittest.TestCase):
    def test_every_class_that_a_script_names_is_in_the_app_or_in_the_test_app(self):
        self.assertEqual([], absent(scripts()))

    def test_a_name_without_a_class_is_found_in_each_way_of_writing_it(self):
        texts = {"a.sh": "filter=io.github.yyan115.opentune.NoSuchFilter am start $pkg/$code.preview.NoSuchActivity",
                 "b.py": 'LEAVE_OUT = f"{PACKAGE}NoSuchLeftOut"', "c.sh": "class=io.github.yyan115.opentune.core.NoSuchUnitTests"}
        self.assertEqual(["NoSuchFilter, named by a.sh", "NoSuchLeftOut, named by b.py", "core.NoSuchUnitTests, named by c.sh", "preview.NoSuchActivity, named by a.sh"],
                         absent(texts))

    def test_the_names_that_are_only_recorded_are_still_named_by_a_script(self):
        self.assertEqual(set(), RECORDED_AS - set(named(scripts())))


if __name__ == "__main__":
    unittest.main()
