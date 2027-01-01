import json
import pathlib
import re
import sys
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
import check_limits  # noqa: E402
import coverage_of_the_app_tests as coverage  # noqa: E402

MODULES = {"core": ":core:test", "app": ":app:testDebugUnitTest"}
# The folders of the reports of the coverage that the parts of the unit tests upload.
REPORTS = ("core/build/reports/kover/", "app/build/reports/kover/")


def test_jobs() -> dict:
    return yaml.safe_load((ROOT / ".github" / "workflows" / "check.yml").read_text(encoding="utf-8"))["jobs"]


def commands_of(part: int) -> list[str]:
    """The gradle commands that the part of this number alone runs, in their order."""
    steps = test_jobs()["unit-test-parts"]["steps"]
    return [str(step["run"]) for step in steps if "gradle_with_retry.sh" in str(step.get("run", "")) and step.get("if") == f"matrix.part == {part}"]


def registry() -> dict:
    entries = json.loads((ROOT / ".github" / "limits.json").read_text(encoding="utf-8"))["limits"]
    return {entry["file"]: entry for entry in entries if "minBound" in entry.get("pattern", "")}


class CoverageFloor(unittest.TestCase):
    """Kover measures the share of lines that the unit tests of each module run, and a pull request that brings it under the floor fails."""

    def test_the_fourth_part_of_the_unit_tests_checks_the_floors_on_the_coverage_of_the_three_parts_of_the_app(self):
        jobs = test_jobs()
        self.assertEqual("Unit tests", jobs["unit-tests"]["name"])
        self.assertEqual("Unit tests, part ${{ matrix.part }} of 4", jobs["unit-test-parts"]["name"])
        self.assertEqual({"part": [1, 2, 3, 4]}, jobs["unit-test-parts"]["strategy"]["matrix"])
        steps = jobs["unit-test-parts"]["steps"]
        runs = {step["name"]: step for step in steps if "run" in step}
        half = runs["Run a third of the unit tests of the app"]
        self.assertEqual(("matrix.part != 4", "scripts/gradle_with_retry.sh --no-daemon --max-workers=4 :app:testDebugUnitTest -PunitTestPart=${{ matrix.part }}"),
                         (half["if"], half["run"]))
        handed = next(step for step in steps if str(step.get("with", {}).get("name", "")).startswith(coverage.ARTIFACT.format("")))
        self.assertEqual(coverage.ARTIFACT.format("${{ matrix.part }}"), handed["with"]["name"])
        self.assertEqual(("matrix.part != 4", "error"), (handed["if"], handed["with"]["if-no-files-found"]))
        self.assertTrue(handed["with"]["path"].endswith("/" + coverage.REPORT))
        core = commands_of(4)
        takes = next(step for step in steps if "coverage_of_the_app_tests.py" in step.get("run", ""))
        self.assertEqual(("matrix.part == 4", "python3 scripts/coverage_of_the_app_tests.py app/build/app-parts"), (takes["if"], takes["run"]))
        tests, floors = core[0].split(), core[1].split()
        for task in (":core:test", ":lint-rules:test", ":core:koverHtmlReport", ":core:koverXmlReport", ":core:koverVerify"):
            self.assertIn(task, tests)
        for task in (":app:koverHtmlReportDebug", ":app:koverXmlReportDebug", ":app:koverVerifyDebug"):
            self.assertIn(task, floors)
        # The tests of the app ran in the first three parts. Their reports are named one by one, so that none is left out.
        self.assertEqual(":app:testDebugUnitTest", floors[floors.index("-x") + 1])
        reports = ",".join(f"build/app-parts/part-{part}/{coverage.REPORT}" for part in coverage.PARTS)
        self.assertIn(f"-PcoverageOfTheAppTests={reports}", floors)
        # The floor is checked after the reports of all three are there.
        self.assertLess(steps.index(takes), steps.index(next(step for step in steps if step.get("run") == core[1])))
        uploads = [step for step in steps if str(step.get("uses", "")).startswith("actions/upload-artifact@") and step.get("if") == "always()"]
        self.assertEqual(1, len(uploads))
        for folder in REPORTS:
            self.assertIn(folder, uploads[0]["with"]["path"].split())

    def test_the_one_check_of_the_unit_tests_fails_unless_every_part_passed(self):
        job = test_jobs()["unit-tests"]
        self.assertEqual(["stack", "unit-test-parts"], job["needs"])
        self.assertEqual("${{ always() && needs.stack.outputs.full_run != 'skip' }}", job["if"])
        self.assertEqual([("${{ needs.unit-test-parts.result }}", 'test "$RESULT" = success')], [(step["env"]["RESULT"], step["run"]) for step in job["steps"]])
        self.assertIs(False, test_jobs()["unit-test-parts"]["strategy"]["fail-fast"])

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
