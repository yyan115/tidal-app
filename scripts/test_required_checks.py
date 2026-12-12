import itertools
import pathlib
import re
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
WORKFLOWS = ROOT / ".github" / "workflows"
REQUIRED = ROOT / ".github" / "required-checks.txt"


def lookup(values: dict, path: str):
    """A value of the matrix, such as api or screen.name."""
    value = values
    for part in path.split("."):
        value = value[part]
    return value


def job_names(workflow: pathlib.Path) -> set[str]:
    """The names of the checks that a workflow reports, with the matrix of each job written out."""
    names = set()
    for job in (yaml.safe_load(workflow.read_text(encoding="utf-8")).get("jobs") or {}).values():
        name = str(job.get("name", ""))
        matrix = (job.get("strategy") or {}).get("matrix") or {}
        keys = [key for key, values in matrix.items() if isinstance(values, list) and key not in ("include", "exclude")]
        if not keys:
            names.add(name)
            continue
        for combination in itertools.product(*(matrix[key] for key in keys)):
            values = dict(zip(keys, combination))
            names.add(re.sub(r"\$\{\{\s*matrix\.([\w.]+)\s*\}\}", lambda m: str(lookup(values, m.group(1))), name))
    return names


class RequiredChecks(unittest.TestCase):
    """The ruleset "Protect main" waits for checks by name. A job that is renamed in a workflow would leave the ruleset waiting for a check that never comes,
    and nothing could be merged. The names that the ruleset requires are kept in .github/required-checks.txt, and this test holds them against the workflows."""

    def test_every_required_check_is_reported_by_a_job(self):
        reported = set().union(*(job_names(path) for path in WORKFLOWS.glob("*.yml")))
        required = [line.strip() for line in REQUIRED.read_text(encoding="utf-8").splitlines() if line.strip()]
        self.assertTrue(required)
        missing = [name for name in required if name not in reported]
        self.assertEqual([], missing, f"No job reports these required checks. Change the ruleset together with the workflow: {missing}")

    def test_the_device_check_of_the_ruleset_fails_when_a_part_fails(self):
        jobs = yaml.safe_load((WORKFLOWS / "check.yml").read_text(encoding="utf-8"))["jobs"]
        result = next(job for job in jobs.values() if job.get("name") == "Device tests")
        # A ruleset counts a skipped job as passed, and a job is skipped when a job that it needs has failed. So the job must always run.
        self.assertEqual("always()", result["if"])
        self.assertEqual("device", result["needs"])
        steps = str(result["steps"])
        self.assertIn("needs.device.result", steps)
        self.assertIn('[ "$RESULT" = success ]', steps)

    def test_every_android_version_of_the_checks_runs_every_part_of_the_device_tests(self):
        device = yaml.safe_load((WORKFLOWS / "check.yml").read_text(encoding="utf-8"))["jobs"]["device"]
        matrix = device["strategy"]["matrix"]
        self.assertEqual([29, 33, 36, "37.0"], matrix["api"])
        self.assertNotIn("exclude", matrix)
        parts = matrix["part"]
        self.assertEqual(list(range(1, len(parts) + 1)), parts)
        # The number of shards that the script is given is the number of parts of the matrix, so that no shard is left out.
        self.assertIn(f"scripts/run_device_tests.sh ${{{{ matrix.api }}}} {len(parts)} ${{{{ matrix.part }}}}", str(device["steps"]))
        self.assertIn(f"part ${{{{ matrix.part }}}} of {len(parts)}", device["name"])

    def test_the_nightly_run_is_not_a_required_check(self):
        required = REQUIRED.read_text(encoding="utf-8")
        self.assertNotIn("Nightly", required)
        self.assertFalse([name for name in job_names(WORKFLOWS / "nightly.yml") if name in required.splitlines()])

    def test_the_nightly_run_covers_every_android_version_and_five_sizes(self):
        nightly = yaml.safe_load((WORKFLOWS / "nightly.yml").read_text(encoding="utf-8"))
        matrix = nightly["jobs"]["device"]["strategy"]["matrix"]
        # Android 10 to Android 16 by their level, and Android 17 by the name of its system image, which carries a minor version.
        self.assertEqual([*range(29, 37), "37.0"], sorted(matrix["api"], key=float))
        self.assertEqual(5, len(matrix["screen"]))
        self.assertEqual(45, len(job_names(WORKFLOWS / "nightly.yml")))


if __name__ == "__main__":
    unittest.main()
