import fnmatch
import itertools
import pathlib
import re
import unittest

import yaml

import check_limits

ROOT = pathlib.Path(__file__).resolve().parent.parent
WORKFLOWS = ROOT / ".github" / "workflows"
REQUIRED = [line.strip() for line in (ROOT / ".github" / "required-checks.txt").read_text(encoding="utf-8").splitlines() if line.strip()]
# What an expression of a workflow gives in the run of a pull request. Every other value is not known before the run.
KNOWN = {"always()": "True", "github.workflow": None, "github.event_name": "'pull_request'"}
WORD = re.compile(r"'[^']*'|&&|\|\||==|!=|!|[()]|[\w.-]+(?:\(\))?")
# The output of a job that the job needs is not known before the run. A condition may ask about it when it is true for every value.
OUTPUT = re.compile(r"needs\.[\w-]+\.outputs\.[\w-]+")
OTHER_VALUE = "'a value that the condition does not name'"


def events(workflow: dict) -> list[str]:
    """The events that start a workflow. The key "on" is the word for true in YAML."""
    found = workflow.get("on", workflow.get(True))
    return [found] if isinstance(found, str) else list(found)


def jobs_of_a_pull_request() -> list[tuple[str, dict, dict]]:
    """The jobs that a pull request starts, as the name of the file, the workflow and the job."""
    found = []
    for path in sorted(WORKFLOWS.glob("*.yml")):
        workflow = yaml.safe_load(path.read_text(encoding="utf-8"))
        if "pull_request" in events(workflow):
            found += [(path.name, workflow, {"key": key, **job}) for key, job in workflow["jobs"].items()]
    return found


def pattern_of(job: dict) -> str:
    """The name that a job reports, with * for each expression."""
    return re.sub(r"\$\{\{.*?\}\}", "*", str(job.get("name") or job["key"]))


def runs(condition: str | None, workflow: dict) -> bool:
    """Whether a condition is true in every pull request. A condition with a value that is not known before the run is not, unless the value is
    the output of a needed job and the condition is true for each text that it compares the output with and for any other text."""
    if condition is None:
        return True
    text = re.sub(r"^\s*\$\{\{|\}\}\s*$", "", str(condition)).strip()
    known = {**KNOWN, "github.workflow": repr(workflow["name"])}
    words = {"&&": "and", "||": "or", "==": "==", "!=": "!=", "!": "not", "(": "(", ")": ")"}
    if WORD.sub("", text).strip():
        return False
    found = WORD.findall(text)
    texts = sorted({word for word in found if word.startswith("'")})
    outputs = sorted({word for word in found if not word.startswith("'") and word not in words and word not in known})
    if not all(OUTPUT.fullmatch(word) for word in outputs):
        return False
    for values in itertools.product([*texts, OTHER_VALUE], repeat=len(outputs)):
        chosen = dict(zip(outputs, values))
        python = [word if word.startswith("'") else words.get(word) or known.get(word) or chosen[word] for word in found]
        # Every word is one of the lists above or a string without a quote in it.
        if not eval(" ".join(python), {"__builtins__": {}}):  # noqa: S307
            return False
    return True


class RequiredJobs(unittest.TestCase):
    """The ruleset of main knows a check by its name alone. It takes the check from any job that reports the name, and it counts a job that was skipped as
    passed. So a required name belongs to one job, and that job runs in every pull request and fails when one of its steps fails."""

    def test_the_conditions_are_read_as_github_reads_them(self):
        workflow = {"name": "Check"}
        for condition in (None, "always()", "github.workflow == 'Check'", "always() && github.workflow == 'Check'", "github.event_name == 'pull_request'",
                          "github.workflow == 'Check' && github.event_name != 'push'", "${{ github.event_name == 'push' || always() }}",
                          "${{ always() && !(github.event_name == 'push' && needs.device-decision.outputs.device_tests == 'skip') }}",
                          "needs.list.outputs.count == '0' || needs.list.outputs.count != '0'"):
            self.assertTrue(runs(condition, workflow), condition)
        for condition in ("false", "github.workflow == 'Checks'", "github.event_name == 'push'", "!always()", "github.actor == 'someone'", "github.head_ref != 'fast'",
                          "${{ !contains(github.event.pull_request.labels.*.name, 'skip') }}", "always() && github.event_name != 'pull_request'",
                          "${{ always() && needs.device-decision.outputs.device_tests != 'skip' }}", "needs.list.outputs.count == '0'",
                          "!(github.event_name == 'pull_request')", "github.event.inputs.fast != 'yes'"):
            self.assertFalse(runs(condition, workflow), condition)

    def test_each_required_check_is_reported_by_one_job(self):
        for name in REQUIRED:
            found = [f"{file}:{job['key']}" for file, _, job in jobs_of_a_pull_request() if fnmatch.fnmatchcase(name, pattern_of(job))]
            self.assertEqual(1, len(found), f"The check {name} is reported by {found or 'no job'}. The ruleset takes it from any job with this name.")

    def test_a_required_job_runs_in_every_pull_request(self):
        for file, workflow, job in jobs_of_a_pull_request():
            if not fnmatch.filter(REQUIRED, pattern_of(job)):
                continue
            where = f"{file}:{job['key']}"
            self.assertTrue(runs(job.get("if"), workflow), f"{where} can be skipped, and the ruleset counts a skipped job as passed: {job.get('if')}")
            if "needs" in job:
                # A job is skipped when a job that it needs has failed.
                self.assertIn("always()", str(job.get("if")), f"{where} is skipped when a job that it needs fails")

    def test_a_job_fails_when_a_step_fails(self):
        for file, _, job in jobs_of_a_pull_request():
            where = f"{file}:{job['key']}"
            for part in [job, *job["steps"]]:
                self.assertNotIn("continue-on-error", part, f"{where} passes when {part.get('name', 'the job')} fails")
            for step in job["steps"]:
                self.assertNotRegex(str(step.get("run", "")), r"\|\|\s*(true|:)|set \+e", f"{where}: {step.get('name')}")

    def test_the_name_of_a_job_does_not_look_like_the_name_of_another_one(self):
        # The check of the times takes the part after the last slash for the name, because GitHub writes the name of a calling job in front of it.
        for file, _, job in jobs_of_a_pull_request():
            self.assertNotIn("/", pattern_of(job), f"{file}:{job['key']}")

    def test_no_workflow_of_a_pull_request_can_write_the_result_of_a_check_itself(self):
        for file, workflow, job in jobs_of_a_pull_request():
            for permissions in (workflow.get("permissions"), job.get("permissions")):
                self.assertNotEqual("write-all", permissions, file)
                for scope in ("statuses", "checks"):
                    self.assertNotEqual("write", (permissions or {}).get(scope), f"{file}:{job['key']} may write a check under any name")
            self.assertIn("permissions", workflow, f"{file} has the permissions that the repository gives a workflow without its own")

    def test_a_change_of_these_tests_is_a_change_of_the_checks(self):
        self.assertTrue(any(fnmatch.fnmatchcase("scripts/test_required_jobs.py", pattern) for pattern in check_limits.GATES))


if __name__ == "__main__":
    unittest.main()
