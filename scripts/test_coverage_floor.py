import json
import pathlib
import re
import sys
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
import check_limits  # noqa: E402

MODULES = {"core": ":core:test", "app": ":app:testDebugUnitTest"}
# What the job of the unit tests must run for each module, and the folders of the reports that it uploads.
TASKS = (":core:koverHtmlReport", ":core:koverXmlReport", ":core:koverVerify",
         ":app:koverHtmlReportDebug", ":app:koverXmlReportDebug", ":app:koverVerifyDebug")
REPORTS = ("core/build/reports/kover/", "app/build/reports/kover/")


def test_job() -> dict:
    return yaml.safe_load((ROOT / ".github" / "workflows" / "check.yml").read_text(encoding="utf-8"))["jobs"]["unit-tests"]


def registry() -> dict:
    entries = json.loads((ROOT / ".github" / "limits.json").read_text(encoding="utf-8"))["limits"]
    return {entry["file"]: entry for entry in entries if "minBound" in entry.get("pattern", "")}


class CoverageFloor(unittest.TestCase):
    """Kover measures the share of lines that the unit tests of each module run, and a pull request that brings it under the floor fails."""

    def test_the_job_of_the_unit_tests_makes_the_reports_and_checks_the_floors(self):
        self.assertEqual("Unit tests", test_job()["name"])
        steps = test_job()["steps"]
        commands = [str(step.get("run", "")) for step in steps if "gradle_with_retry.sh" in str(step.get("run", ""))]
        self.assertEqual(1, len(commands))
        for task in TASKS + tuple(MODULES.values()):
            self.assertIn(task, commands[0].split())
        uploads = [step for step in steps if str(step.get("uses", "")).startswith("actions/upload-artifact@")]
        self.assertEqual(1, len(uploads))
        for folder in REPORTS:
            self.assertIn(folder, uploads[0]["with"]["path"].split())

    def test_each_module_has_a_floor_that_is_in_the_registry_and_may_only_go_up(self):
        entries = registry()
        self.assertEqual({"core/build.gradle.kts", "app/build.gradle.kts"}, set(entries))
        for module in MODULES:
            file = f"{module}/build.gradle.kts"
            text = (ROOT / file).read_text(encoding="utf-8")
            self.assertIn("alias(libs.plugins.kover)", text, module)
            self.assertEqual("up", entries[file]["direction"], module)
            found = check_limits.values(entries[file], text)
            self.assertEqual(1, len(found), module)
            floor = int(found[()])
            self.assertGreater(floor, 0, f"{module} has a floor of {floor}")
            # The floor counts lines and the share of covered lines, whatever the defaults of the next version of Kover are.
            self.assertRegex(text, rf"minBound\({floor}, CoverageUnit\.LINE, AggregationType\.COVERED_PERCENTAGE\)")

    def test_only_generated_code_is_left_out_and_every_exclusion_has_a_reason(self):
        for module in MODULES:
            lines = (ROOT / module / "build.gradle.kts").read_text(encoding="utf-8").splitlines()
            for number, line in enumerate(lines):
                if re.search(r"\bclasses\(|\bannotatedBy\(|\bpackages\(|\bprojects\(", line) and "dependencies" not in line:
                    self.assertTrue(lines[number - 1].lstrip().startswith("//"), f"{module}: line {number + 1} leaves code out without a reason")
                    self.assertIn("BuildConfig", line, f"{module}: only the generated BuildConfig is left out")


if __name__ == "__main__":
    unittest.main()
