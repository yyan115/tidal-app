import pathlib
import unittest

import yaml

WORKFLOW = pathlib.Path(__file__).resolve().parent.parent / ".github" / "workflows" / "release.yml"


class ReleaseWorkflow(unittest.TestCase):
    """The release workflow replaces a draft of the same version from an earlier run, and it never deletes a published release."""

    def setUp(self):
        jobs = yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))["jobs"]
        steps = [step for job in jobs.values() for step in job.get("steps") or []]
        self.create = next(step for step in steps if step.get("name") == "Create the draft")["run"]
        self.check = next(step for step in steps if step.get("name") == "Check the version")["run"]

    def test_only_a_draft_is_deleted(self):
        lines = [line.strip() for line in self.create.splitlines()]
        deletes = [index for index, line in enumerate(lines) if "gh release delete" in line]
        self.assertEqual(1, len(deletes))
        condition = lines[deletes[0] - 1]
        self.assertTrue(condition.startswith("if "), condition)
        self.assertIn("--json isDraft", condition)
        self.assertTrue(condition.endswith('= "true" ]; then'), condition)
        self.assertEqual("fi", lines[deletes[0] + 1])

    def test_the_draft_is_deleted_before_the_new_one_is_created(self):
        self.assertLess(self.create.index("gh release delete"), self.create.index("gh release create"))

    def test_no_tag_is_deleted(self):
        self.assertNotIn("--cleanup-tag", self.create)

    def test_a_published_version_stops_the_run_before_anything_is_built(self):
        self.assertIn("refs/tags/v$VERSION", self.check)
        self.assertIn("exit 1", self.check)

    def test_the_new_release_is_a_draft(self):
        self.assertIn("--draft", self.create)


if __name__ == "__main__":
    unittest.main()
