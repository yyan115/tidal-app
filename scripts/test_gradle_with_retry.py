import os
import pathlib
import re
import shutil
import stat
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).with_name("gradle_with_retry.sh")
WORKFLOWS = pathlib.Path(__file__).resolve().parent.parent / ".github" / "workflows"
NOT_FOUND = "Plugin [id: 'org.jetbrains.kotlin.android', version: '2.4.21', apply: false] was not found in any of the following sources:"
REFUSED = "Could not GET 'https://repo.maven.apache.org/maven2/x.pom'. Received status code 429 from server: Too Many Requests"
WRAPPER = "Exception in thread main java.io.IOException: Downloading from https://services.gradle.org/distributions/gradle-9.9.4-bin.zip failed: timeout (10000ms)"
# What Gradle prints for a library that is new, one with another version, one in a new configuration, and a plugin and a library without a checksum.
NOT_IN_THE_LISTS = {
    "new": "Resolved 'com.squareup.okio:okio-jvm:3.9.0' which is not part of the dependency lock state",
    "version": "'org.json:json:{strictly 20260814}' because of the following reason: Dependency version enforced by Dependency Locking",
    "configuration": "Locking strict mode: Configuration ':core:extra' is locked but does not have lock state.",
    "file": "Dependency verification failed for configuration 'detachedConfiguration1'",
}
CHANGED_FILE = "This can indicate that a dependency has been compromised. Please carefully verify the checksums."
NETWORK = "Could not GET 'https://maven-central.storage-download.googleapis.com/maven2/x.pom'. The server may not support the client's requested TLS protocol versions"


class GradleWithRetry(unittest.TestCase):
    """Gradle is started again when a download was refused, and only then."""

    def run_script(self, behaviour: str, arguments: tuple = ("--no-daemon", ":app:assembleRelease"), runner: bool = False):
        """Runs the script with a Gradle that behaves as [behaviour] says for each call, in turn: 'ok', 'refused', 'notfound' or 'failed'. runner says
        whether the script finds itself on a runner of GitHub."""
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            (root / "scripts").mkdir()
            shutil.copy(SCRIPT, root / "scripts" / "gradle_with_retry.sh")
            (root / "behaviour").write_text(behaviour, encoding="utf-8")
            gradle = root / "gradlew"
            lists = "\n".join(f'  {name}) echo "{REFUSED}"; echo "{text}"; exit 1 ;;' for name, text in NOT_IN_THE_LISTS.items())
            gradle.write_text(f"""#!/usr/bin/env bash
echo "$*" >> calls.log
n=$(wc -l < calls.log)
what=$(tr ' ' '\\n' < behaviour | sed -n "${{n}}p")
[ -z "$what" ] && what=$(tr ' ' '\\n' < behaviour | tail -1)
case "$what" in
  ok) echo "BUILD SUCCESSFUL"; exit 0 ;;
  refused) echo "{REFUSED}"; exit 1 ;;
  notfound) echo "{NOT_FOUND}"; exit 1 ;;
  network) echo "{NETWORK}"; exit 1 ;;
  wrapper) echo "{WRAPPER}"; exit 1 ;;
  changed) echo "{NOT_IN_THE_LISTS['file']}"; echo "{CHANGED_FILE}"; exit 1 ;;
{lists}
  failed) echo "SomeTest > aTest FAILED"; exit 7 ;;
esac
""", encoding="utf-8")
            gradle.chmod(gradle.stat().st_mode | stat.S_IEXEC)
            done = subprocess.run(["bash", "scripts/gradle_with_retry.sh", *arguments], cwd=root, capture_output=True, text=True,
                                  env={**os.environ, "RETRY_SECONDS": "0", "GITHUB_ACTIONS": "true" if runner else ""})
            calls = (root / "calls.log").read_text(encoding="utf-8").splitlines() if (root / "calls.log").exists() else []
            return done.returncode, calls, done.stdout

    def test_a_build_that_passes_runs_once_with_its_arguments(self):
        code, calls, output = self.run_script("ok")
        self.assertEqual(0, code)
        self.assertEqual(["--no-daemon :app:assembleRelease"], calls)
        self.assertIn("BUILD SUCCESSFUL", output)

    def test_a_runner_gives_the_kotlin_compiler_settings_of_its_own_in_every_attempt(self):
        """The process of the Kotlin compiler ends with the build on a runner, so the code of the compiler is not optimised for long. The settings come before
        the arguments, so that a call can give others."""
        code, calls, _ = self.run_script("refused ok", runner=True)
        self.assertEqual(0, code)
        self.assertEqual(["-Pkotlin.daemon.jvmargs=-Xmx2g -XX:+UseParallelGC -XX:TieredStopAtLevel=1 -XX:ReservedCodeCacheSize=512m --no-daemon "
                          ":app:assembleRelease"] * 2, calls)

    def test_a_refused_download_is_tried_again_with_the_same_arguments(self):
        code, calls, output = self.run_script("refused refused ok")
        self.assertEqual(0, code)
        self.assertEqual(3, len(calls))
        self.assertEqual(1, len(set(calls)))
        self.assertIn("A download was refused (attempt 2 of 4)", output)

    def test_a_plugin_that_was_not_found_is_tried_again(self):
        code, calls, _ = self.run_script("notfound ok")
        self.assertEqual(0, code)
        self.assertEqual(2, len(calls))

    def test_a_download_that_failed_on_the_network_is_tried_again(self):
        code, calls, _ = self.run_script("network ok")
        self.assertEqual(0, code)
        self.assertEqual(2, len(calls))

    def test_a_download_of_gradle_itself_that_failed_is_tried_again(self):
        code, calls, _ = self.run_script("wrapper ok")
        self.assertEqual(0, code)
        self.assertEqual(2, len(calls))

    def test_a_download_that_stays_refused_stops_after_four_attempts(self):
        code, calls, _ = self.run_script("refused")
        self.assertNotEqual(0, code)
        self.assertEqual(4, len(calls))

    def test_a_failed_test_is_never_tried_again_and_keeps_its_exit_code(self):
        code, calls, _ = self.run_script("failed")
        self.assertEqual(7, code)
        self.assertEqual(1, len(calls))

    def test_a_failure_after_a_refused_download_is_not_tried_again(self):
        code, calls, _ = self.run_script("refused failed ok")
        self.assertEqual(7, code)
        self.assertEqual(2, len(calls))

    def test_a_library_that_is_not_in_the_lists_names_the_command_to_run_and_is_not_tried_again(self):
        for behaviour in NOT_IN_THE_LISTS:
            code, calls, output = self.run_script(f"{behaviour} ok")
            self.assertEqual(1, code, behaviour)
            self.assertEqual(1, len(calls), behaviour)
            message = output.splitlines()[-1]
            self.assertTrue(message.startswith("::error::"), behaviour)
            self.assertIn("Run scripts/update_locked_libraries.sh, review the changes of the lists and commit them.", message)

    def test_a_file_that_changed_under_its_version_does_not_ask_for_new_lists(self):
        code, calls, output = self.run_script("changed ok")
        self.assertEqual(1, code)
        self.assertEqual(1, len(calls))
        self.assertIn("is not the one that gradle/verification-metadata.xml records", output.splitlines()[-1])
        self.assertNotIn("update_locked_libraries", output)

    def test_a_process_without_the_second_compiler_has_its_room_for_compiled_code_named(self):
        """Java makes room for 48 MB of compiled code when it runs without the second compiler, and for 240 MB with it. A build in 48 MB stopped with "Out of space
        in CodeCache for adapters", at a task that had nothing to do with it."""
        root = WORKFLOWS.parent.parent
        files = [*(root / ".github").rglob("*.yml"), *root.glob("scripts/*.sh"), *root.glob("**/*.gradle.kts")]
        lines = [(path.name, line) for path in files for line in path.read_text(encoding="utf-8").splitlines() if "TieredStopAtLevel=1" in line]
        self.assertGreaterEqual(len(lines), 3)
        self.assertEqual([], [name for name, line in lines if not re.search(r"-XX:ReservedCodeCacheSize=(256|512)m", line)])

    def test_every_workflow_starts_gradle_through_this_script(self):
        direct = [f"{path.name}:{number}" for path in sorted(WORKFLOWS.glob("*.yml"))
                  for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1)
                  if "./gradlew" in line and not line.lstrip().startswith("#")]
        self.assertEqual([], direct, "These workflow lines start Gradle without the retry of a refused download")


if __name__ == "__main__":
    unittest.main()
