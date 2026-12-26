import os
import pathlib
import shutil
import stat
import subprocess
import sys
import tempfile
import time
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parent / "build_in_background.sh"
sys.path.insert(0, str(SCRIPT.parent))
import apps_handoff  # noqa: E402


class BuildInBackground(unittest.TestCase):
    """The script is copied next to a stand-in for gradle_with_retry.sh, which it calls by its own folder."""

    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        (self.folder / "build_in_background.sh").write_text(SCRIPT.read_text())
        (self.folder / "build_in_background.sh").chmod(0o755)
        self.env = {**os.environ, "BUILD_LOG_FOLDER": str(self.folder / "log"), "BUILD_WAIT_SECONDS": "20"}

    def gradle(self, body: str):
        path = self.folder / "gradle_with_retry.sh"
        path.write_text("#!/usr/bin/env bash\n" + body)
        path.chmod(path.stat().st_mode | stat.S_IEXEC)

    def held_gradle(self, body: str):
        """A build that goes on when the test lets it, so that no test depends on the speed of the machine."""
        self.gradle(f"while [ ! -e '{self.folder}/go' ]; do sleep 0.05; done\n{body}")

    def run_script(self, *arguments: str):
        return subprocess.run([str(self.folder / "build_in_background.sh"), *arguments], capture_output=True, text=True, env=self.env, timeout=60)

    def until(self, there: pathlib.Path):
        for _ in range(600):
            if there.exists():
                return
            time.sleep(0.05)
        self.fail(f"{there.name} did not come in 30 seconds")

    def test_start_returns_before_the_build_ends_and_wait_gives_its_output(self):
        self.held_gradle('echo "built $*"\n')
        started = self.run_script("start", ":app:assembleDebug")
        self.assertEqual(started.returncode, 0, started.stderr)
        self.assertFalse((self.folder / "log" / "result").exists())
        (self.folder / "go").touch()
        waited = self.run_script("wait")
        self.assertEqual(waited.returncode, 0, waited.stderr)
        # Nothing else in the job needs Gradle, and a daemon that stays would take memory from the emulator.
        self.assertIn("built --no-daemon :app:assembleDebug", waited.stdout)

    def test_wait_fails_with_the_result_of_a_failed_build(self):
        self.gradle('echo "compile error"; exit 3\n')
        self.run_script("start", ":app:assembleDebug")
        waited = self.run_script("wait")
        self.assertEqual(waited.returncode, 3)
        self.assertIn("compile error", waited.stdout)

    def test_wait_without_a_started_build_fails(self):
        waited = self.run_script("wait")
        self.assertEqual(waited.returncode, 2)
        self.assertIn("No build was started", waited.stderr)

    def test_wait_stops_at_its_limit(self):
        self.gradle("sleep 30\n")
        self.env["BUILD_WAIT_SECONDS"] = "2"
        self.run_script("start", ":app:assembleDebug")
        waited = self.run_script("wait")
        self.assertEqual(waited.returncode, 1)
        self.assertIn("did not end within 2 seconds", waited.stderr)

    def test_a_command_that_brings_the_build_leaves_gradle_out(self):
        self.gradle('echo "built $*"\n')
        self.env["BUILD_UNLESS"] = 'echo "taking the apps"'
        self.run_script("start", ":app:assembleDebug")
        waited = self.run_script("wait")
        self.assertEqual(waited.returncode, 0, waited.stderr)
        self.assertIn("taking the apps", waited.stdout)
        self.assertNotIn("built", waited.stdout.replace("The build ended", ""))

    def test_a_command_that_brings_nothing_leaves_the_build_to_gradle(self):
        # 3 is the result of scripts/apps_handoff.py for apps that did not come. A command that breaks has the same meaning.
        for result in (1, 3, 127):
            self.gradle('echo "built $*"; exit 0\n')
            self.env["BUILD_UNLESS"] = f"echo no apps; exit {result}"
            self.run_script("start", ":app:assembleDebug")
            waited = self.run_script("wait")
            self.assertEqual(waited.returncode, 0, waited.stderr)
            self.assertLess(waited.stdout.index("no apps"), waited.stdout.index("built --no-daemon :app:assembleDebug"))
        self.gradle("exit 7\n")
        self.run_script("start", ":app:assembleDebug")
        self.assertEqual(self.run_script("wait").returncode, 7)

    def test_a_build_job_that_failed_fails_the_wait_without_a_second_build(self):
        self.gradle('echo "built $*"\n')
        self.env["BUILD_UNLESS"] = f"echo the build job failed; exit {apps_handoff.BUILD_FAILED}"
        self.run_script("start", ":app:assembleDebug")
        waited = self.run_script("wait")
        self.assertEqual(waited.returncode, 4)
        self.assertIn("the build job failed", waited.stdout)
        self.assertNotIn("built", waited.stdout.replace("The build ended", ""))

    def test_the_wait_does_not_end_while_the_command_before_the_build_runs(self):
        self.gradle('echo "built"\n')
        self.env["BUILD_UNLESS"] = "sleep 2"
        self.run_script("start", ":app:assembleDebug")
        self.assertFalse((self.folder / "log" / "result").exists())
        self.assertEqual(self.run_script("wait").returncode, 0)

    def test_wait_tells_when_the_tests_were_ready_and_when_the_build_ended(self):
        sys.path.insert(0, str(SCRIPT.parent))
        import check_job_times
        # The first look for the result shows that the question was asked. The moments are whole seconds, so more than one lies between them.
        tools = self.folder / "tools"
        tools.mkdir()
        (tools / "sleep").write_text(f"#!/usr/bin/env bash\ntouch '{self.folder}/asked'\nexec {shutil.which('sleep')} \"$@\"\n")
        (tools / "sleep").chmod(0o755)
        self.held_gradle("exit 0\n")
        self.run_script("start", ":app:assembleDebug")
        waits = subprocess.Popen([str(self.folder / "build_in_background.sh"), "wait"], stdout=subprocess.PIPE, text=True,
                                 env={**self.env, "PATH": f"{tools}:{self.env['PATH']}"})
        self.addCleanup(waits.kill)
        self.until(self.folder / "asked")
        time.sleep(1.1)
        (self.folder / "go").touch()
        told = check_job_times.moments_in(waits.communicate(timeout=60)[0])
        self.assertEqual({"tests_ready", "build_ended"}, set(told))
        self.assertLess(told["tests_ready"], told["build_ended"])
        # A build that ended before the emulator was ready has its own end and not the time of the question.
        self.run_script("start", ":app:assembleDebug")
        self.until(self.folder / "log" / "result")
        time.sleep(1.1)
        told = check_job_times.moments_in(self.run_script("wait").stdout)
        self.assertLess(told["build_ended"], told["tests_ready"])

    def test_start_without_tasks_is_refused(self):
        self.gradle("exit 0\n")
        self.assertEqual(self.run_script("start").returncode, 2)


if __name__ == "__main__":
    unittest.main()
