import os
import pathlib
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
NETWORK = "Could not GET 'https://maven-central.storage-download.googleapis.com/maven2/x.pom'. The server may not support the client's requested TLS protocol versions"


class GradleWithRetry(unittest.TestCase):
    """Gradle is started again when a download was refused, and only then."""

    def run_script(self, behaviour: str, arguments: tuple = ("--no-daemon", ":app:assembleRelease")):
        """Runs the script with a Gradle that behaves as [behaviour] says for each call, in turn: 'ok', 'refused', 'notfound' or 'failed'."""
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            (root / "scripts").mkdir()
            shutil.copy(SCRIPT, root / "scripts" / "gradle_with_retry.sh")
            (root / "behaviour").write_text(behaviour, encoding="utf-8")
            gradle = root / "gradlew"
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
  failed) echo "SomeTest > aTest FAILED"; exit 7 ;;
esac
""", encoding="utf-8")
            gradle.chmod(gradle.stat().st_mode | stat.S_IEXEC)
            done = subprocess.run(["bash", "scripts/gradle_with_retry.sh", *arguments], cwd=root, capture_output=True, text=True,
                                  env={**os.environ, "RETRY_SECONDS": "0"})
            calls = (root / "calls.log").read_text(encoding="utf-8").splitlines() if (root / "calls.log").exists() else []
            return done.returncode, calls, done.stdout

    def test_a_build_that_passes_runs_once_with_its_arguments(self):
        code, calls, output = self.run_script("ok")
        self.assertEqual(0, code)
        self.assertEqual(["--no-daemon :app:assembleRelease"], calls)
        self.assertIn("BUILD SUCCESSFUL", output)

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

    def test_every_workflow_starts_gradle_through_this_script(self):
        direct = [f"{path.name}:{number}" for path in sorted(WORKFLOWS.glob("*.yml"))
                  for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1)
                  if "./gradlew" in line and not line.lstrip().startswith("#")]
        self.assertEqual([], direct, "These workflow lines start Gradle without the retry of a refused download")


if __name__ == "__main__":
    unittest.main()
