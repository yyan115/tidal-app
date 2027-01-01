import pathlib
import shutil
import stat
import subprocess
import sys
import tempfile
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
import ask_again  # noqa: E402

# Refuses the first questions of a file, then answers with its arguments.
REFUSING = """#!/usr/bin/env bash
left=$(cat "$REFUSALS")
if [ "$left" -gt 0 ]; then
  echo $((left - 1)) > "$REFUSALS"
  echo "$REFUSAL" >&2
  exit 1
fi
echo "$*"
"""


class Asking(unittest.TestCase):
    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        self.gh = self.folder / "gh"
        self.gh.write_text(REFUSING, encoding="utf-8")
        self.gh.chmod(self.gh.stat().st_mode | stat.S_IEXEC)
        self.pauses = []

    def ask(self, refusals: int, message: str = "HTTP 502: Bad Gateway", **options):
        (self.folder / "refusals").write_text(str(refusals), encoding="utf-8")
        environment = {"REFUSALS": str(self.folder / "refusals"), "REFUSAL": message, "PATH": "/usr/bin:/bin"}
        return ask_again.ask([str(self.gh), "api", "x"], sleep=self.pauses.append, env=environment, **options)

    def test_two_refusals_are_asked_again_with_a_pause_that_grows(self):
        done = self.ask(2)
        self.assertEqual((0, "api x\n"), (done.returncode, done.stdout))
        self.assertEqual([ask_again.PAUSE, 2 * ask_again.PAUSE], self.pauses)

    def test_the_third_refusal_is_the_answer(self):
        done = self.ask(3)
        self.assertEqual(1, done.returncode)
        self.assertIn("502", done.stderr)
        self.assertEqual(2, len(self.pauses))

    def test_an_answer_that_no_second_try_changes_is_taken_at_once(self):
        done = self.ask(1, "no artifact matches any of the names")
        self.assertEqual(1, done.returncode)
        self.assertEqual([], self.pauses)

    def test_an_answer_in_bytes_is_read_as_well(self):
        done = self.ask(1, text=False)
        self.assertEqual(b"api x\n", done.stdout)

    def test_the_command_line_gives_the_answer_of_the_command(self):
        (self.folder / "refusals").write_text("0", encoding="utf-8")
        done = subprocess.run([sys.executable, str(ROOT / "scripts" / "ask_again.py"), str(self.gh), "run", "download"], capture_output=True, text=True,
                              env={"REFUSALS": str(self.folder / "refusals"), "PATH": "/usr/bin:/bin"})
        self.assertEqual((0, "run download\n"), (done.returncode, done.stdout))


class Wiring(unittest.TestCase):
    # The scripts of the tables and of the names of the versions asked GitHub once, and one refusal made a night or a required check red.
    def test_the_questions_of_the_records_and_of_the_new_tests_are_asked_again(self):
        for name in ("flaky_record.py", "lost_emulators.py", "check_job_times.py"):
            text = (ROOT / "scripts" / name).read_text(encoding="utf-8")
            self.assertIn("ask_again.ask(", text, name)
            self.assertNotRegex(text, r"subprocess\.run\(\[\"gh\", \"(run\", \"download|api\", f\"repos)", name)
        workflow = yaml.safe_load((ROOT / ".github" / "workflows" / "new-tests.yml").read_text(encoding="utf-8"))
        downloads = [step["run"] for job in workflow["jobs"].values() for step in job.get("steps", []) if "gh run download" in step.get("run", "")]
        self.assertTrue(downloads)
        for run in downloads:
            self.assertIn("python3 scripts/ask_again.py gh run download", run)


if __name__ == "__main__":
    unittest.main()
