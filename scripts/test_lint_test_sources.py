import pathlib
import re
import unittest
import xml.etree.ElementTree as ElementTree

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
LINT_XML = ROOT / "app" / "lint.xml"
APP_BUILD = ROOT / "app" / "build.gradle.kts"
CHECK = ROOT / ".github" / "workflows" / "check.yml"


class LintOfTestSources(unittest.TestCase):
    """The device tests run on Android 10 as well, and a call of a later version of Android in them ends in a NoSuchMethodError there. Lint finds such calls
    (NewApi), but it checks the test sources with a short list of checks only. app/lint.xml adds NewApi to that list, and the job "Build and lint" runs the lint of the app."""

    def test_new_api_is_checked_in_the_test_sources(self):
        self.assertTrue(LINT_XML.exists(), "app/lint.xml is missing, so NewApi is not checked in the test sources")
        issues = [issue for issue in ElementTree.parse(LINT_XML).getroot().iter("issue") if "NewApi" in issue.get("id", "").split(",")]
        self.assertEqual(1, len(issues), "app/lint.xml must name NewApi once")
        self.assertEqual("true", issues[0].get("tests"), "NewApi must be turned on for the test sources with tests=\"true\"")
        self.assertNotIn(issues[0].get("severity"), ("ignore", "informational", "warning"), "NewApi must stay an error")

    def test_the_test_sources_are_not_left_out_of_the_analysis(self):
        build = APP_BUILD.read_text(encoding="utf-8")
        self.assertIsNone(re.search(r"ignoreTestSources\s*=\s*true", build))
        self.assertIsNone(re.search(r"checkTestSources\s*=\s*false", build))
        self.assertIsNone(re.search(r"\bdisable\s*(\+=|=).*NewApi", build))

    def test_the_build_job_runs_the_lint_of_the_app(self):
        job = yaml.safe_load(CHECK.read_text(encoding="utf-8"))["jobs"]["build"]
        self.assertEqual("Build and lint", job["name"])
        commands = " ".join(step.get("run", "") for step in job["steps"])
        self.assertIn(":app:lintDebug", commands)


if __name__ == "__main__":
    unittest.main()
