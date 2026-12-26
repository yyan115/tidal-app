import os
import pathlib
import re
import shutil
import subprocess
import tempfile
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
WORKFLOW = ROOT / ".github" / "workflows" / "locked-libraries.yml"
CHECK = ROOT / ".github" / "workflows" / "check.yml"
METADATA = "gradle/verification-metadata.xml"


def workflow() -> dict:
    return yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))


def step(job: str, text: str) -> dict:
    """The one step of a job whose name, action or command holds a text."""
    found = [step for step in workflow()["jobs"][job]["steps"] if any(text in str(step.get(key, "")) for key in ("name", "uses", "run"))]
    if len(found) != 1:
        raise AssertionError(f"{len(found)} steps of the job {job} hold '{text}'")
    return found[0]


class LockedLibrariesWorkflow(unittest.TestCase):
    """The lists of a pull request of Dependabot come from a job that runs the new version and cannot write, and a job that can write and runs no code of
    the pull request commits them."""

    def test_only_a_change_that_dependabot_pushed_starts_the_jobs(self):
        jobs = workflow()["jobs"]
        self.assertEqual(["lists", "commit"], list(jobs))
        self.assertEqual({"github.actor == 'dependabot[bot]'", "github.event.pull_request.user.login == 'dependabot[bot]'",
                          "github.event.pull_request.head.repo.full_name == github.repository"}, set(jobs["lists"]["if"].split(" && ")))
        # The second job has no condition, so it is left out when the first one is left out or fails.
        self.assertEqual("lists", jobs["commit"]["needs"])
        self.assertNotIn("if", jobs["commit"])

    def test_it_runs_for_pull_requests_that_change_a_version_and_not_for_the_lists_alone(self):
        # The key "on" is the word for true in YAML. The event pull_request_target would run with the rights of main.
        self.assertEqual(["pull_request"], list(workflow()[True]))
        paths = workflow()[True]["pull_request"]["paths"]
        self.assertEqual(["gradle/libs.versions.toml", "gradle/wrapper/gradle-wrapper.properties", "**.gradle.kts"], paths)
        self.assertEqual("${{ github.actor == 'dependabot[bot]' }}", workflow()["concurrency"]["cancel-in-progress"])
        self.assertIn("github.event.pull_request.number", workflow()["concurrency"]["group"])

    def test_the_job_that_runs_the_build_can_only_read_and_the_other_one_writes_to_branches_only(self):
        jobs = workflow()["jobs"]
        self.assertEqual({"contents": "read"}, workflow()["permissions"])
        self.assertNotIn("permissions", jobs["lists"])
        self.assertEqual({"contents": "write"}, jobs["commit"]["permissions"])
        text = WORKFLOW.read_text(encoding="utf-8")
        for word in ("secrets.", "github.token", "actions/cache", "gradle-cache", "build-results-cache"):
            self.assertNotIn(word, text)

    def test_only_the_checkout_of_the_branch_keeps_the_token_and_its_job_runs_the_script_of_main(self):
        checkouts = [(job, step["with"]) for job, content in workflow()["jobs"].items() for step in content["steps"]
                     if step.get("uses", "").startswith("actions/checkout@")]
        head = "${{ github.event.pull_request.head.sha }}"
        self.assertEqual([("lists", {"ref": head, "persist-credentials": False}),
                          ("commit", {"ref": "main", "path": "main", "sparse-checkout": "scripts", "persist-credentials": False}),
                          ("commit", {"ref": head, "path": "branch"})], checkouts)
        commands = [step["run"] for step in workflow()["jobs"]["commit"]["steps"] if "run" in step]
        self.assertEqual(2, len(commands))
        self.assertEqual(["main/scripts/locked_lists.py"], re.findall(r"\S+\.(?:py|sh)\b", commands[0]))
        # The message of the commit names the other script and starts nothing.
        self.assertNotRegex(commands[1].split("<<'END'")[0], r"\.(?:py|sh)\b|gradle|python|bash")

    def test_every_action_is_pinned_and_no_value_of_the_event_reaches_a_command(self):
        for used in re.findall(r"uses: (\S+)", WORKFLOW.read_text(encoding="utf-8")):
            self.assertTrue(used == "./.github/actions/maven-mirror" or re.fullmatch(r"actions/[\w-]+@[0-9a-f]{40}", used), used)
        for job in workflow()["jobs"].values():
            for part in job["steps"]:
                self.assertNotIn("${{", part.get("run", ""), part.get("name"))

    def test_the_lists_are_handed_over_whole_and_as_nothing_else(self):
        self.assertIn("scripts/update_locked_libraries.sh", step("lists", "Write the lists again")["run"])
        given, taken = step("lists", "upload-artifact")["with"], step("commit", "download-artifact")["with"]
        self.assertEqual("error", given["if-no-files-found"])
        self.assertEqual(given["name"], taken["name"])
        self.assertIn(f"accept {taken['path']} branch", step("commit", "Take the lists")["run"])
        patterns = given["path"].split()
        self.assertEqual([METADATA, "*gradle.lockfile", "*/*gradle.lockfile"], patterns)
        tracked = subprocess.run(["git", "ls-files", "*gradle.lockfile"], cwd=ROOT, capture_output=True, text=True, check=True).stdout.split()
        self.assertGreater(len(tracked), 5)
        self.assertEqual([], [path for path in tracked if path.count("/") > 1], "The patterns reach one folder deep")

    def test_the_key_of_the_preview_app_is_kept_from_every_pull_request_of_dependabot(self):
        """A person or a workflow that pushes to the branch of Dependabot starts a run that has the secrets."""
        text = CHECK.read_text(encoding="utf-8")
        used = re.findall(r"\$\{\{[^}]*secrets\.[^}]*\}\}", text)
        self.assertEqual(2, len(used))
        for expression in used:
            self.assertRegex(expression, r"^\$\{\{ github\.event\.pull_request\.user\.login != 'dependabot\[bot\]' && secrets\.PREVIEW_\w+ \|\| '' \}\}$")


class CommitStep(unittest.TestCase):
    """The step that commits the lists, run in a checkout of a small repository with a remote."""

    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder)
        self.environment = {**os.environ, "GIT_CONFIG_GLOBAL": "/dev/null", "GIT_CONFIG_SYSTEM": "/dev/null", "BRANCH": "dependabot/gradle/a-2"}
        author = ("-c", "user.name=Dependabot", "-c", "user.email=bot@example.org")
        self.git("init", "--quiet", "--bare", "remote", folder=self.folder)
        self.git("init", "--quiet", "source", folder=self.folder)
        source = self.folder / "source"
        (source / "gradle").mkdir()
        for name in ("gradle.lockfile", METADATA, "build.gradle.kts"):
            (source / name).write_text("old\n", encoding="utf-8")
        self.git("add", ".", folder=source)
        self.git(*author, "commit", "--quiet", "--message", "Bump a", folder=source)
        self.git("push", "--quiet", "../remote", "HEAD:refs/heads/main", f"HEAD:refs/heads/{self.environment['BRANCH']}", folder=source)
        # The job checks out one commit without its history and without a branch.
        self.git("clone", "--quiet", "--depth=1", "--branch=main", f"file://{self.folder / 'remote'}", "branch", folder=self.folder)
        self.branch = self.folder / "branch"
        self.git("checkout", "--quiet", "--detach", folder=self.branch)

    def git(self, *arguments: str, folder: pathlib.Path) -> str:
        return subprocess.run(["git", *arguments], cwd=folder, env=self.environment, capture_output=True, text=True, check=True).stdout

    def remote(self, *arguments: str) -> str:
        return self.git(*arguments, folder=self.folder / "remote").strip()

    def run_step(self) -> subprocess.CompletedProcess:
        return subprocess.run(["bash", "-e", "-c", step("commit", "Commit the lists")["run"]], cwd=self.branch, env=self.environment, capture_output=True, text=True)

    def test_it_adds_one_commit_with_the_lists_to_the_branch_of_the_pull_request(self):
        for name in ("gradle.lockfile", METADATA):
            (self.branch / name).write_text("new\n", encoding="utf-8")
        (self.branch / "left-by-somebody.txt").write_text("x\n", encoding="utf-8")
        done = self.run_step()
        self.assertEqual(0, done.returncode, done.stderr)
        branch = self.environment["BRANCH"]
        self.assertEqual("1", self.remote("rev-list", "--count", f"main..{branch}"))
        self.assertEqual(["gradle.lockfile", METADATA], self.remote("diff", "--name-only", "main", branch).splitlines())
        self.assertEqual("github-actions[bot]", self.remote("log", "-1", "--format=%an", branch))
        message = self.remote("log", "-1", "--format=%B", branch).splitlines()
        self.assertEqual("Write the lists of the locked libraries again", message[0])
        self.assertEqual("", message[1])
        # Dependabot reads this word and then replaces the commit when it writes its branch again.
        self.assertEqual("[dependabot skip]", message[-1])

    def test_it_commits_nothing_when_the_lists_fit_already(self):
        done = self.run_step()
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertIn("fit already", done.stdout)
        self.assertEqual("0", self.remote("rev-list", "--count", f"main..{self.environment['BRANCH']}"))

    def test_it_fails_and_keeps_a_newer_commit_of_the_branch(self):
        source, branch = self.folder / "source", self.environment["BRANCH"]
        (source / "build.gradle.kts").write_text("newer\n", encoding="utf-8")
        self.git("-c", "user.name=a", "-c", "user.email=a@example.org", "commit", "--quiet", "--all", "--message", "Newer", folder=source)
        self.git("push", "--quiet", "../remote", f"HEAD:refs/heads/{branch}", folder=source)
        newer = self.remote("rev-parse", branch)
        (self.branch / "gradle.lockfile").write_text("new\n", encoding="utf-8")
        self.assertNotEqual(0, self.run_step().returncode)
        self.assertEqual(newer, self.remote("rev-parse", branch))


if __name__ == "__main__":
    unittest.main()
