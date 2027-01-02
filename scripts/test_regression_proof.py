import os
import pathlib
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import unittest

import yaml

FOLDER = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(FOLDER))
import regression_tests  # noqa: E402

ENVIRONMENT = {
    "PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": "/nonexistent", "GIT_CONFIG_GLOBAL": "/dev/null", "GIT_CONFIG_SYSTEM": "/dev/null",
    "GIT_AUTHOR_NAME": "Test", "GIT_AUTHOR_EMAIL": "test@example.org", "GIT_COMMITTER_NAME": "Test", "GIT_COMMITTER_EMAIL": "test@example.org",
}
CHANGELOG = """# Changelog

## [Unreleased]

### Fixed

- Old line in unreleased

## [0.8.5] - 2026-12-20

### Fixed

- Released fix
"""
NEW_LINE = "- New fix line\n"
# Stands in for scripts/gradle_with_retry.sh. It records the arguments and the files of the main code that the run sees, and its result follows
# the end of the name of the test: Fails is a failed test, Compile a compile error, Broken a build that failed, Slow a run that takes a while.
# A test file that needs new code, NeedsNewCode.kt, stops the tests of its module with a compile error, whatever the name of the test.
GRADLE = """#!/usr/bin/env bash
echo "ARGS $*" >> "$STANDIN_LOG"
echo "FILES $(find app/src/main core/src/main -type f | sort | tr '\\n' ' ')" >> "$STANDIN_LOG"
echo "CHANGED $(cat app/src/main/kotlin/Changed.kt)" >> "$STANDIN_LOG"
echo "TESTS $(find app/src/test core/src/test -type f | sort | tr '\\n' ' ')" >> "$STANDIN_LOG"
module=app
[[ "$*" == *:core:test* ]] && module=core
if [ -f "$module/src/test/kotlin/NeedsNewCode.kt" ]; then echo "e: file:///x/NeedsNewCode.kt: unresolved reference"; exit 1; fi
case "${@: -1}" in
  *Fails) echo "There were failing tests"; exit 1;;
  *Compile) echo "e: file:///x/Test.kt: unresolved reference"; exit 1;;
  *Broken) echo "Daemon disappeared"; exit 1;;
  *Slow) touch "$STANDIN_STARTED"; sleep 2; exit 1;;
esac
exit 0
"""


def test_class(name: str, *tests: tuple[str, str]) -> str:
    body = "".join(f"    // Fixes: {line}\n    @Test fun {method}() {{}}\n\n" for line, method in tests)
    return f"package x\n\nclass {name} {{\n{body}}}\n"


class RegressionProof(unittest.TestCase):
    """The script runs in real git repositories that each test makes in a temporary folder, with a stand-in for Gradle."""

    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        self.outside = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.outside, True)
        self.log = self.outside / "gradle.log"
        self.started = self.outside / "started"
        self.git("init", "-q", "-b", "main")
        for name in ("regression_proof.sh", "regression_tests.py"):
            shutil.copy2(FOLDER / name, self.write_to("scripts", name))
        self.write("scripts/gradle_with_retry.sh", GRADLE, mode=0o755)
        self.write("CHANGELOG.md", CHANGELOG)
        self.write("app/src/main/kotlin/Base.kt", "base\n")
        self.write("app/src/main/kotlin/Changed.kt", "base version\n")
        self.write("app/src/main/kotlin/BaseOnly.kt", "removed at the head\n")
        self.write("core/src/main/kotlin/Core.kt", "core\n")
        self.write("app/src/test/kotlin/OldTest.kt", test_class("OldTest", ("Released fix", "oldPasses")))
        self.write("app/src/test/kotlin/UnreleasedTest.kt", test_class("UnreleasedTest", ("Old line in unreleased", "unreleasedPasses")))
        self.commit("base")
        self.git("checkout", "-q", "-b", "feature")

    def write_to(self, *parts: str) -> pathlib.Path:
        path = self.folder.joinpath(*parts)
        path.parent.mkdir(parents=True, exist_ok=True)
        return path

    def write(self, name: str, content: str, mode: int | None = None) -> None:
        path = self.write_to(*name.split("/"))
        path.write_text(content, encoding="utf-8")
        if mode:
            path.chmod(mode)

    def git(self, *arguments: str) -> str:
        done = subprocess.run(["git", *arguments], cwd=self.folder, env=ENVIRONMENT, capture_output=True, text=True)
        self.assertEqual(0, done.returncode, done.stderr)
        return done.stdout

    def commit(self, message: str = "change") -> None:
        self.git("add", "-A")
        self.git("commit", "-q", "-m", message)

    def new_fix(self) -> None:
        """The changelog of the head lists a new fix."""
        self.write("CHANGELOG.md", CHANGELOG.replace("- Old line in unreleased\n", "- Old line in unreleased\n" + NEW_LINE))

    def run_script(self, wait: bool = True):
        environment = {**ENVIRONMENT, "STANDIN_LOG": str(self.log), "STANDIN_STARTED": str(self.started)}
        command = [str(self.folder / "scripts" / "regression_proof.sh"), "main"]
        if wait:
            return subprocess.run(command, cwd=self.folder, env=environment, capture_output=True, text=True)
        return subprocess.Popen(command, cwd=self.folder, env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)

    def calls(self) -> list[str]:
        return [line for line in self.log.read_text().splitlines() if line.startswith("ARGS")] if self.log.exists() else []

    def assert_head_is_back(self) -> None:
        self.assertEqual("", self.git("status", "--porcelain"))
        self.assertEqual("", self.git("diff", "--cached"))

    # The proof of a new fix

    def test_a_new_fault_of_the_list_is_proved(self):
        self.write("scripts/fixed_faults.txt", "## [Unreleased]\n\nNew fix line\n")
        self.write("app/src/test/kotlin/NewFixTest.kt", test_class("NewFixTest", ("New fix line", "brokenOnMainFails")))
        self.commit()
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("NewFixTest.brokenOnMainFails fails on the code of main, as the proof of a fix must", done.stdout)
        self.assert_head_is_back()

    def test_a_fault_that_moves_from_the_changelog_into_the_list_is_not_new(self):
        self.write("scripts/fixed_faults.txt", "## [Unreleased]\n\nOld line in unreleased\n")
        self.write("app/src/test/kotlin/UnreleasedTest.kt", test_class("UnreleasedTest", ("Old line in unreleased", "unreleasedPasses")) + "\n")
        self.commit()
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("UnreleasedTest.unreleasedPasses belongs to a fix that is already in the base", done.stdout)
        self.assertEqual([], self.calls())

    def test_a_new_fix_whose_test_fails_on_the_base_passes_the_proof(self):
        self.new_fix()
        self.write("app/src/test/kotlin/NewFixTest.kt", test_class("NewFixTest", ("New fix line", "brokenOnMainFails")))
        self.commit()
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("NewFixTest.brokenOnMainFails fails on the code of main, as the proof of a fix must", done.stdout)
        self.assertEqual(["ARGS --no-daemon :app:testDebugUnitTest -x :core:fuzzRegression --tests *.NewFixTest.brokenOnMainFails"], self.calls())
        self.assert_head_is_back()

    def test_the_proof_of_a_fix_in_a_check_of_the_threads_runs_the_task_of_these_checks(self):
        self.new_fix()
        self.write("app/src/test/kotlin/threads/NewFixTest.kt", test_class("NewFixTest", ("New fix line", "brokenOnMainFails")))
        self.commit()
        self.assertEqual(0, self.run_script().returncode)
        self.assertEqual(["ARGS --no-daemon :app:threadChecks -x :core:fuzzRegression --tests *.NewFixTest.brokenOnMainFails"], self.calls())

    def test_a_new_fix_whose_test_passes_on_the_base_fails_the_proof(self):
        self.new_fix()
        self.write("app/src/test/kotlin/NewFixTest.kt", test_class("NewFixTest", ("New fix line", "worksOnMainPasses")))
        self.commit()
        done = self.run_script()
        self.assertEqual(1, done.returncode, done.stdout)
        self.assertIn("::error file=app/src/test/kotlin/NewFixTest.kt::NewFixTest.worksOnMainPasses passes on the code of main, so it does not prove its fix",
                      done.stdout)
        self.assert_head_is_back()

    def test_a_test_that_does_not_compile_on_the_base_is_read_as_a_fix_that_adds_what_it_tests(self):
        self.new_fix()
        self.write("app/src/test/kotlin/NewFixTest.kt", test_class("NewFixTest", ("New fix line", "needsNewCodeCompile")))
        self.commit()
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("::warning file=app/src/test/kotlin/NewFixTest.kt::NewFixTest.needsNewCodeCompile does not compile against the code of main: "
                      "the fix adds what it tests", done.stdout)

    def test_a_marked_test_runs_with_the_tests_of_the_base_when_another_test_of_the_head_needs_new_code(self):
        self.new_fix()
        self.write("app/src/test/kotlin/NeedsNewCode.kt", "class NeedsNewCode\n")
        self.write("app/src/test/kotlin/OldTest.kt", "class OldTest // of the head\n")
        self.write("app/src/test/resources/answer.json", "{}\n")
        self.write("app/src/test/kotlin/NewFixTest.kt", test_class("NewFixTest", ("New fix line", "firstFails"), ("New fix line", "secondPasses")))
        self.write("core/src/test/kotlin/CoreFixTest.kt", test_class("CoreFixTest", ("New fix line", "coreFails")))
        self.commit()
        done = self.run_script()
        # The compile error of the other file is no proof: the test that passes on the code of main is found.
        self.assertEqual(1, done.returncode, done.stdout)
        self.assertIn("NewFixTest.firstFails fails on the code of main, as the proof of a fix must", done.stdout)
        self.assertIn("NewFixTest.secondPasses passes on the code of main, so it does not prove its fix", done.stdout)
        self.assertIn("CoreFixTest.coreFails fails on the code of main, as the proof of a fix must", done.stdout)
        # Only the first test of the module meets the tests of the head, and the other module keeps them.
        self.assertEqual(["firstFails", "firstFails", "secondPasses", "coreFails"], [call.rsplit(".", 1)[-1] for call in self.calls()])
        tests = [line for line in self.log.read_text().splitlines() if line.startswith("TESTS")]
        self.assertIn("NeedsNewCode.kt", tests[0])
        self.assertEqual("TESTS app/src/test/kotlin/NewFixTest.kt app/src/test/kotlin/OldTest.kt app/src/test/kotlin/UnreleasedTest.kt "
                         "app/src/test/resources/answer.json ", tests[1])
        self.assertIn("NeedsNewCode.kt", tests[3])
        self.assertEqual("class OldTest // of the head\n", (self.folder / "app/src/test/kotlin/OldTest.kt").read_text())
        self.assert_head_is_back()

    def test_a_build_that_failed_proves_nothing_and_fails(self):
        self.new_fix()
        self.write("app/src/test/kotlin/NewFixTest.kt", test_class("NewFixTest", ("New fix line", "buildBroken")))
        self.commit()
        done = self.run_script()
        self.assertEqual(1, done.returncode, done.stdout)
        self.assertIn("::error file=app/src/test/kotlin/NewFixTest.kt::NewFixTest.buildBroken could not run on the code of main", done.stdout)
        self.assertIn("Daemon disappeared", done.stdout)

    def test_every_marked_test_of_a_new_fix_is_run_by_its_name_and_a_test_of_the_core_module_runs_in_the_core_task(self):
        self.new_fix()
        self.write("app/src/test/kotlin/NewFixTest.kt", test_class("NewFixTest", ("New fix line", "firstFails"), ("New fix line", "secondFails")))
        self.write("core/src/test/kotlin/CoreFixTest.kt", test_class("CoreFixTest", ("New fix line", "coreFails")))
        self.commit()
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertEqual(["ARGS --no-daemon :app:testDebugUnitTest -x :core:fuzzRegression --tests *.NewFixTest.firstFails",
                          "ARGS --no-daemon :app:testDebugUnitTest -x :core:fuzzRegression --tests *.NewFixTest.secondFails",
                          "ARGS --no-daemon :core:test -x :core:fuzzRegression --tests *.CoreFixTest.coreFails"], self.calls())

    def test_the_test_of_the_kind_of_a_new_fix_must_fail_on_the_base_as_well(self):
        self.new_fix()
        for method, code in (("everyCaseFails", 0), ("everyCasePasses", 1)):
            text = test_class("NewRulesTest", ("New fix line", method)).replace("// Fixes: ", "// Fixes the kind (rule): ")
            self.write("core/src/test/kotlin/NewRulesTest.kt", text)
            self.commit()
            done = self.run_script()
            self.assertEqual(code, done.returncode, done.stdout)
            self.assertEqual(f"ARGS --no-daemon :core:test -x :core:fuzzRegression --tests *.NewRulesTest.{method}", self.calls()[-1])

    def test_a_marked_test_that_runs_on_a_device_as_well_is_not_proved_on_the_build_machine(self):
        self.new_fix()
        self.write("core/src/brokenInput/kotlin/BrokenTest.kt", test_class("BrokenTest", ("New fix line", "worksOnTheBuildMachinePasses")))
        self.write("app/src/androidTest/kotlin/DeviceTest.kt", test_class("DeviceTest", ("New fix line", "onlyOnADeviceFails")))
        self.commit()
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("No unit test of this change proves a fix.", done.stdout)
        self.assertEqual([], self.calls())

    def test_a_test_with_several_markers_is_run_once_and_when_one_of_its_fixes_is_new(self):
        self.new_fix()
        markers = "".join(f"    // Fixes{kind}: {line} fix{end}\n" for line, end in (("Released", ""), ("New", " line")) for kind in ("", " the kind (table)"))
        self.write("app/src/test/kotlin/NewFixTest.kt", f"class NewFixTest {{\n{markers}    @Test fun everyCaseFails() {{}}\n}}\n")
        self.commit()
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertEqual(["ARGS --no-daemon :app:testDebugUnitTest -x :core:fuzzRegression --tests *.NewFixTest.everyCaseFails"], self.calls())
        self.assertNotIn("already in the base", done.stdout)

    # A fix that is in the base already

    def test_an_old_marked_test_in_a_changed_file_is_named_and_not_run(self):
        self.write("app/src/test/kotlin/OldTest.kt", test_class("OldTest", ("Released fix", "oldPasses")) + "// reformatted\n")
        self.commit()
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("OldTest.oldPasses belongs to a fix that is already in the base", done.stdout)
        self.assertEqual([], self.calls())

    def test_a_pull_request_without_a_new_line_of_the_changelog_runs_nothing_and_exits_0(self):
        self.write("app/src/main/kotlin/Changed.kt", "head version\n")
        self.write("app/src/test/kotlin/OldTest.kt", test_class("OldTest", ("Released fix", "oldPasses"), ("Released fix", "otherPasses")))
        self.write("core/src/test/kotlin/CoreTest.kt", "class CoreTest\n")
        self.commit()
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("OldTest.otherPasses belongs to a fix that is already in the base", done.stdout)
        self.assertIn("No unit test of this change proves a fix.", done.stdout)
        self.assertFalse(self.log.exists())
        # Nothing was built, so the main code was never touched.
        self.assert_head_is_back()

    def test_a_marker_whose_line_is_in_unreleased_at_the_base_as_well_is_not_run(self):
        self.write("app/src/test/kotlin/UnreleasedTest.kt", test_class("UnreleasedTest", ("Old line in unreleased", "unreleasedPasses")) + "// edit\n")
        self.commit()
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("UnreleasedTest.unreleasedPasses belongs to a fix that is already in the base", done.stdout)
        self.assertFalse(self.log.exists())

    def test_a_new_fix_and_an_old_fix_in_one_file_are_told_apart(self):
        self.new_fix()
        self.write("app/src/test/kotlin/MixedTest.kt", test_class("MixedTest", ("Released fix", "oldPasses"), ("New fix line", "newFails")))
        self.commit()
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("MixedTest.oldPasses belongs to a fix that is already in the base", done.stdout)
        self.assertIn("MixedTest.newFails fails on the code of main", done.stdout)
        self.assertEqual(["ARGS --no-daemon :app:testDebugUnitTest -x :core:fuzzRegression --tests *.MixedTest.newFails"], self.calls())

    def test_a_new_line_of_the_changelog_that_no_changed_test_names_runs_nothing(self):
        self.new_fix()
        self.commit()
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("No unit test of this change proves a fix.", done.stdout)

    # The code under test

    def test_the_job_prepares_a_build_only_for_a_change_that_has_a_test_to_prove(self):
        job = yaml.safe_load((FOLDER.parent / ".github" / "workflows" / "check.yml").read_text(encoding="utf-8"))["jobs"]["regression"]
        count, *build, prove = job["steps"][1:]
        self.assertEqual({"steps.marked.outputs.tests != '0'"}, {step["if"] for step in build})
        # The proof runs in any case. It says itself that nothing is to be proved, and it would fail without the build that the count left out.
        self.assertEqual(("marked", None, None), (count["id"], count.get("if"), prove.get("if")))
        # The commit and not the name of the base. A pull request in the middle of a stack once had main as that name, and the job ran the fixes of the whole stack.
        self.assertEqual("${{ github.event.pull_request.base.sha }}", count["env"]["BASE"])
        self.assertEqual(count["env"], prove["env"])
        output = self.outside / "output"
        # The commit can be gone from every branch when the pull request below has moved, so the job fetches it.
        self.git("remote", "add", "origin", str(self.folder))

        def counted() -> str:
            output.write_text("")
            done = subprocess.run(["bash", "-e", "-c", count["run"]], cwd=self.folder, env={**ENVIRONMENT, "BASE": "main", "GITHUB_OUTPUT": str(output)}, capture_output=True, text=True)
            self.assertEqual(0, done.returncode, done.stderr)
            return output.read_text()
        self.write("app/src/test/kotlin/OldTest.kt", test_class("OldTest", ("Released fix", "oldPasses"), ("Released fix", "another")))
        self.commit()
        self.assertEqual("tests=0\n", counted())
        self.new_fix()
        self.write("app/src/test/kotlin/NewFixTest.kt", test_class("NewFixTest", ("New fix line", "oneFails"), ("New fix line", "twoFails")))
        self.commit()
        self.assertEqual("tests=2\n", counted())

    def test_the_main_code_is_exactly_the_main_code_of_the_base_during_the_run_and_the_head_after_it(self):
        self.new_fix()
        self.write("app/src/test/kotlin/NewFixTest.kt", test_class("NewFixTest", ("New fix line", "needsNewFileFails")))
        self.write("app/src/main/kotlin/OnlyAtHead.kt", "new at the head\n")
        self.write("core/src/main/kotlin/CoreOnlyAtHead.kt", "new at the head\n")
        self.write("app/src/main/kotlin/Changed.kt", "head version\n")
        (self.folder / "app/src/main/kotlin/BaseOnly.kt").unlink()
        self.commit()
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout)
        seen = self.log.read_text().splitlines()
        self.assertIn("FILES app/src/main/kotlin/Base.kt app/src/main/kotlin/BaseOnly.kt app/src/main/kotlin/Changed.kt core/src/main/kotlin/Core.kt ", seen)
        self.assertIn("CHANGED base version", seen)
        self.assertEqual("head version\n", (self.folder / "app/src/main/kotlin/Changed.kt").read_text())
        self.assertTrue((self.folder / "app/src/main/kotlin/OnlyAtHead.kt").exists())
        self.assertTrue((self.folder / "core/src/main/kotlin/CoreOnlyAtHead.kt").exists())
        self.assertFalse((self.folder / "app/src/main/kotlin/BaseOnly.kt").exists())
        self.assert_head_is_back()

    def test_a_main_file_that_was_renamed_is_only_at_the_base_under_its_old_name_during_the_run(self):
        self.new_fix()
        self.write("app/src/test/kotlin/NewFixTest.kt", test_class("NewFixTest", ("New fix line", "needsRenamedFails")))
        self.git("mv", "app/src/main/kotlin/Base.kt", "app/src/main/kotlin/Renamed.kt")
        self.commit()
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("FILES app/src/main/kotlin/Base.kt app/src/main/kotlin/BaseOnly.kt app/src/main/kotlin/Changed.kt core/src/main/kotlin/Core.kt ",
                      self.log.read_text().splitlines())
        self.assertTrue((self.folder / "app/src/main/kotlin/Renamed.kt").exists())
        self.assertFalse((self.folder / "app/src/main/kotlin/Base.kt").exists())
        self.assert_head_is_back()

    def test_the_head_is_back_after_a_proof_that_failed(self):
        self.new_fix()
        self.write("app/src/test/kotlin/NewFixTest.kt", test_class("NewFixTest", ("New fix line", "worksOnMainPasses")))
        self.write("app/src/main/kotlin/OnlyAtHead.kt", "new at the head\n")
        self.commit()
        self.assertEqual(1, self.run_script().returncode)
        self.assertTrue((self.folder / "app/src/main/kotlin/OnlyAtHead.kt").exists())
        self.assert_head_is_back()

    def test_the_head_is_back_after_the_script_was_interrupted(self):
        for signal_number, code in ((signal.SIGTERM, 143), (signal.SIGINT, 130)):
            with self.subTest(signal_number):
                self.started.unlink(missing_ok=True)
                self.git("checkout", "-q", "-B", "feature", "main")
                self.new_fix()
                self.write("app/src/test/kotlin/NewFixTest.kt", test_class("NewFixTest", ("New fix line", "needsNewFileSlow")))
                self.write("app/src/main/kotlin/OnlyAtHead.kt", "new at the head\n")
                self.write("app/src/main/kotlin/Changed.kt", "head version\n")
                self.commit()
                process = self.run_script(wait=False)
                for _ in range(100):
                    if self.started.exists():
                        break
                    time.sleep(0.1)
                self.assertTrue(self.started.exists(), "The run did not start.")
                # The main code is the code of the base while the run goes on.
                self.assertFalse((self.folder / "app/src/main/kotlin/OnlyAtHead.kt").exists())
                process.send_signal(signal_number)
                process.communicate(timeout=30)
                self.assertEqual(code, process.returncode)
                self.assertTrue((self.folder / "app/src/main/kotlin/OnlyAtHead.kt").exists())
                self.assertEqual("head version\n", (self.folder / "app/src/main/kotlin/Changed.kt").read_text())
                self.assert_head_is_back()


class Choice(unittest.TestCase):
    """The choice of the tests, without a script around it."""

    def markers(self, text: str) -> list[tuple]:
        return [(marker.line, marker.form, marker.method) for marker in regression_tests.markers(text)]

    def test_a_marker_names_the_first_test_within_two_lines_under_it(self):
        text = "// Fixes: One\n@Test fun first() {}\n\n  // Fixes: Two\n  @Ignore\n  @Test fun second() {}\n\n// Fixes: Three\n\n\n@Test fun far() {}\n"
        self.assertEqual([("One", None, "first"), ("Two", None, "second"), ("Three", None, None)], self.markers(text))

    def test_a_marker_of_the_kind_gives_the_form_of_its_test(self):
        for form in regression_tests.FORMS:
            self.assertEqual([("One, two: three", form, "a")], self.markers(f"    // Fixes the kind ({form}): One, two: three\n    @Test fun a() {{}}\n"))
        self.assertEqual([], self.markers("// Fixes the kind (case): One\n@Test fun a() {}\n// Fixes the kind: Two\n@Test fun b() {}\n"))

    def test_several_markers_and_comments_can_stand_above_one_test(self):
        text = "// Fixes: One\n// Fixes the kind (table): One\n// Fixes the kind (table): Two\n// Every size.\n@Test fun a() {}\n"
        self.assertEqual([("One", None, "a"), ("One", "table", "a"), ("Two", "table", "a")], self.markers(text))

    def test_every_form_of_a_test_is_found(self):
        for test in ("@Test fun a() {}", "@Test\nfun a() {}", "@Test(timeout = 5_000) fun a() {}", "@FuzzTest fun a(data: ByteArray?) = b()"):
            self.assertEqual([("One", None, "a")], self.markers(f"// Fixes: One\n{test}\n"), test)
        self.assertEqual([("One", "rule", "testAnError")], self.markers("// Fixes the kind (rule): One\nfun testAnError() {\n"))
        # A class or a helper is no test.
        for other in ("class ATest {", "private fun a() {}", "@TestOnly fun a() {}"):
            self.assertEqual([("One", None, None)], self.markers(f"// Fixes: One\n{other}\n"), other)

    def test_a_mention_of_the_marker_in_a_comment_is_not_a_marker(self):
        self.assertEqual([], regression_tests.markers(" * comment, `// Fixes: <line>`, so that\n@Test fun x() {}\n"))

    def test_unreleased_holds_the_lines_of_all_its_headings_and_nothing_of_the_released_versions(self):
        text = "## [Unreleased]\n\n### Added\n\n- Added line\n\n### Fixed\n\n- Fixed line\n\n## [0.1.0] - 2026-01-01\n\n### Fixed\n\n- Released line\n"
        self.assertEqual({"Added line", "Fixed line"}, regression_tests.unreleased(text))
        self.assertEqual(set(), regression_tests.unreleased("# Changelog\n"))

    def test_the_faults_are_read_by_release_with_the_line_of_the_changelog_after_a_tab(self):
        text = "# Faults\n\n## [Unreleased]\n\nA\nB\tCrashes\n\n## [0.1.0] - 2026-01-01\n\nC\n"
        self.assertEqual({"Unreleased": [("A", ""), ("B", "Crashes")], "0.1.0": [("C", "")]}, regression_tests.faults(text))
        self.assertEqual({}, regression_tests.faults("A\n"))

    def test_the_changelog_of_this_repository_has_an_unreleased_section_that_the_script_reads(self):
        text = (FOLDER.parent / "CHANGELOG.md").read_text(encoding="utf-8")
        self.assertIn("## [Unreleased]", text)
        self.assertIsInstance(regression_tests.unreleased(text), set)


if __name__ == "__main__":
    unittest.main()
