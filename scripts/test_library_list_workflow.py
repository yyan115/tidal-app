import pathlib
import re
import unittest

import yaml

WORKFLOWS = pathlib.Path(__file__).resolve().parent.parent / ".github" / "workflows"


class LibraryListWorkflow(unittest.TestCase):
    """GitHub gets the list of the libraries of main, from a job that runs no code of the build, and nobody else gets it."""

    def setUp(self):
        self.workflow = yaml.safe_load((WORKFLOWS / "library-list.yml").read_text(encoding="utf-8"))
        self.jobs = self.workflow["jobs"]

    def action(self, job: str) -> dict:
        return next(step for step in self.jobs[job]["steps"] if "dependency-submission" in step.get("uses", ""))

    def test_it_runs_on_main_only_and_after_every_change_of_a_library(self):
        # The key "on" is the word for true in YAML.
        self.assertEqual(["push"], list(self.workflow[True]))
        self.assertEqual(["main"], self.workflow[True]["push"]["branches"])
        self.assertIn("**gradle.lockfile", self.workflow[True]["push"]["paths"])

    def test_only_the_job_without_code_of_the_build_can_write(self):
        self.assertEqual({"contents": "read"}, self.workflow["permissions"])
        self.assertNotIn("permissions", self.jobs["list"])
        self.assertEqual({"contents": "write"}, self.jobs["submit"]["permissions"])
        self.assertEqual("list", self.jobs["submit"]["needs"])
        self.assertEqual([self.action("submit")], self.jobs["submit"]["steps"])
        self.assertEqual("generate-and-upload", self.action("list")["with"]["dependency-graph"])
        self.assertEqual("download-and-submit", self.action("submit")["with"]["dependency-graph"])

    def test_the_libraries_come_from_maven_central_so_that_github_knows_them_by_their_name(self):
        self.assertNotIn("./.github/actions/maven-mirror", [step.get("uses") for step in self.jobs["list"]["steps"]])

    def test_every_action_is_pinned_and_the_action_of_gradle_is_the_one_of_the_other_workflows(self):
        used = [step["uses"] for job in self.jobs.values() for step in job["steps"] if "uses" in step and not step["uses"].startswith("./")]
        for action in used:
            self.assertRegex(action, r"@[0-9a-f]{40}$")
        commits = {found for path in WORKFLOWS.glob("*.yml") for found in re.findall(r"gradle/actions/[\w-]+@(\S+)", path.read_text(encoding="utf-8"))}
        self.assertEqual(1, len(commits), "The actions of gradle/actions are one project, so they have one commit")

    def test_the_action_sends_nothing_to_another_service_and_keeps_no_cache(self):
        for job in ("list", "submit"):
            settings = self.action(job)["with"]
            self.assertIs(True, settings["cache-disabled"])
            self.assertEqual([], [name for name in settings if re.match("build-scan|develocity", name)])


if __name__ == "__main__":
    unittest.main()
