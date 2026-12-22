import contextlib
import io
import pathlib
import shutil
import sys
import tempfile
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
import gradle_calls  # noqa: E402

CALL = "scripts/gradle_with_retry.sh --no-daemon"


class CallsOfTheProject(unittest.TestCase):
    """scripts/update_locked_libraries.sh runs the tasks that scripts/gradle_calls.py reads from the workflows, so that the lists of the locked
    libraries hold every library that a job needs."""

    def test_every_job_that_runs_gradle_is_read(self):
        """A job that sets up Gradle has a call of it, in the workflow itself or in a shared action. A new call in a form that the script cannot
        read makes it raise, which fails this test."""
        found = gradle_calls.calls(ROOT)
        for path in sorted((ROOT / ".github" / "workflows").glob("*.yml")):
            for key, job in yaml.safe_load(path.read_text(encoding="utf-8"))["jobs"].items():
                uses = [str(step.get("uses", "")) for step in job.get("steps") or []]
                if any(use.startswith("gradle/actions/setup-gradle@") for use in uses):
                    actions = {f"{use.removeprefix('./')}/action.yml" for use in uses if use.startswith("./")}
                    self.assertTrue({f".github/workflows/{path.name}", *actions} & set(found), f"{path.name}: {key}")

    def test_the_tasks_of_the_jobs_with_libraries_of_their_own_are_found(self):
        """One task of each job that needs a library which no other job needs: the tests, the pictures, the release app, the preview app, the
        mutation tests, the device tests and the fuzzer."""
        found = {task for tasks in gradle_calls.calls(ROOT).values() for task in tasks}
        wanted = {"detekt", "spotlessCheck", ":app:lintRelease", ":core:test", ":lint-rules:test", ":app:testDebugUnitTest", ":app:koverVerifyDebug",
                  ":app:assembleRelease", ":app:assemblePreview", ":app:pictureTests", ":core:pitest", ":app:assembleDebugAndroidTest",
                  ":core:fuzzAddresses", ":core:fuzzUpdateCheck"}
        self.assertEqual(set(), wanted - found)

    def test_only_a_script_changes_a_version_before_a_build(self):
        """The script that updates the lists runs scripts/kotlin_for_codeql.sh as well. A version that a workflow changed by itself would be missing."""
        for path in sorted((ROOT / ".github").rglob("*.yml")):
            for number, line in gradle_calls.commands(path.read_text(encoding="utf-8")):
                # The path in the trigger of a workflow is an entry of a list and changes nothing.
                if "libs.versions.toml" in line and not line.lstrip().startswith("- "):
                    self.assertIn("hashFiles(", line, f"{path.name}:{number}")


class ReadCalls(unittest.TestCase):
    """The calls of a small project, one for each way to start Gradle."""

    def setUp(self):
        self.root = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root)
        for folder in ("scripts", ".github/workflows", ".github/actions/build"):
            (self.root / folder).mkdir(parents=True)
        self.write("scripts/gradle_with_retry.sh", './gradlew "$@"\n')

    def write(self, name: str, text: str):
        (self.root / name).write_text(text, encoding="utf-8")

    def read(self, *lines: str) -> list[str]:
        """The tasks of a workflow with these lines."""
        self.write(".github/workflows/check.yml", "jobs:\n" + "".join(f"        {line}\n" for line in lines))
        return gradle_calls.calls(self.root).get(".github/workflows/check.yml", [])

    def assert_unreadable(self, part: str, *lines: str):
        with self.assertRaises(gradle_calls.Unreadable) as raised:
            self.read(*lines)
        self.assertIn(part, str(raised.exception))
        self.assertRegex(str(raised.exception), r"^\.github/workflows/check\.yml:\d+: ")

    def test_the_tasks_of_a_call_are_read_without_its_options(self):
        self.assertEqual(["detekt", ":app:lint"], self.read(f"run: {CALL} --max-workers=4 detekt :app:lint -x :app:lintVital --continue -PfuzzDuration=5m"))
        self.assertEqual([":core:test"], self.read(f"  {CALL} :core:test --tests '*.Broken*' && echo done"))
        self.assertEqual([":app:pictureTests"], self.read(f'run: {CALL} :app:pictureTests "-PpicturesFilter=${{SIZE^}}Pictures*" | tee log'))
        self.assertEqual([":app:a", ":app:b"], self.read(f"  {CALL} :app:a \\", "    :app:b"))
        self.assertEqual([":app:a"], self.read(f'  scripts/limit.sh 90 "The tests of :app" {CALL} :app:a -Pandroid.testInstrumentationRunnerArguments.x=1'))
        self.assertEqual([":app:a", ":app:b"], self.read(f"  {CALL} :app:a --tests A#b 2>&1; {CALL} --offline :app:b"))
        self.assertEqual([":app:a"], self.read("run: ./gradlew :app:a"))
        self.assertEqual([":app:a"], self.read("run: gradle :app:a"))

    def test_a_comment_and_a_name_with_the_word_are_no_call(self):
        self.assertEqual([], self.read(f"# run: {CALL} :app:a", "- name: Save the Gradle cache", "- uses: gradle/actions/setup-gradle@1 # v6",
                                       "- uses: ./.github/actions/gradle-cache", "  path: ~/.gradle/caches"))

    def test_a_task_with_a_value_of_the_matrix_stands_for_every_value(self):
        call = f"run: {CALL} :core:fuzz${{{{ matrix.reader }}}} --continue"
        self.assertEqual([":core:fuzzFlac", ":core:fuzzMp4"], self.read("reader: [Flac, Mp4]", call))
        self.assert_unreadable("matrix", call)
        self.assert_unreadable("matrix", f"run: {CALL} :core:fuzz$READER")

    def test_the_tasks_of_a_script_are_read_also_through_another_script(self):
        self.write("scripts/device.sh", '# :app:comment\ngradle="$(dirname "$0")/gradle_with_retry.sh"\n"$gradle" :app:connected -x :app:left\n')
        self.write("scripts/outer.sh", "scripts/device.sh\n")
        self.write("scripts/python.py", '"""Starts scripts/device.sh, not :app:text."""\nCALL = ["scripts/gradle_with_retry.sh", ":app:python"]\n')
        self.assertEqual([":app:connected"], self.read("run: scripts/outer.sh 36"))
        self.assertEqual([":app:a", ":app:connected"], self.read(f"run: {CALL} :app:a && scripts/outer.sh 36"))
        self.assertEqual([":app:python"], self.read("run: python3 scripts/python.py"))
        self.write("scripts/update_locked_libraries.sh", "./gradlew -Pcoverage $tasks\n")
        self.assertEqual([], self.read("run: scripts/update_locked_libraries.sh"))
        self.write("scripts/quiet.sh", "echo ::error::nothing\n")
        self.assertEqual([], self.read("run: scripts/quiet.sh"))

    def test_a_script_can_take_its_tasks_from_the_workflow(self):
        self.write("scripts/background.sh", '"$(dirname "$0")/gradle_with_retry.sh" --daemon "$@"\n')
        self.assertEqual([":app:a", ":app:b"], self.read("run: scripts/background.sh start :app:a :app:b", "  scripts/background.sh wait"))
        self.assert_unreadable("background.sh runs Gradle", "run: scripts/background.sh wait")

    def test_the_calls_of_a_shared_action_are_read(self):
        self.write(".github/actions/build/action.yml", f"runs:\n  steps:\n    - run: {CALL} :app:a\n")
        self.assertEqual({".github/actions/build/action.yml": [":app:a"]}, gradle_calls.calls(self.root))

    def test_a_call_that_cannot_be_read_is_an_error_that_names_the_line(self):
        self.assert_unreadable("names no task", f"run: {CALL}")
        self.assert_unreadable("folded", "run: >-", f"  {CALL} :app:a", "  :app:b")
        self.assert_unreadable("does not end", f"run: {CALL} ':app:a")
        self.assert_unreadable("--unknown", f"run: {CALL} --unknown :app:a")
        self.assert_unreadable("coverage", f"run: {CALL} -Pcoverage :app:a")
        self.assert_unreadable("CodeQL", "build-mode: autobuild")
        self.assert_unreadable("CodeQL", "- uses: github/codeql-action/autobuild@1")
        for line, part in (('"$gradle" ":$module:test"', "variable"), ("scripts/gradle_with_retry.sh detekt", "path"), ("./gradlew -Pextra :app:a", "extra")):
            self.write("scripts/bad.sh", f"gradle=scripts/gradle_with_retry.sh\n{line}\n")
            self.assert_unreadable(part, "run: scripts/bad.sh")

    def test_the_workflows_with_another_kotlin_are_printed_apart(self):
        self.write("scripts/kotlin_for_codeql.sh", "sed -i s/a/b/ gradle/libs.versions.toml\n")
        self.write(".github/workflows/codeql.yml", f"- run: scripts/kotlin_for_codeql.sh\n- run: {CALL} -PlibraryLocks=off :app:a\n")
        self.read(f"run: {CALL} :app:b")
        for arguments, tasks in (([], ":app:b\n"), (["--other-kotlin"], ":app:a\n")):
            with contextlib.redirect_stdout(io.StringIO()) as printed:
                self.assertEqual(0, gradle_calls.main(arguments, self.root))
            self.assertEqual(tasks, printed.getvalue())


if __name__ == "__main__":
    unittest.main()
