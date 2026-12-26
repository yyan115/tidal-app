import json
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

import yaml

FOLDER = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(FOLDER))
import changed_tests  # noqa: E402

ROOT = FOLDER.parent
ENVIRONMENT = {**os.environ, "HOME": "/nonexistent", "GIT_CONFIG_GLOBAL": "/dev/null", "GIT_CONFIG_SYSTEM": "/dev/null", "GIT_AUTHOR_NAME": "Test",
               "GIT_AUTHOR_EMAIL": "test@example.org", "GIT_COMMITTER_NAME": "Test", "GIT_COMMITTER_EMAIL": "test@example.org"}
CORE = "core/src/test/kotlin/io/github/yyan115/opentune/core/"
APP = "app/src/test/kotlin/io/github/yyan115/opentune/"
DEVICE = "app/src/androidTest/kotlin/io/github/yyan115/opentune/"
LINT = "lint-rules/src/test/kotlin/io/github/yyan115/opentune/lint/"
BROKEN = "core/src/brokenInput/kotlin/io/github/yyan115/opentune/core/"
PREFIX = "io.github.yyan115.opentune.core."


def source(name: str, body: str, header: str = "", package: str = "io.github.yyan115.opentune.core") -> str:
    """A test class with the members of body."""
    return f"package {package}\n\nimport org.junit.Test\n\n{header}class {name} {{\n{body}}}\n"


def helper(name: str, body: str) -> str:
    return f"package io.github.yyan115.opentune.core\n\nobject {name} {{\n{body}}}\n"


class Repository:
    """A repository in a folder of its own, with the base commit and the head commit of a made-up pull request."""

    def __init__(self, test: unittest.TestCase):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        test.addCleanup(shutil.rmtree, self.folder, True)
        previous = os.getcwd()
        os.chdir(self.folder)
        test.addCleanup(os.chdir, previous)
        self.git("init", "-q")

    def git(self, *arguments: str) -> str:
        return subprocess.run(["git", *arguments], cwd=self.folder, env=ENVIRONMENT, check=True, capture_output=True, text=True).stdout.strip()

    def commit(self, files: dict[str, str | None]) -> str:
        for path, text in files.items():
            target = self.folder / path
            if text is None:
                target.unlink()
                continue
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(text, encoding="utf-8")
        self.git("add", "-A")
        self.git("commit", "-q", "--allow-empty", "-m", "change")
        return self.git("rev-parse", "HEAD")


class ChangedTests(unittest.TestCase):
    def found(self, before: dict[str, str], after: dict[str, str | None]) -> changed_tests.Found:
        repository = Repository(self)
        base = repository.commit(before)
        return changed_tests.find(base, repository.commit(after))

    def listed(self, before: dict[str, str], after: dict[str, str | None], module: str = "core") -> dict[str, str]:
        return {name.removeprefix(PREFIX): reason for name, reason in self.found(before, after).listed[module].items()}

    def test_a_test_that_is_added_is_listed(self):
        before = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n")}
        after = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n    @Test fun b() { two() }\n")}
        self.assertEqual({"FooTest#b": "new test"}, self.listed(before, after))

    def test_a_test_that_changes_is_listed_and_the_one_next_to_it_is_not(self):
        before = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n    @Test fun b() { two() }\n")}
        after = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n    @Test fun b() { three() }\n")}
        self.assertEqual({"FooTest#b": "changed test"}, self.listed(before, after))

    def test_a_new_layout_and_a_new_comment_change_no_test(self):
        before = {CORE + "FooTest.kt": source("FooTest", '    @Test fun a() {\n        one(1, "x")\n    }\n')}
        after = {CORE + "FooTest.kt": source("FooTest", '    // What it checks.\n    @Test\n    fun a() {\n        one(\n            1,\n            "x",\n        )\n    }\n')}
        found = self.found(before, after)
        self.assertEqual({"core": {}, "app": {}, "lint-rules": {}, "device": {}}, found.listed)

    def test_a_test_with_a_new_name_and_the_same_text_is_not_listed_and_is_named_as_renamed(self):
        before = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n")}
        after = {CORE + "FooTest.kt": source("FooTest", "    @Test fun b() { one() }\n")}
        found = self.found(before, after)
        self.assertEqual({}, found.listed["core"])
        self.assertEqual([f"{PREFIX}FooTest#a is now {PREFIX}FooTest#b"], found.renamed)
        self.assertEqual([], found.deleted)

    def test_a_class_that_moves_to_a_new_name_and_file_is_not_listed(self):
        before = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n    @Test fun b() { two() }\n")}
        after = {CORE + "FooTest.kt": None, CORE + "BarTest.kt": source("BarTest", "    @Test fun a() { one() }\n    @Test fun b() { two() }\n")}
        found = self.found(before, after)
        self.assertEqual({}, found.listed["core"])
        self.assertEqual(2, len(found.renamed))

    def test_a_test_with_a_new_name_and_a_new_text_is_listed(self):
        before = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n")}
        after = {CORE + "FooTest.kt": source("FooTest", "    @Test fun b() { two() }\n")}
        found = self.found(before, after)
        self.assertEqual({f"{PREFIX}FooTest#b": "new test"}, found.listed["core"])
        self.assertEqual([f"{PREFIX}FooTest#a"], found.deleted)

    def test_a_test_that_is_deleted_is_not_listed_and_is_named(self):
        before = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n    @Test fun b() { two() }\n")}
        after = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n")}
        found = self.found(before, after)
        self.assertEqual({}, found.listed["core"])
        self.assertEqual([f"{PREFIX}FooTest#b"], found.deleted)

    def test_a_change_of_the_setup_lists_every_test_of_the_class(self):
        body = "    @Before fun before() { one() }\n    @Test fun a() { x() }\n    @Test fun b() { y() }\n"
        before = {CORE + "FooTest.kt": source("FooTest", body), CORE + "BarTest.kt": source("BarTest", "    @Test fun c() { z() }\n")}
        after = {CORE + "FooTest.kt": source("FooTest", body.replace("one()", "two()"))}
        listed = self.listed(before, after)
        self.assertEqual({"FooTest#a", "FooTest#b"}, set(listed))
        self.assertIn("sets up every test", listed["FooTest#a"])

    def test_a_change_of_the_header_of_a_class_lists_every_test_of_it(self):
        before = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { x() }\n    @Test fun b() { y() }\n")}
        after = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { x() }\n    @Test fun b() { y() }\n", header="@RunWith(Other::class)\n")}
        self.assertEqual({"FooTest#a", "FooTest#b"}, set(self.listed(before, after)))

    def test_a_private_helper_that_changes_lists_the_tests_that_use_it_directly_or_through_another_helper(self):
        body = ("    private fun low() = 1\n    private fun high() = low() + 1\n    @Test fun a() { check(low()) }\n    @Test fun b() { check(high()) }\n"
                "    @Test fun c() { check(7) }\n")
        before = {CORE + "FooTest.kt": source("FooTest", body)}
        after = {CORE + "FooTest.kt": source("FooTest", body.replace("fun low() = 1", "fun low() = 2"))}
        listed = self.listed(before, after)
        self.assertEqual({"FooTest#a", "FooTest#b"}, set(listed))
        self.assertIn("low", listed["FooTest#a"])

    def test_a_helper_that_changes_lists_every_class_that_uses_it_and_all_of_their_tests(self):
        files = {CORE + "Fake.kt": helper("Fake", "    fun make() = 1\n"),
                 CORE + "AUsesTest.kt": source("AUsesTest", "    @Test fun a() { Fake.make() }\n    @Test fun b() { other() }\n"),
                 CORE + "BTest.kt": source("BTest", "    @Test fun c() { other() }\n")}
        after = {CORE + "Fake.kt": helper("Fake", "    fun make() = 2\n")}
        listed = self.listed(files, after)
        self.assertEqual({"AUsesTest#a", "AUsesTest#b"}, set(listed))
        self.assertEqual("uses the changed Fake", listed["AUsesTest#b"])

    def test_a_helper_that_uses_a_changed_helper_lists_the_classes_that_use_it(self):
        files = {CORE + "Fake.kt": helper("Fake", "    fun make() = 1\n"), CORE + "Wrapper.kt": helper("Wrapper", "    fun wrap() = Fake.make()\n"),
                 CORE + "AUsesTest.kt": source("AUsesTest", "    @Test fun a() { Wrapper.wrap() }\n"),
                 CORE + "BTest.kt": source("BTest", "    @Test fun c() { other() }\n")}
        self.assertEqual({"AUsesTest#a"}, set(self.listed(files, {CORE + "Fake.kt": helper("Fake", "    fun make() = 2\n")})))

    def test_a_top_level_function_that_changes_counts_and_a_private_one_counts_in_its_file_only(self):
        shared = "package io.github.yyan115.opentune.core\n\nfun build() = 1\n"
        private = "package io.github.yyan115.opentune.core\n\nprivate fun build() = 1\n"
        files = {CORE + "Build.kt": shared, CORE + "ATest.kt": source("ATest", "    @Test fun a() { build() }\n"),
                 CORE + "BTest.kt": source("BTest", "    @Test fun b() { build() }\n")}
        self.assertEqual({"ATest#a", "BTest#b"}, set(self.listed(files, {CORE + "Build.kt": shared.replace("= 1", "= 2")})))
        files = {CORE + "ATest.kt": source("ATest", "    @Test fun a() { build() }\n") + private.split("\n\n", 1)[1],
                 CORE + "BTest.kt": source("BTest", "    @Test fun b() { build() }\n") + private.split("\n\n", 1)[1]}
        after = {CORE + "ATest.kt": files[CORE + "ATest.kt"].replace("= 1", "= 2")}
        self.assertEqual({"ATest#a"}, set(self.listed(files, after)))

    def test_a_change_of_a_helper_of_the_app_does_not_list_a_class_of_the_core_module(self):
        files = {APP + "Fake.kt": helper("Fake", "    fun make() = 1\n").replace("opentune.core", "opentune"),
                 APP + "AppTest.kt": source("AppTest", "    @Test fun a() { Fake.make() }\n", package="io.github.yyan115.opentune"),
                 CORE + "CoreTest.kt": source("CoreTest", "    @Test fun b() { Fake.make() }\n")}
        found = self.found(files, {APP + "Fake.kt": files[APP + "Fake.kt"].replace("= 1", "= 2")})
        self.assertEqual({"io.github.yyan115.opentune.AppTest#a": "uses the changed Fake"}, found.listed["app"])
        self.assertEqual({}, found.listed["core"])

    def test_a_parameterized_test_is_listed_once_and_a_change_of_its_parameters_lists_every_test(self):
        body = ("    companion object {\n        @JvmStatic @Parameterized.Parameters fun sizes() = listOf(1, 2)\n    }\n    @Test fun a() { check(size) }\n"
                "    @Test fun b() { check(0) }\n")
        header = "@RunWith(Parameterized::class)\n"
        before = {CORE + "SizeTest.kt": source("SizeTest", body, header)}
        changed = {CORE + "SizeTest.kt": source("SizeTest", body.replace("check(size)", "check(size + 1)"), header)}
        self.assertEqual({"SizeTest#a": "changed test"}, self.listed(before, changed))
        parameters = {CORE + "SizeTest.kt": source("SizeTest", body.replace("listOf(1, 2)", "listOf(1, 2, 3)"), header)}
        self.assertEqual({"SizeTest#a", "SizeTest#b"}, set(self.listed(before, parameters)))

    def test_a_test_of_a_base_class_that_changes_is_listed_in_each_class_that_extends_it(self):
        base = "package io.github.yyan115.opentune.core\n\nabstract class BaseTest {\n    @Test fun shared() { one() }\n}\n"
        files = {CORE + "BaseTest.kt": base, CORE + "ATest.kt": source("ATest", "    @Test fun own() { x() }\n").replace("class ATest", "class ATest : BaseTest()"),
                 CORE + "BTest.kt": source("BTest", "    @Test fun other() { y() }\n").replace("class BTest", "class BTest : BaseTest()")}
        listed = self.listed(files, {CORE + "BaseTest.kt": base.replace("one()", "two()")})
        self.assertEqual({"ATest#shared": "changed test", "BTest#shared": "changed test"}, listed)

    def test_a_new_class_that_extends_a_base_class_lists_the_tests_that_it_inherits(self):
        base = "package io.github.yyan115.opentune.core\n\nabstract class BaseTest {\n    @Test fun shared() { one() }\n}\n"
        new = source("NewTest", "    @Test fun own() { x() }\n").replace("class NewTest", "class NewTest : BaseTest()")
        self.assertEqual({"NewTest#own": "new test", "NewTest#shared": "new test"}, self.listed({CORE + "BaseTest.kt": base}, {CORE + "NewTest.kt": new}))

    def test_a_test_with_the_annotation_ignore_is_not_listed(self):
        before = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n")}
        after = {CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n    @Ignore @Test fun b() { two() }\n")}
        self.assertEqual({}, self.listed(before, after))

    def test_a_class_that_extends_a_base_with_robolectric_counts_as_heavy_and_another_does_not(self):
        base = "package io.github.yyan115.opentune\n\n@RunWith(RobolectricTestRunner::class)\nabstract class PlayerBase {\n    fun play() { one() }\n}\n"
        files = {APP + "PlayerBase.kt": base, APP + "PlayerTest.kt": source("PlayerTest", "    @Test fun a() { play() }\n", package="io.github.yyan115.opentune")
                 .replace("class PlayerTest", "class PlayerTest : PlayerBase()"),
                 APP + "PlainTest.kt": source("PlainTest", "    @Test fun b() { two() }\n", package="io.github.yyan115.opentune")}
        found = self.found(files, {APP + "PlayerTest.kt": files[APP + "PlayerTest.kt"].replace("play()", "play(); more()"),
                                   APP + "PlainTest.kt": files[APP + "PlainTest.kt"].replace("two()", "three()")})
        self.assertEqual({"io.github.yyan115.opentune.PlayerTest#a"}, found.heavy)
        self.assertEqual({"io.github.yyan115.opentune.PlayerTest#a", "io.github.yyan115.opentune.PlainTest#b"}, set(found.listed["app"]))

    def test_a_check_of_the_threads_is_named_and_does_not_run_in_the_process_of_the_repeated_tests(self):
        package = "io.github.yyan115.opentune.threads"
        found = self.found({}, {APP + "threads/LogThreadsTest.kt": source("LogThreadsTest", "    @Test fun stress() { one() }\n", package=package)})
        self.assertEqual({}, found.listed["app"])
        self.assertEqual([f"{package}.LogThreadsTest#stress"], found.threads)
        plan = changed_tests.plan(found, 0)
        self.assertEqual(0, plan["unit"]["count"])
        text = changed_tests.report(found, plan)
        self.assertIn("No other test was added or changed", text)
        self.assertIn(f"Checks of the threads, which the job Thread checks runs:\n- {package}.LogThreadsTest#stress", text)
        self.assertTrue((ROOT / APP / "threads").is_dir())

    def test_a_picture_test_is_named_and_not_repeated(self):
        package = changed_tests.PICTURE_TESTS[:-1]
        text = source("SmallScreenPicturesTest", "    @Test fun drawn() { one() }\n", package=package)
        found = self.found({}, {APP + "pictures/SmallScreenPicturesTest.kt": text})
        self.assertEqual(({}, [f"{package}.SmallScreenPicturesTest#drawn"]), (found.listed["app"], found.pictures))
        report = changed_tests.report(found, changed_tests.plan(found, 0))
        self.assertIn("No other test was added or changed", report)
        self.assertIn(f"Picture tests, which the job Picture tests runs:\n- {package}.SmallScreenPicturesTest#drawn", report)
        self.assertTrue((ROOT / APP / "pictures").is_dir())

    def test_the_test_of_every_screen_is_repeated_on_a_screen_of_the_nightly_run(self):
        name = next(iter(changed_tests.SHARED_DEVICE_TESTS))
        class_name, method = name.split("#")
        text = source(class_name.rsplit(".", 1)[1], f"    @Test fun {method}() {{ one() }}\n", package=class_name.rsplit(".", 1)[0])
        found = self.found({}, {DEVICE + "ScreenMatrixTest.kt": text})
        self.assertEqual({name: "new test"}, found.listed["device"])
        device = changed_tests.plan(found, 2)["device"]
        self.assertEqual((1, 10, changed_tests.SCREENS[2]), (device["count"], device["runs"], device["screen"]))
        self.assertEqual(changed_tests.SHARED_DEVICE_TESTS[name], len(device["parts"]))

    def test_a_test_of_junit_3_in_the_lint_rules_is_listed_by_its_name(self):
        text = "package io.github.yyan115.opentune.lint\n\nclass RulesTest : LintDetectorTest() {\n    fun testOne() { a() }\n    fun other() { b() }\n}\n"
        found = self.found({LINT + "RulesTest.kt": text}, {LINT + "RulesTest.kt": text.replace("a()", "c()").replace("b()", "d()")})
        self.assertEqual({"io.github.yyan115.opentune.lint.RulesTest#testOne": "changed test"}, found.listed["lint-rules"])

    def test_a_test_of_the_folder_that_both_the_core_module_and_the_device_tests_use_is_listed_in_both(self):
        before = {BROKEN + "BrokenTest.kt": source("BrokenTest", "    @Test fun a() { one() }\n")}
        after = {BROKEN + "BrokenTest.kt": source("BrokenTest", "    @Test fun a() { two() }\n")}
        found = self.found(before, after)
        self.assertEqual({f"{PREFIX}BrokenTest#a": "changed test"}, found.listed["core"])
        self.assertEqual({f"{PREFIX}BrokenTest#a": "changed test"}, found.listed["device"])
        self.assertEqual({}, found.listed["app"])

    def test_a_device_test_comes_with_the_android_versions_that_run_it(self):
        usb = source("UsbTest", "    @Test fun a() { one() }\n    @SdkSuppress(maxSdkVersion = 30) @Test fun b() { two() }\n", "@SdkSuppress(minSdkVersion = 34)\n")
        names = source("NameTest", "    @Test fun c() { one() }\n", "@SdkSuppress(\n    minSdkVersion = Build.VERSION_CODES.TIRAMISU,\n    maxSdkVersion = 35\n)\n")
        plain = source("PlainTest", "    @Test fun d() { one() }\n")
        found = self.found({"README.md": "text"}, {DEVICE + "UsbTest.kt": usb, DEVICE + "NameTest.kt": names, DEVICE + "PlainTest.kt": plain})
        self.assertEqual(4, len(found.listed["device"]))
        # The runner reads the annotation of the class only for a test that has none.
        self.assertEqual({"UsbTest#a": (34, 999), "UsbTest#b": (0, 30), "NameTest#c": (33, 35)},
                         {name.removeprefix(PREFIX): versions for name, versions in found.versions.items()})

    def test_a_limit_of_the_android_versions_that_cannot_be_read_fails_the_script(self):
        for limit in ("minSdkVersion = FIRST_VERSION", "excludedSdks = [30]", "codeName = \"T\""):
            with self.subTest(limit), self.assertRaises(SystemExit) as raised:
                self.found({"README.md": "text"}, {DEVICE + "ATest.kt": source("ATest", "    @Test fun a() { one() }\n", f"@SdkSuppress({limit})\n")})
            self.assertIn("of ATest cannot be read", str(raised.exception))

    def test_a_file_of_test_data_lists_the_classes_that_name_it_and_the_data_that_no_class_names_is_reported(self):
        files = {CORE + "FooTest.kt": source("FooTest", '    @Test fun a() { read("fixtures/album.json") }\n'),
                 CORE + "BarTest.kt": source("BarTest", "    @Test fun b() { one() }\n"),
                 "core/src/test/resources/fixtures/album.json": "{}", "core/src/test/resources/robolectric.properties": "sdk=1"}
        found = self.found(files, {"core/src/test/resources/fixtures/album.json": '{"a": 1}', "core/src/test/resources/robolectric.properties": "sdk=2"})
        self.assertEqual({f"{PREFIX}FooTest#a": "names the changed file album.json"}, found.listed["core"])
        self.assertEqual(["core/src/test/resources/robolectric.properties"], found.unmapped)

    def test_a_file_that_the_reader_cannot_place_fails_the_script_with_a_message(self):
        repository = Repository(self)
        base = repository.commit({CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n")})
        head = repository.commit({CORE + "FooTest.kt": source("FooTest", "    class Inner {\n        @Test fun b() { two() }\n    }\n")})
        done = subprocess.run([sys.executable, str(FOLDER / "changed_tests.py"), base, head], cwd=repository.folder, capture_output=True, text=True)
        self.assertEqual(1, done.returncode)
        self.assertIn("::error::", done.stdout)
        self.assertIn("FooTest.kt has 1 @Test annotations", done.stdout)

    def test_the_script_says_so_when_no_test_changed_and_writes_the_counts(self):
        repository = Repository(self)
        base = repository.commit({CORE + "FooTest.kt": source("FooTest", "    @Test fun a() { one() }\n")})
        head = repository.commit({"README.md": "text"})
        folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, folder, True)
        environment = {**ENVIRONMENT, "GITHUB_OUTPUT": str(folder / "output"), "GITHUB_STEP_SUMMARY": str(folder / "summary")}
        done = subprocess.run([sys.executable, str(FOLDER / "changed_tests.py"), base, head, "--number", "5"], cwd=repository.folder, env=environment,
                              capture_output=True, text=True)
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn("No test was added or changed", done.stdout)
        output = dict(line.split("=", 1) for line in (folder / "output").read_text().splitlines())
        self.assertEqual({"unit_count": "0", "device_count": "0", "unit_parts": "[]", "device_parts": "[]", "api": "34", "screen": "720x1280@320"},
                         {key: output[key] for key in ("unit_count", "device_count", "unit_parts", "device_parts", "api", "screen")})
        self.assertIn("No test was added or changed", (folder / "summary").read_text())


class Plan(unittest.TestCase):
    def found(self, **listed: dict[str, str]) -> changed_tests.Found:
        return changed_tests.Found({"core": {}, "app": {}, "lint-rules": {}, "device": {}, **listed}, [], [], [])

    def test_the_unit_tests_are_in_parts_of_nearly_the_same_time_and_a_test_carries_its_module(self):
        core = {f"io.github.A#t{number:02d}": "new test" for number in range(31)}
        lint = {"io.github.L#one": "new test", "io.github.L#two": "new test"}
        found = self.found(core=core, app={"io.github.B#u": "new test"}, **{"lint-rules": lint})
        plan = changed_tests.plan(found, 3, "36", "1080x2400@420")
        parts = plan["unit"]["parts"]
        # A test of the rules of Lint takes 100 seconds in 50 runs, so two of them are more than a part of 150 seconds holds.
        self.assertEqual((34, 50, 2), (plan["unit"]["count"], plan["unit"]["runs"], len(parts)))
        self.assertEqual("app:io.github.B#u", parts[0][0])
        self.assertEqual(["lint-rules:io.github.L#two"], parts[1])
        device = plan["device"]
        self.assertEqual((0, 10, "36", "1080x2400@420"), (device["count"], device["runs"], device["api"], device["screen"]))

    def test_a_test_with_robolectric_counts_for_thirty_plain_ones(self):
        plain = {f"io.github.A#t{number:02d}": "new test" for number in range(100)}
        self.assertEqual(1, len(changed_tests.plan(self.found(core=plain), 0)["unit"]["parts"]))
        heavy = changed_tests.Found({"core": {}, "app": {f"io.github.R#t{number}": "new test" for number in range(11)}, "lint-rules": {}, "device": {}},
                                    [], [], [], {f"io.github.R#t{number}" for number in range(11)})
        self.assertEqual(3, len(changed_tests.plan(heavy, 0)["unit"]["parts"]))

    def test_a_test_that_is_slower_than_its_kind_counts_with_its_own_time(self):
        for name, seconds in changed_tests.SLOW_TESTS.items():
            class_name, method = name.split("#")
            module = "core" if class_name.startswith("io.github.yyan115.opentune.core.") else "app"
            path = ROOT / module / "src/test/kotlin" / f"{class_name.replace('.', '/')}.kt"
            text = path.read_text(encoding="utf-8")
            self.assertIn(f"fun {method}(", text)
            kind = "robolectric" if "Robolectric" in text else "plain"
            self.assertGreater(seconds, changed_tests.UNIT_SECONDS[kind], name)
            # Quick tests fill the rest of the part. With one more there is a second part.
            for quick, parts in ((changed_tests.UNIT_SECONDS_PER_PART - seconds, 1), (changed_tests.UNIT_SECONDS_PER_PART - seconds + 1, 2)):
                others = {f"io.github.A#t{number}": "new test" for number in range(quick)}
                plan = changed_tests.plan(self.found(**{module: {name: "new test", **others}}), 0)
                self.assertEqual(parts, len(plan["unit"]["parts"]), name)

    def test_each_test_of_the_long_lists_is_a_part_of_its_own(self):
        names = sorted(changed_tests.SLOW_DEVICE_TESTS)
        source = (ROOT / "app/src/androidTest/kotlin/io/github/yyan115/opentune/LongListsTest.kt").read_text(encoding="utf-8")
        self.assertEqual(sorted(re.findall(r"@Test fun (\w+)\(", source)), [name.split("#")[1] for name in names])
        plan = changed_tests.plan(self.found(device={name: "changed test" for name in names}), 0)
        self.assertEqual([[name] for name in names], plan["device"]["parts"])

    def test_a_test_whose_runs_are_longer_than_a_part_is_shared_by_parts_of_its_own(self):
        for name, shares in changed_tests.SHARED_DEVICE_TESTS.items():
            class_name, method = name.split("#")
            source = (ROOT / "app/src/androidTest/kotlin" / f"{class_name.replace('.', '/')}.kt").read_text(encoding="utf-8")
            self.assertIn(f"fun {method}(", source)
            self.assertIn("Parameterized::class", source, "Only the parameters of a test can be shared")
            plan = changed_tests.plan(self.found(device={"io.A#a": "new test", name: "changed test", "io.z.Z#z": "new test"}), 0)
            self.assertEqual([["io.A#a", "io.z.Z#z"], *([f"{name}@{share}of{shares}"] for share in range(1, shares + 1))], plan["device"]["parts"])
            self.assertEqual(3, plan["device"]["count"])
            limited = changed_tests.Found({"core": {}, "app": {}, "lint-rules": {}, "device": {name: "new test"}}, [], [], [], versions={name: (34, 999)})
            self.assertEqual("34", changed_tests.plan(limited, 0)["device"]["api"])

    def test_a_test_that_two_groups_list_counts_once_in_each_kind(self):
        plan = changed_tests.plan(self.found(core={"io.A#t": "new test"}, device={"io.A#t": "new test"}), 0)
        self.assertEqual((1, 1), (plan["unit"]["count"], plan["device"]["count"]))
        self.assertEqual([["core:io.A#t"]], plan["unit"]["parts"])
        self.assertEqual([["io.A#t"]], plan["device"]["parts"])

    def test_the_output_gives_the_parts_as_numbers_and_the_tests_of_each_part(self):
        plan = changed_tests.plan(self.found(device={f"io.A#t{number:02d}": "new test" for number in range(9)}), 1)
        output = changed_tests.outputs(plan)
        self.assertEqual("[1, 2]", output["device_parts"])
        self.assertEqual({"1": "io.A#t00 io.A#t01 io.A#t02 io.A#t03", "2": "io.A#t04 io.A#t05 io.A#t06 io.A#t07 io.A#t08"}, json.loads(output["device_tests"]))
        self.assertEqual(("0", "[]", "{}"), (output["unit_count"], output["unit_parts"], output["unit_tests"]))
        self.assertTrue(all("\n" not in value for value in output.values()))

    def test_a_list_that_needs_more_parts_than_a_check_may_start_fails_with_a_message(self):
        tests = {f"io.A#t{number:03d}": "new test" for number in range(changed_tests.DEVICE_TESTS_PER_PART * changed_tests.MAX_PARTS + 1)}
        with self.assertRaises(SystemExit) as raised:
            changed_tests.plan(self.found(device=tests), 0)
        self.assertIn("The change has to be split", str(raised.exception))

    def test_a_name_that_a_shell_could_read_as_more_than_a_name_is_refused(self):
        with self.assertRaises(SystemExit):
            changed_tests.plan(self.found(core={"io.A#t; rm -rf x": "new test"}), 0)

    def test_the_android_version_changes_with_the_number_and_every_version_comes_in_a_row(self):
        versions = [changed_tests.version_for(number) for number in range(18)]
        self.assertEqual(changed_tests.VERSIONS, versions[:9])
        self.assertEqual(versions[:9], versions[9:])

    def test_the_next_version_that_runs_every_listed_test_takes_the_turn_of_one_that_does_not(self):
        found = self.found(device={"io.A#plain": "new test", "io.A#usb": "new test"})
        found.versions = {"io.A#usb": (34, 999), "io.B#other": (0, 29)}
        versions = [changed_tests.plan(found, number)["device"]["api"] for number in range(9)]
        self.assertEqual(["34", "34", "34", "34", "34", "34", "35", "36", "37.0"], versions)
        found.versions["io.A#usb"] = (0, 30)
        self.assertEqual(["29", "30", "29"], [changed_tests.plan(found, number)["device"]["api"] for number in (0, 1, 2)])

    def test_tests_that_no_version_runs_together_fail_the_script(self):
        found = self.found(device={"io.A#old": "new test", "io.A#usb": "new test"})
        found.versions = {"io.A#old": (0, 30), "io.A#usb": (34, 999)}
        with self.assertRaises(SystemExit) as raised:
            changed_tests.plan(found, 0)
        self.assertIn("No Android version runs every device test", str(raised.exception))

    def test_a_version_that_a_run_by_hand_names_has_to_run_every_listed_test(self):
        found = self.found(device={"io.A#plain": "new test", "io.A#usb": "new test"})
        found.versions = {"io.A#usb": (34, 999)}
        self.assertEqual("36", changed_tests.plan(found, 0, "36")["device"]["api"])
        with self.assertRaises(SystemExit) as raised:
            changed_tests.plan(found, 0, "33")
        self.assertIn("Android 33 does not run io.A#usb", str(raised.exception))

    def test_the_versions_and_the_screens_are_those_of_the_nightly_run_and_every_pair_comes_in_a_row(self):
        nightly = yaml.safe_load((ROOT / ".github/workflows/nightly.yml").read_text(encoding="utf-8"))["jobs"]["device"]["strategy"]["matrix"]
        self.assertEqual([str(version) for version in nightly["api"]], changed_tests.VERSIONS)
        self.assertEqual([f"{screen['size']}@{screen['density']}" for screen in nightly["screen"]], changed_tests.SCREENS)
        rows = len(changed_tests.VERSIONS) * len(changed_tests.SCREENS)
        self.assertEqual(rows, len({(changed_tests.version_for(number), changed_tests.screen_for(number)) for number in range(rows)}))


class Groups(unittest.TestCase):
    def test_every_folder_of_test_code_is_in_a_group(self):
        # A folder that holds tests and is in no group would leave its tests out of the many runs.
        known = {folder for group in changed_tests.GROUPS for folder in group.sources}
        found = set()
        for module in ("core", "app", "lint-rules"):
            for path in (ROOT / module / "src").glob("*/kotlin"):
                # The code of the app is no test, and the fuzz tests read their saved inputs once.
                if path.parent.name not in ("main", "debug", "preview", "fuzz"):
                    found.add(path.relative_to(ROOT).as_posix())
        self.assertEqual(set(), found - known)
        self.assertEqual(set(), known - found)

    def test_the_groups_follow_the_source_sets_of_the_build(self):
        build = {name: (ROOT / name / "build.gradle.kts").read_text(encoding="utf-8") for name in ("core", "app", "lint-rules")}
        for folder in ("core/src/brokenInput/kotlin", "core/src/sourceText/kotlin", "core/src/networkFaults/kotlin", "app/src/sharedTest/kotlin"):
            self.assertTrue(any(folder.split("/", 1)[1] in text.replace("../core/", "") for text in build.values()), folder)


if __name__ == "__main__":
    unittest.main()
