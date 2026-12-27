import fnmatch
import json
import os
import pathlib
import re
import shutil
import stat
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parent.parent
NAMESPACE = "{https://schema.gradle.org/dependency-verification}"
UPDATE = "Run scripts/update_locked_libraries.sh, review the changes of the lists and commit them."
LOCK_FILES = ("gradle.lockfile", "buildscript-gradle.lockfile", "settings-gradle.lockfile", "app/gradle.lockfile", "core/gradle.lockfile",
              "lint-rules/gradle.lockfile", "app/buildscript-gradle.lockfile", "core/buildscript-gradle.lockfile",
              "lint-rules/buildscript-gradle.lockfile")
# Libraries of the catalog that no lock file holds. Spotless takes ktlint in a configuration of its own, which Gradle cannot lock, so only
# the checksums hold it. A library of the catalog that is not used is not resolved either.
NOT_LOCKED = {"com.pinterest.ktlint:ktlint-cli", "androidx.compose.material:material-icons-extended"}


def locked() -> set:
    found = set()
    for path in ROOT.rglob("*gradle.lockfile"):
        if "build" in path.relative_to(ROOT).parts:
            continue
        for line in path.read_text(encoding="utf-8").splitlines():
            if line and not line.startswith("#") and not line.startswith("empty="):
                found.add(line.split("=", 1)[0])
    return found


def components() -> list:
    return list(ET.parse(ROOT / "gradle" / "verification-metadata.xml").getroot().iter(NAMESPACE + "component"))


def catalog() -> list:
    """The libraries of the catalog that name a version, as module and version. Guava has a version for Android and one for the tools of the build."""
    text = (ROOT / "gradle" / "libs.versions.toml").read_text(encoding="utf-8")
    versions = dict(re.findall(r'^([\w-]+) = "([^"]+)"$', text, re.MULTILINE))
    libraries = re.findall(r'module = "([^"]+)", (version\.ref|version) = "([^"]+)"', text)
    return [(module, versions[version] if how == "version.ref" else version) for module, how, version in libraries]


class LockedLibraries(unittest.TestCase):
    """Every library and plugin of the app and the build has a version in a lock file and a checksum in gradle/verification-metadata.xml, so
    that a build fails when either changes without the lists being written again on purpose."""

    def test_every_project_has_its_lock_files(self):
        for name in LOCK_FILES:
            self.assertTrue((ROOT / name).is_file(), name)

    def test_every_library_of_the_catalog_is_locked_at_its_version(self):
        found = locked()
        missing = [f"{module}:{version}" for module, version in catalog() if module not in NOT_LOCKED and f"{module}:{version}" not in found]
        self.assertEqual([], missing, f"These libraries are not in a lock file. {UPDATE}")
        for module in NOT_LOCKED:
            self.assertEqual([], [entry for entry in found if entry.startswith(module + ":")], f"{module} is locked now, so take it off the list")

    def test_every_plugin_of_the_catalog_is_locked_at_its_version(self):
        text = (ROOT / "gradle" / "libs.versions.toml").read_text(encoding="utf-8")
        versions = dict(re.findall(r'^([\w-]+) = "([^"]+)"$', text, re.MULTILINE))
        plugins = re.findall(r'^[\w-]+ = \{ id = "([^"]+)", version\.ref = "([^"]+)" \}$', text, re.MULTILINE)
        self.assertTrue(plugins)
        missing = sorted({f"{plugin}:{plugin}.gradle.plugin:{versions[version]}" for plugin, version in plugins} - locked())
        self.assertEqual([], missing, f"These plugins are not in a lock file. {UPDATE}")

    def test_the_checksums_are_sha256_and_only_sources_and_documentation_are_exempt(self):
        root = ET.parse(ROOT / "gradle" / "verification-metadata.xml").getroot()
        settings = root.find(NAMESPACE + "configuration")
        self.assertEqual("true", settings.find(NAMESPACE + "verify-metadata").text)
        self.assertEqual(["verify-metadata", "verify-signatures", "trusted-artifacts"], [part.tag.removeprefix(NAMESPACE) for part in settings])
        # A development environment fetches the sources and the documentation of the libraries, and no build reads them.
        self.assertEqual([".*-(sources|javadoc)[.]jar"], [trust.get("file") for trust in settings.find(NAMESPACE + "trusted-artifacts")])
        artifacts = list(root.iter(NAMESPACE + "artifact"))
        self.assertGreater(len(artifacts), 100)
        for artifact in artifacts:
            # A file with a second checksum has the second value below the first.
            kinds = [part.tag.removeprefix(NAMESPACE) for part in artifact.iter()]
            self.assertEqual(["artifact", "sha256"], kinds, artifact.get("name"))

    def test_the_build_file_says_how_to_update_the_lists_and_the_script_exists(self):
        text = (ROOT / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn("scripts/update_locked_libraries.sh", text)
        script = ROOT / "scripts" / "update_locked_libraries.sh"
        self.assertTrue(script.stat().st_mode & stat.S_IXUSR, "The script is not executable")

    def test_every_configuration_is_locked_in_the_strict_mode(self):
        """The plugins of the root, the libraries of every project and the plugins of the modules. In the strict mode a configuration that no lock
        file names fails, so that a new one cannot stay out of the lists."""
        text = (ROOT / "build.gradle.kts").read_text(encoding="utf-8")
        switch = 'if (providers.gradleProperty("libraryLocks").orNull != "off") {'
        for block, call in (("\nbuildscript {", "dependencyLocking {"), ("\nallprojects {", "dependencyLocking {"),
                            ("\nsubprojects {\n    if", "buildscript.dependencyLocking {")):
            locked_block = text[text.index(block):]
            locked_block = locked_block[:locked_block.index("LockMode.STRICT")]
            self.assertIn(switch, locked_block)
            self.assertIn(call, locked_block)
            self.assertIn("lockAllConfigurations()", locked_block)
        self.assertEqual(3, text.count(switch))

    def test_only_the_build_for_codeql_leaves_out_the_lock_files(self):
        """Its version of Kotlin is not the one of the app. The checksums of that version are in the list, so its files are checked as well."""
        users = sorted(str(path.relative_to(ROOT)) for path in (ROOT / ".github").rglob("*.yml") if "libraryLocks" in path.read_text(encoding="utf-8"))
        self.assertEqual([".github/workflows/codeql.yml"], users)
        self.assertNotIn("libraryLocks", (ROOT / "gradle.properties").read_text(encoding="utf-8"))
        version = re.search(r"^version=(.+)$", (ROOT / "scripts" / "kotlin_for_codeql.sh").read_text(encoding="utf-8"), re.MULTILINE).group(1)
        names = {(component.get("name"), component.get("version")) for component in components() if component.get("group") == "org.jetbrains.kotlin"}
        for name in ("kotlin-gradle-plugin", "kotlin-compiler-embeddable", "compose-compiler-gradle-plugin"):
            self.assertIn((name, version), names)

    def test_the_tools_of_the_android_build_are_recorded_for_every_operating_system(self):
        files = [artifact.get("name") for component in components() if component.get("name") == "aapt2" for artifact in component.iter(NAMESPACE + "artifact")]
        for system in ("linux", "osx", "windows"):
            self.assertEqual(1, len([name for name in files if name.endswith(f"-{system}.jar")]), system)

    def test_the_generated_lists_are_not_counted_by_the_size_check(self):
        ignored = [entry["pattern"] for entry in json.loads((ROOT / ".github" / "change-size.json").read_text(encoding="utf-8"))["ignored_paths"]]
        for path in LOCK_FILES + ("gradle/verification-metadata.xml",):
            self.assertTrue(any(fnmatch.fnmatch(path, pattern) for pattern in ignored), path)


# The names of the two lists of the small project below, and what its catalog holds before a run.
METADATA = "gradle/verification-metadata.xml"
LOCKS = ("gradle.lockfile", "app/gradle.lockfile", "buildscript-gradle.lockfile")
CATALOG = '[versions]\nkotlin = "2.5.0"\n'
CHECK = """jobs:
  build:
    steps:
      - run: scripts/gradle_with_retry.sh --no-daemon detekt :core:test
"""
CODEQL = """jobs:
  analyze:
    steps:
      - run: scripts/kotlin_for_codeql.sh
      - run: scripts/gradle_with_retry.sh --no-daemon -PlibraryLocks=off :app:assembleDebug
"""
# Stands in for Gradle. It writes down its arguments and the catalog that it sees, fails in the run that FAKE_FAIL names, and writes the lists of the run.
FAKE = """#!/usr/bin/env bash
printf '%s\\n' "$*" >> calls.log
run="$(wc -l < calls.log)"
cp gradle/libs.versions.toml "catalog-$run.toml"
cp gradle/verification-metadata.xml "checksums-$run.xml"
ls *gradle.lockfile */*gradle.lockfile > "locks-$run.log" 2> /dev/null
if [ "$FAKE_FAIL" = "$run" ]; then echo broken > gradle/verification-metadata.xml; exit 1; fi
if [ "$run" = 1 ]; then printf 'new' > gradle.lockfile; printf 'new' > buildscript-gradle.lockfile; fi
cp "new-$run.xml" gradle/verification-metadata.xml
"""


def component(name: str, version: str, checksum: str, second: str = "") -> str:
    value = f'<sha256 value="{checksum}"><also-trust value="{second}"/></sha256>' if second else f'<sha256 value="{checksum}"/>'
    group = "com.android.tools.build" if name == "aapt2" else "a"
    return f'      <component group="{group}" name="{name}" version="{version}">\n<artifact name="{name}-{version}.jar">{value}</artifact></component>\n'


def metadata(*components_of_it: str) -> str:
    return ('<?xml version="1.0" encoding="UTF-8"?>\n<verification-metadata xmlns="https://schema.gradle.org/dependency-verification">\n<components>\n'
            + "".join(components_of_it) + "</components>\n</verification-metadata>\n")


OLD = metadata(component("kept", "1", "aa"), component("gone", "1", "bb"))
AAPT2 = component("aapt2", "9.5", "dd")


class UpdateScript(unittest.TestCase):
    """scripts/update_locked_libraries.sh writes the lists with two runs of Gradle and refuses a file that changed under the same version."""

    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder)
        for name in ("scripts", ".github/workflows", "gradle", "app"):
            (self.folder / name).mkdir(parents=True)
        for name in ("update_locked_libraries.sh", "update_locked_libraries.init.gradle", "gradle_calls.py", "requested_tasks.py", "kotlin_for_codeql.sh", "locked_lists.py",
                     "gradle_with_retry.sh"):
            shutil.copy(ROOT / "scripts" / name, self.folder / "scripts")
        for name, text in {".github/workflows/check.yml": CHECK, ".github/workflows/codeql.yml": CODEQL, METADATA: OLD, "gradlew": FAKE,
                           "gradle/libs.versions.toml": CATALOG, **dict.fromkeys(LOCKS, "old")}.items():
            (self.folder / name).write_text(text, encoding="utf-8")
        (self.folder / "gradlew").chmod(0o755)

    def run_script(self, first: str = OLD, second: str = "", fail: str = ""):
        for number, text in (("1", first), ("2", second or first)):
            (self.folder / f"new-{number}.xml").write_text(text, encoding="utf-8")
        environment = {name: value for name, value in os.environ.items() if name != "GRADLE"}
        return subprocess.run(["bash", str(self.folder / "scripts" / "update_locked_libraries.sh")], cwd=self.folder, capture_output=True, text=True,
                              env={**environment, "FAKE_FAIL": fail})

    def read(self, name: str) -> str:
        return (self.folder / name).read_text(encoding="utf-8")

    def assert_the_lists_are_as_they_were(self):
        self.assertEqual(OLD, self.read(METADATA))
        self.assertEqual(["old"] * 3, [self.read(name) for name in LOCKS])
        self.assertEqual(CATALOG, self.read("gradle/libs.versions.toml"))

    def test_it_runs_the_tasks_of_every_workflow_and_writes_the_lists_from_nothing(self):
        kept, new = component("kept", "1", "aa"), component("new", "2", "cc")
        done = self.run_script(metadata(kept, new, AAPT2), metadata(kept, new, AAPT2, component("kotlin", "2.4.21", "ee")))
        self.assertEqual(0, done.returncode, done.stderr)
        first, second = (call.split() for call in self.read("calls.log").splitlines())
        for call in (first, second):
            for flag in ("--rerun-tasks", "--no-build-cache", "--refresh-dependencies", "--write-verification-metadata", "sha256", "--init-script"):
                self.assertIn(flag, call)
        self.assertEqual(["--write-locks", "detekt", ":core:test", "resolveAndLockAll"], first[first.index("sha256") + 1:])
        self.assertEqual(["-PlibraryLocks=off", "-Pcoverage", "-Paapt2Version=9.5", ":app:assembleDebug", ":app:assembleDebug", "fetchToolsOfOtherSystems"],
                         second[second.index("sha256") + 1:])
        # The first run finds empty lists. The second one builds with the version of Kotlin of the CodeQL job, and the catalog is as it was afterwards.
        self.assertEqual("", self.read("locks-1.log"))
        self.assertNotIn("<component ", self.read("checksums-1.xml"))
        self.assertIn('<trust file=".*-(sources|javadoc)[.]jar"', self.read("checksums-1.xml"))
        self.assertEqual(CATALOG, self.read("catalog-1.toml"))
        self.assertRegex(self.read("catalog-2.toml"), r'(?m)^kotlin = "(?!2\.5\.0")[\d.]+"$')
        self.assertEqual(CATALOG, self.read("gradle/libs.versions.toml"))
        self.assertIn("Added a:new:2\n", done.stdout)
        self.assertIn("Removed a:gone:1\n", done.stdout)
        self.assertIn("3 files added to the checksums, 1 removed, 4 in all", done.stdout)
        self.assertNotIn("gone", self.read(METADATA))
        self.assertEqual("new", self.read("gradle.lockfile"))
        self.assertFalse((self.folder / "app" / "gradle.lockfile").exists(), "A lock file that Gradle does not write any more leaves the lists")

    def test_no_task_of_the_checks_runs_while_the_lists_are_written(self):
        """A new version that the code does not compile with is the one that needs new lists first, so that the checks show what does not fit."""
        rules = (ROOT / "scripts" / "update_locked_libraries.init.gradle").read_text(encoding="utf-8")
        rules = "\n".join(line for line in rules.splitlines() if not line.startswith("//"))
        chosen = rules[rules.index("graph.allTasks.findAll {"):rules.index("}.each { task ->")]
        # The exceptions are the tasks of the script itself, the tasks that pack the classes of a module, and the formatter of the code.
        self.assertEqual(["org.gradle.jvm.tasks.Jar"], re.findall(r"instanceof ([\w.]+)", chosen))
        self.assertEqual(["com.diffplug.gradle.spotless.SpotlessTask"], re.findall(r"startsWith\('([\w.]+)'\)", chosen))
        self.run_script(metadata(AAPT2))
        asked = " ".join(call.split("sha256", 1)[1] for call in self.read("calls.log").splitlines()).split()
        own = [task for task in asked if not task.startswith("-") and task not in ("detekt", ":core:test", ":app:assembleDebug")]
        self.assertEqual(["resolveAndLockAll", "fetchToolsOfOtherSystems"], own)
        self.assertEqual(own, re.findall(r"'(\w+)'[\],]", chosen))
        # Every other task reads its files and says that it does not run.
        self.assertRegex(rules, r"task\.onlyIf\([^)]*\) \{\n[^\n]*task\.inputs\.files\.files[^\n]*\n\s*false\n\s*\}")

    def test_it_refuses_a_file_that_changed_under_the_same_version_and_keeps_the_old_lists(self):
        for new in (component("kept", "1", "ff"), component("kept", "1", "aa", second="ff"), component("other", "1", "aa", second="ff")):
            (self.folder / "calls.log").unlink(missing_ok=True)
            done = self.run_script(metadata(new, AAPT2))
            self.assertNotEqual(0, done.returncode)
            self.assertIn("-1.jar", done.stderr)
            self.assert_the_lists_are_as_they_were()

    def test_it_keeps_the_old_lists_when_one_of_the_runs_fails(self):
        for run in ("1", "2"):
            (self.folder / "calls.log").unlink(missing_ok=True)
            self.assertNotEqual(0, self.run_script(metadata(AAPT2), fail=run).returncode)
            self.assert_the_lists_are_as_they_were()

    def test_it_stops_before_gradle_when_it_cannot_read_a_call_of_a_workflow(self):
        (self.folder / ".github" / "workflows" / "check.yml").write_text(CHECK.replace("detekt", "--unknown detekt"), encoding="utf-8")
        done = self.run_script()
        self.assertNotEqual(0, done.returncode)
        self.assertIn(".github/workflows/check.yml:4", done.stderr)
        self.assertFalse((self.folder / "calls.log").exists())
        self.assert_the_lists_are_as_they_were()


if __name__ == "__main__":
    unittest.main()
