import json
import os
import pathlib
import subprocess
import sys
import tempfile
import unittest

import yaml

FOLDER = pathlib.Path(__file__).resolve().parent
WORKFLOW = FOLDER.parent / ".github" / "workflows" / "check.yml"
# Stands in for the gh tool. It writes down what it was asked, fails as often as the test says, and then prints the rules as gh does with @json.
GH = """#!/usr/bin/env bash
echo "$*" >> "$STANDIN/asked"
if [ "$(wc -l < "$STANDIN/asked")" -le "${STANDIN_FAILURES:-0}" ]; then echo "HTTP 502" >&2; exit 1; fi
cat "$STANDIN/rules"
"""


class Ruleset(unittest.TestCase):
    """The script runs in a git repository that each test makes, with a stand-in for the gh tool."""

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = pathlib.Path(folder.name) / "repository"
        self.standin = pathlib.Path(folder.name) / "standin"
        (self.root / ".github").mkdir(parents=True)
        self.standin.mkdir()
        (self.standin / "gh").write_text(GH)
        (self.standin / "gh").chmod(0o755)
        self.environment = {
            "PATH": f"{self.standin}:{os.environ['PATH']}", "HOME": "/nonexistent", "GIT_CONFIG_GLOBAL": "/dev/null", "GIT_CONFIG_SYSTEM": "/dev/null",
            "GIT_AUTHOR_NAME": "Test", "GIT_AUTHOR_EMAIL": "test@example.org", "GIT_COMMITTER_NAME": "Test", "GIT_COMMITTER_EMAIL": "test@example.org",
            "GITHUB_REPOSITORY": "example/app", "STANDIN": str(self.standin), "RULESET_WAIT": "0",
        }

    def git(self, *arguments: str) -> None:
        subprocess.run(["git", *arguments], cwd=self.root, env=self.environment, check=True, capture_output=True)

    def run_script(self, base: list[str], merged: list[str], ruleset: list[str] | None, failures: int = 0):
        path = self.root / ".github" / "required-checks.txt"
        path.write_text("\n".join(base) + "\n")
        self.git("init", "-q")
        self.git("add", "-A")
        self.git("commit", "-q", "-m", "base")
        path.write_text("\n".join(merged) + "\n")
        rules = [{"type": "deletion"}, {"type": "pull_request", "parameters": {"required_approving_review_count": 0}}]
        if ruleset is not None:
            rules.append({"type": "required_status_checks", "parameters": {"required_status_checks": [{"context": name} for name in ruleset]}})
        (self.standin / "rules").write_text("".join(json.dumps(rule) + "\n" for rule in rules))
        return subprocess.run([sys.executable, str(FOLDER / "check_ruleset.py"), "HEAD"], cwd=self.root, capture_output=True, text=True,
                              env={**self.environment, "STANDIN_FAILURES": str(failures)})

    def test_a_ruleset_that_requires_every_listed_check_passes(self):
        done = self.run_script(["Build", "Tests"], ["Build", "Tests"], ["Tests", "Build"])
        self.assertEqual((0, ""), (done.returncode, done.stderr), done.stdout)
        self.assertEqual("api repos/example/app/rules/branches/main?per_page=100 --paginate --jq .[] | @json\n", (self.standin / "asked").read_text())

    def test_a_listed_check_that_the_ruleset_does_not_require_fails_with_its_name(self):
        done = self.run_script(["Build", "Tests", "Lint"], ["Build", "Tests", "Lint"], ["Build"])
        self.assertEqual(1, done.returncode)
        self.assertIn('although they failed: "Tests", "Lint". Add them to the ruleset', done.stdout)

    def test_a_ruleset_that_is_switched_off_or_requires_no_check_fails(self):
        self.assertEqual(1, self.run_script(["Build"], ["Build"], None).returncode)

    def test_the_change_of_the_pull_request_itself_does_not_fail(self):
        for name, base, merged, ruleset in (("adds a check", ["Build"], ["Build", "Lint"], ["Build"]),
                                            ("removes a check", ["Build", "Lint"], ["Build"], ["Build"]),
                                            ("renames a check", ["Build", "Lint"], ["Build", "Format"], ["Build", "Format"])):
            with self.subTest(name):
                self.setUp()
                self.assertEqual(0, self.run_script(base, merged, ruleset).returncode)

    def test_a_check_that_only_the_ruleset_has_is_printed_and_does_not_fail(self):
        done = self.run_script(["Build"], ["Build"], ["Build", "Lint"])
        self.assertEqual(0, done.returncode)
        self.assertIn('does not list: "Lint"', done.stdout)

    def test_github_is_asked_again_and_rules_that_cannot_be_read_fail(self):
        self.assertEqual(0, self.run_script(["Build"], ["Build"], ["Build"], failures=3).returncode)
        self.setUp()
        done = self.run_script(["Build"], ["Build"], ["Build"], failures=4)
        self.assertEqual(1, done.returncode)
        self.assertIn("cannot be read, so nothing shows that they require every check: HTTP 502", done.stderr)

    def test_a_base_whose_list_cannot_be_read_fails(self):
        self.run_script(["Build"], ["Build"], ["Build"])
        self.git("rm", "-q", "-f", "--cached", ".github/required-checks.txt")
        self.git("commit", "-q", "-m", "without the list")
        done = subprocess.run([sys.executable, str(FOLDER / "check_ruleset.py"), "HEAD"], cwd=self.root, capture_output=True, text=True, env=self.environment)
        self.assertEqual(1, done.returncode)
        self.assertIn("::error::.github/required-checks.txt of HEAD cannot be read", done.stderr)

    def test_the_job_release_scripts_runs_the_check_for_a_pull_request_into_main(self):
        steps = [step for step in yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))["jobs"]["scripts"]["steps"] if "check_ruleset.py" in step.get("run", "")]
        self.assertEqual(1, len(steps))
        # The rules are those of main, and a fork has rules of its own.
        self.assertEqual("github.event_name == 'pull_request' && github.base_ref == 'main' && !github.event.repository.fork", steps[0]["if"])
        self.assertEqual({"BASE_SHA": "${{ github.event.pull_request.base.sha }}", "GH_TOKEN": "${{ github.token }}"}, steps[0]["env"])
        self.assertIn('git fetch --no-tags --filter=blob:none origin "$BASE_SHA"', steps[0]["run"])
        self.assertIn('python3 scripts/check_ruleset.py "$BASE_SHA"', steps[0]["run"])


if __name__ == "__main__":
    unittest.main()
