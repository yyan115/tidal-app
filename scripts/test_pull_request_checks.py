import pathlib
import re
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
WORKFLOW = ROOT / ".github" / "workflows" / "check.yml"


class PullRequestChecks(unittest.TestCase):
    """The checks of a pull request that compare it with its base run as steps of the job Release scripts, and a step that is removed from the
    workflow leaves a pull request without the check."""

    def setUp(self):
        self.steps = yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))["jobs"]["scripts"]["steps"]

    def step_of(self, script: str) -> dict:
        found = [step for step in self.steps if script in step.get("run", "")]
        self.assertEqual(1, len(found), f"The job Release scripts has {len(found)} steps that run {script}, and it needs one.")
        return found[0]

    def check_step(self, script: str, name: str, arguments: str, variables: tuple[str, ...], fetched: str, base_judges: bool = True) -> None:
        step = self.step_of(script)
        self.assertEqual(name, step["name"])
        # Only a pull request has a base. The other events have nothing to compare with.
        self.assertEqual("github.event_name == 'pull_request'", step["if"])
        expressions = {"BASE_SHA": "${{ github.event.pull_request.base.sha }}", "HEAD_SHA": "${{ github.event.pull_request.head.sha }}",
                       "MERGED_SHA": "${{ github.sha }}", "BRANCH": "${{ github.head_ref }}"}
        self.assertEqual({key: expressions[key] for key in variables}, step["env"])
        run = step["run"]
        # The text of the event, such as the name of a branch, is never part of the shell line.
        self.assertNotIn("${{", run)
        # The commits that the script cannot find in the checkout are fetched in the step itself, from the origin that the checkout left, before
        # the script reads them. The merge is the commit that the job has checked out.
        fetch = run.index(f"git fetch --no-tags --filter=blob:none origin {fetched}")
        self.assertLess(fetch, run.index(f"python3 {script} {arguments}"))
        # The script of the base judges the change after the script of the change, so that a change of the script does not judge itself. It has no
        # summary, or the page of the run would show everything twice.
        copy = f'"$RUNNER_TEMP/{script.rpartition("/")[2]}"'
        lines = [line.strip() for line in run.strip().splitlines()]
        if base_judges:
            self.assertEqual([f"python3 {script} {arguments}", f'git show "$BASE_SHA:{script}" > {copy}', f"GITHUB_STEP_SUMMARY='' python3 {copy} {arguments}"], lines[-3:])
            self.assertEqual(4, len(lines))
        else:
            self.assertEqual(f"python3 {script} {arguments}", lines[-1])
            self.assertEqual(2, len(lines))
        # The steps come after the checkout of the job.
        self.assertTrue(self.steps[0]["uses"].startswith("actions/checkout@"))
        self.assertIn(step, self.steps[1:])

    def test_the_size_of_the_change_is_checked_for_a_pull_request(self):
        self.check_step("scripts/check_change_size.py", "Check the size of the change", '"$BASE_SHA" "$HEAD_SHA" "$MERGED_SHA" "$BRANCH"',
                        ("BASE_SHA", "HEAD_SHA", "MERGED_SHA", "BRANCH"), '"$BASE_SHA" "$HEAD_SHA"')

    def test_the_size_of_the_change_is_read_from_the_commit_that_the_job_checked_out(self):
        self.assertEqual("${{ github.sha }}", self.step_of("scripts/check_change_size.py")["env"]["MERGED_SHA"])

    def test_the_limits_are_checked_for_a_pull_request(self):
        self.check_step("scripts/check_limits.py", "Check that no limit is loosened", '"$BASE_SHA" "$MERGED_SHA"', ("BASE_SHA", "MERGED_SHA"), '"$BASE_SHA"')

    def test_the_limits_are_read_from_the_commit_that_the_job_checked_out(self):
        self.assertEqual("${{ github.sha }}", self.step_of("scripts/check_limits.py")["env"]["MERGED_SHA"])

    def test_the_fixes_are_checked_for_a_pull_request(self):
        # The script of the fixes reads another script of the repository, so a copy of it does not run alone, and only the script of the change judges.
        # A pull request that changes it is named by the warning about the files of the checks.
        self.check_step("scripts/check_fixes.py", "Check that every fix has a test of the kind of its fault", '"$BASE_SHA"', ("BASE_SHA",), '"$BASE_SHA"',
                        base_judges=False)

    def test_the_steps_have_no_way_to_continue_after_a_failure(self):
        for script in ("scripts/check_change_size.py", "scripts/check_fixes.py", "scripts/check_limits.py"):
            step = self.step_of(script)
            self.assertNotIn("continue-on-error", step)
            self.assertNotIn("||", step["run"])
            self.assertNotIn("set +e", step["run"])
            # The shell of a step without one ends it at the first command that fails.
            self.assertNotIn("shell", step)

    def test_the_scripts_that_judge_a_change_run_from_a_copy_outside_of_the_repository(self):
        # The copy of the base stands alone in a temporary folder, so the script may not import another script of the repository.
        scripts = {path.stem for path in (ROOT / "scripts").glob("*.py")}
        for script in ("scripts/check_change_size.py", "scripts/check_limits.py"):
            imported = set(re.findall(r"^\s*(?:import|from)\s+(\w+)", (ROOT / script).read_text(encoding="utf-8"), re.MULTILINE))
            self.assertEqual(set(), imported & scripts, script)

    def test_the_times_are_checked_with_the_budgets_of_the_repository_and_nothing_goes_on_after_a_failure(self):
        jobs = yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))["jobs"]
        steps = [step for step in jobs["budgets"]["steps"] if "check_job_times" in step.get("run", "")]
        self.assertEqual(["python3 scripts/check_job_times.py"], [step["run"].strip() for step in steps], "Another file of budgets, or of jobs, is not read")
        self.assertNotIn("if", steps[0])
        tests = [line.strip() for step in jobs["device"]["steps"] for line in str((step.get("with") or {}).get("script", "")).splitlines() if "check_test_times" in line]
        self.assertEqual(["python3 scripts/check_test_times.py shard-results"], tests)


if __name__ == "__main__":
    unittest.main()
