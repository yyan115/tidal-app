import pathlib
import re
import subprocess
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
BUILD = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
TOOLS = "36.0.0"


def compiled_with() -> str:
    """The version of the Android SDK that the app is compiled with, as the name of its package has it."""
    found = re.search(r"compileSdk \{\s*version = release\((\d+)\) \{ minorApiLevel = (\d+) \}\s*\}", BUILD)
    if not found:
        raise AssertionError("app/build.gradle.kts names no compileSdk in the known form")
    return ".".join(found.groups())


def workflows() -> dict[str, str]:
    """The workflows and the shared actions by their path."""
    listed = subprocess.run(["git", "ls-files", ".github/workflows", ".github/actions"], cwd=ROOT, capture_output=True, text=True, check=True).stdout
    return {name: (ROOT / name).read_text(encoding="utf-8") for name in listed.split() if name.endswith(".yml")}


class AndroidSdk(unittest.TestCase):
    """The plugin of Android downloads a platform that is missing in the middle of a build, without a second try. So every job installs the platform of
    compileSdk before it builds."""

    def test_every_job_installs_the_platform_and_the_tools_that_the_app_is_built_with(self):
        installs = [(name, line.strip()) for name, text in workflows().items() for line in text.splitlines() if "platforms;" in line or "build-tools;" in line]
        self.assertGreater(len(installs), 10)
        asked = f"'platforms;android-{compiled_with()}' 'build-tools;{TOOLS}'"
        self.assertEqual([], [(name, line) for name, line in installs if not line.endswith(asked)])

    def test_a_job_that_looks_for_the_packages_looks_for_the_same_ones(self):
        folders = [(name, folder) for name, text in workflows().items() for folder in re.findall(r"\$ANDROID_HOME/((?:platforms|build-tools)/[^\"/]+)", text)]
        self.assertEqual({f"platforms/android-{compiled_with()}", f"build-tools/{TOOLS}"}, {folder for _, folder in folders})

    def test_the_readme_names_the_packages(self):
        readme = (ROOT / "README.md").read_text(encoding="utf-8")
        self.assertIn(f"Android SDK {compiled_with()} and Android build tools {TOOLS}", readme)


if __name__ == "__main__":
    unittest.main()
