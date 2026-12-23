import json
import pathlib
import re
import sys
import unittest

import yaml

FOLDER = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(FOLDER))
import changed_tests  # noqa: E402
import check_job_times  # noqa: E402

ROOT = FOLDER.parent
WORKFLOW = ROOT / ".github" / "workflows" / "new-tests.yml"
REQUIRED = ROOT / ".github" / "required-checks.txt"


def workflow() -> dict:
    return yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))


class NewTestsWorkflow(unittest.TestCase):
    """The workflow that runs the tests of a pull request many times is wired to the scripts that list them and judge the result."""

    def test_the_list_gives_every_output_that_the_other_jobs_read_and_no_other(self):
        jobs = workflow()["jobs"]
        plan = changed_tests.plan(changed_tests.Found({"core": {}, "app": {}, "lint-rules": {}, "device": {}}, [], [], []), 0)
        written = set(changed_tests.outputs(plan))
        self.assertEqual(written, set(jobs["list"]["outputs"]))
        read = set(re.findall(r"needs\.list\.outputs\.(\w+)", WORKFLOW.read_text(encoding="utf-8")))
        self.assertEqual(set(), read - written)

    def test_a_part_job_runs_only_for_its_kind_and_takes_its_parts_from_the_list(self):
        jobs = workflow()["jobs"]
        for key, kind in (("unit", "unit"), ("device", "device")):
            self.assertEqual("list", jobs[key]["needs"])
            self.assertEqual(f"needs.list.outputs.{kind}_count != '0'", jobs[key]["if"])
            self.assertEqual({"part": f"${{{{ fromJSON(needs.list.outputs.{kind}_parts) }}}}"}, jobs[key]["strategy"]["matrix"])
        self.assertEqual("needs.list.outputs.device_count != '0'", jobs["build"]["if"])

    def test_a_long_list_runs_some_parts_at_a_time(self):
        """A change of a helper that every test uses lists every test. Its parts are more than the account has runners, so they take turns, and the
        first one that fails ends the others."""
        jobs = workflow()["jobs"]
        for key in ("unit", "device"):
            self.assertEqual(changed_tests.PARTS_AT_A_TIME, jobs[key]["strategy"]["max-parallel"])
            self.assertIs(True, jobs[key]["strategy"]["fail-fast"])
        # The account runs 40 jobs at a time, and the checks of the same pull request need runners too.
        self.assertLessEqual(2 * changed_tests.PARTS_AT_A_TIME, 32)
        # GitHub starts at most 256 jobs for one job of a workflow.
        self.assertLessEqual(changed_tests.PARTS_AT_A_TIME, changed_tests.MAX_PARTS)
        self.assertLessEqual(changed_tests.MAX_PARTS, 256)

    def test_the_job_that_the_ruleset_waits_for_runs_always_and_waits_for_every_other_job(self):
        jobs = workflow()["jobs"]
        self.assertEqual("New tests, many runs", jobs["result"]["name"])
        self.assertEqual("always()", jobs["result"]["if"])
        self.assertEqual(sorted(key for key in jobs if key != "result"), sorted(jobs["result"]["needs"]))
        steps = jobs["result"]["steps"]
        self.assertIn("scripts/new_tests_result.py", str(steps))
        # The times are checked also when the parts failed.
        times = [step for step in steps if "check_job_times.py" in step.get("run", "")]
        self.assertEqual(["always()"], [step["if"] for step in times])
        self.assertEqual("New tests, many runs", times[0]["env"]["TIMES_JOB"])
        self.assertEqual("actions: read", ", ".join(f"{key}: {value}" for key, value in jobs["result"]["permissions"].items() if key != "contents"))

    def test_every_job_has_a_time_budget_and_the_workflow_has_one_for_its_whole_run(self):
        budgets = json.loads((ROOT / ".github" / "time-budgets.json").read_text(encoding="utf-8"))
        for job in workflow()["jobs"].values():
            name = re.sub(r"\$\{\{[^}]*\}\}", "7", job["name"])
            self.assertIsNotNone(check_job_times.budget_of(name, budgets), f"The job '{name}' has no time budget")
        self.assertIn(workflow()["name"], budgets["workflows"])
        # A device part waits for the build job as the parts of the checks do, and the budgets say which job that is.
        pattern = "New tests, many runs, Android * part * of *"
        self.assertEqual("New tests, build for device tests", budgets["waits_for"][pattern])
        self.assertEqual(workflow()["jobs"]["build"]["name"], budgets["waits_for"][pattern])

    def test_the_jobs_only_read_and_every_action_is_pinned_by_its_commit(self):
        text = WORKFLOW.read_text(encoding="utf-8")
        loaded = workflow()
        asked = dict(loaded.get("permissions") or {})
        for job in loaded["jobs"].values():
            asked.update(job.get("permissions") or {})
        self.assertEqual({"contents": "read", "actions": "read"}, asked)
        for used in re.findall(r"uses: (\S+)", text):
            self.assertTrue(used.startswith("./") or re.fullmatch(r".+@[0-9a-f]{40}", used), used)

    def test_no_text_of_the_event_reaches_a_shell_line(self):
        for job in workflow()["jobs"].values():
            for step in job["steps"]:
                self.assertNotIn("${{", step.get("run", ""), step.get("name"))

    def test_the_device_parts_run_the_tests_of_their_part_on_one_shard_and_the_unit_parts_run_the_script(self):
        jobs = workflow()["jobs"]
        run = [step for step in jobs["device"]["steps"] if step.get("name", "").startswith("Run each new or changed device test")][0]
        self.assertEqual("${{ fromJSON(needs.list.outputs.device_tests)[format('{0}', matrix.part)] }}", run["env"]["REPEAT_TESTS"])
        self.assertEqual("${{ needs.list.outputs.device_runs }}", run["env"]["REPEAT_RUNS"])
        self.assertIn("scripts/run_device_tests.sh ${{ needs.list.outputs.api }} 1", run["with"]["script"])
        # The screen of the run, on the device that can take the screens of the nightly run.
        self.assertEqual("${{ needs.list.outputs.screen }}", run["env"]["SCREEN"])
        nightly = yaml.safe_load((ROOT / ".github" / "workflows" / "nightly.yml").read_text(encoding="utf-8"))["jobs"]["device"]["steps"]
        self.assertEqual([step["with"]["profile"] for step in nightly if "profile" in step.get("with", {})], [run["with"]["profile"]])
        unit = [step for step in jobs["unit"]["steps"] if "repeat_unit_tests.sh" in step.get("run", "")][0]
        self.assertEqual("${{ fromJSON(needs.list.outputs.unit_tests)[format('{0}', matrix.part)] }}", unit["env"]["TESTS"])
        self.assertEqual("${{ needs.list.outputs.unit_runs }}", unit["env"]["REPEAT_RUNS"])

    def test_the_pull_request_runs_the_list_with_its_base_and_its_number_and_a_run_by_hand_takes_a_base(self):
        loaded = workflow()
        self.assertIn("pull_request", loaded[True])
        self.assertEqual(["api", "base", "screen"], sorted(loaded[True]["workflow_dispatch"]["inputs"]))
        step = [step for step in loaded["jobs"]["list"]["steps"] if step.get("id") == "list"][0]
        self.assertEqual("${{ github.event.pull_request.base.sha }}", step["env"]["BASE_SHA"])
        self.assertIn("${{ github.event.pull_request.number || github.run_number }}", step["env"]["NUMBER"])
        self.assertIn("scripts/changed_tests.py", step["run"])
        self.assertIn('"$GITHUB_SHA"', step["run"])

    def test_the_job_that_the_ruleset_waits_for_is_a_required_check(self):
        self.assertIn("New tests, many runs", REQUIRED.read_text(encoding="utf-8").splitlines())


if __name__ == "__main__":
    unittest.main()
