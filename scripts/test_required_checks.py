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
    """The names of the checks that a workflow reports, with the matrix of each job written out. The name of a full run has an expression that is empty there."""
    names = set()
    for job in (yaml.safe_load(workflow.read_text(encoding="utf-8")).get("jobs") or {}).values():
        name = re.sub(r"\$\{\{ github\.event_name .*?\}\}$", "", str(job.get("name", "")))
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

    def test_the_device_check_of_a_version_fails_when_a_part_fails(self):
        jobs = yaml.safe_load((WORKFLOWS / "check.yml").read_text(encoding="utf-8"))["jobs"]
        device, result = jobs["device"], jobs["device-result"]
        self.assertEqual("Android ${{ matrix.api }} device tests", result["name"])
        # A ruleset counts a skipped job as passed, and a job is skipped when a job that it needs has failed. So the job must always run, also in a pull request that
        # left the device tests out. The one exception is a push to main, where no ruleset waits for a check. scripts/test_device_tests_of_main.py holds that no
        # other event leaves the job out.
        self.assertEqual("${{ always() && !(github.event_name == 'push' && needs.device-decision.outputs.device_tests == 'skip') }}", result["if"])
        self.assertEqual(["stack", "device", "device-decision"], result["needs"])
        self.assertFalse(result["strategy"]["fail-fast"])
        # Each version of the device tests has its check, and the check counts the parts that the version runs in.
        self.assertEqual(device["strategy"]["matrix"]["api"], result["strategy"]["matrix"]["api"])
        parts = len(device["strategy"]["matrix"]["part"])
        self.assertIn(f"scripts/device_result.sh ${{{{ matrix.api }}}} {parts}", str(result["steps"]))
        self.assertEqual("read", result["permissions"]["actions"])

    def test_a_workflow_that_calls_the_checks_gives_them_every_permission_that_their_jobs_ask_for(self):
        # A called workflow gets no permission that the calling job does not have, and the run does not start when one is missing.
        checks = yaml.safe_load((WORKFLOWS / "check.yml").read_text(encoding="utf-8"))
        asked = dict(checks.get("permissions") or {})
        for job in checks["jobs"].values():
            asked.update(job.get("permissions") or {})
        self.assertEqual({"contents": "read", "actions": "read", "checks": "read", "pull-requests": "read"}, asked, "The checks only read")
        callers = []
        for path in WORKFLOWS.glob("*.yml"):
            for name, job in (yaml.safe_load(path.read_text(encoding="utf-8")).get("jobs") or {}).items():
                if str(job.get("uses", "")).endswith("/check.yml"):
                    callers.append(f"{path.name}:{name}")
                    self.assertEqual(asked, job.get("permissions"), f"{path.name}:{name}")
        self.assertEqual(["release.yml:check"], callers)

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
        self.assertEqual(45, len([name for name in job_names(WORKFLOWS / "nightly.yml") if re.match(r"Android [\d.]+, ", name)]))

    def test_the_nightly_run_downloads_every_song_of_every_size_of_the_queue(self):
        nightly = yaml.safe_load((WORKFLOWS / "nightly.yml").read_text(encoding="utf-8"))
        run = nightly["jobs"]["large-queues"]["strategy"]["matrix"]["songs"]
        listed = sorted(int(size) for entry in run for size in entry["sizes"].split(","))
        # The sizes of the test itself, without the smallest one, which the checks of a pull request download in full.
        source = (ROOT / "app/src/androidTest/kotlin/io/github/yyan115/opentune/DownloadScaleTest.kt").read_text(encoding="utf-8")
        sizes = [int(size.replace("_", "")) for size in re.search(r"fun sizes\(\) = listOf\(([\d_, ]+)\)", source).group(1).split(",")]
        self.assertEqual(sorted(sizes)[1:], listed)


if __name__ == "__main__":
    unittest.main()
