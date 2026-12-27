import pathlib
import subprocess
import sys
import unittest

import yaml

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import gradle_calls  # noqa: E402
import requested_tasks  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "requested_tasks.py"
WORKFLOW = ROOT / ".github" / "workflows" / "build-on-request.yml"


def read(text: str) -> tuple[int, list[str], str]:
    done = subprocess.run([sys.executable, str(SCRIPT), text], capture_output=True, text=True)
    return done.returncode, done.stdout.splitlines(), done.stderr


class RequestedTasks(unittest.TestCase):
    def test_tasks_filters_and_switches_come_out_one_by_one(self):
        text = "detekt :core:test :app:testDebugUnitTest --tests *QueueTest --tests io.github.yyan115.opentune.ShuffleTest.aName --continue"
        self.assertEqual((0, text.split(), ""), read(text))

    def test_everything_else_is_refused(self):
        for text in ("", "   ", "--continue", ":core:test -Pkey=value", ":core:test -I init.gradle", "../gradlew", ":core:test; id", "$(id)", ":core:test --tests",
                     "--tests *A", "--continue --tests *A", ":core:test --tests a;b", ":app:publishRelease", ":app:signReleaseBundle", ":app:bundleRelease", "wrapper", ":other:test", "@file", ":core:test --init-script x"):
            with self.subTest(text):
                code, lines, error = read(text)
                self.assertEqual((1, []), (code, lines))
                self.assertIn("::error::", error)

    def test_the_libraries_of_every_requested_task_are_locked(self):
        calls = gradle_calls.calls(ROOT)
        self.assertEqual(requested_tasks.TASKS, set(calls[".github/workflows/build-on-request.yml"]))
        listed = set(subprocess.run([sys.executable, str(ROOT / "scripts" / "gradle_calls.py")], capture_output=True, text=True, check=True).stdout.split())
        self.assertLessEqual(requested_tasks.TASKS, listed)

    def test_the_workflow_reads_the_input_through_the_script_and_can_only_read(self):
        workflow = yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))
        self.assertEqual({"contents": "read"}, workflow["permissions"])
        # The word "on" is a truth value in this version of YAML.
        self.assertEqual(["workflow_dispatch"], list(workflow[True]))
        steps = workflow["jobs"]["build"]["steps"]
        self.assertEqual(["Read the tasks"], [step["name"] for step in steps if "inputs." in str(step)])
        self.assertNotIn("${{", "".join(step.get("run", "") for step in steps))
        self.assertFalse([step for step in steps if "secrets." in str(step) or "cache/save" in step.get("uses", "")])


if __name__ == "__main__":
    unittest.main()
