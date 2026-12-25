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
# The condition of a slow job. A run leaves it out when the place in the stack says skip, and a run that is cancelled leaves it out when it has not started.
# The jobs of the pictures ask for the answer about the pictures, which says skip in fewer runs.
SLOW = re.compile(r"\$\{\{ (?:!cancelled\(\)|always\(\)) && (?:(.+) && )?needs\.stack\.outputs\.(full_run|pictures) != 'skip' \}\}")
# The jobs that every pull request runs, also below the top of a stack: they judge the change itself, or they answer for the jobs that were left out.
ALWAYS = {"stack", "device-decision", "nightly-state", "scripts", "regression", "device-result", "full-run"}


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


def slow(job: dict, workflow: dict) -> bool:
    """Whether a job is left out below the top of a stack and in no other pull request."""
    found = SLOW.fullmatch(str(job.get("if")))
    return bool(found) and "stack" in job["needs"] and runs(found.group(1), workflow)


class RequiredJobs(unittest.TestCase):
    """The ruleset of main knows a check by its name alone. It takes the check from any job that reports the name, and it counts a job that was skipped as
    passed. So a required name belongs to one job, and that job runs in every pull request and fails when one of its steps fails. The one exception are the
    slow jobs, which a pull request below the top of a stack leaves out. The check Full run stands for them."""

    def setUp(self):
        self.checks = yaml.safe_load((WORKFLOWS / "check.yml").read_text(encoding="utf-8"))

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
            if file == "check.yml" and slow(job, workflow):
                # The check Full run fails unless this job passed.
                self.assertIn(job["key"], [*self.checks["jobs"]["full-run"]["needs"], "budgets"], where)
                continue
            self.assertTrue(runs(job.get("if"), workflow), f"{where} can be skipped, and the ruleset counts a skipped job as passed: {job.get('if')}")
            if "needs" in job:
                # A job is skipped when a job that it needs has failed.
                self.assertIn("always()", str(job.get("if")), f"{where} is skipped when a job that it needs fails")

    def test_the_condition_of_a_slow_job_is_read_as_github_reads_it(self):
        for condition, needs in (("${{ !cancelled() && needs.stack.outputs.full_run != 'skip' }}", "stack"),
                                 ("${{ always() && github.workflow == 'Check' && needs.stack.outputs.full_run != 'skip' }}", ["stack", "device"])):
            self.assertTrue(slow({"if": condition, "needs": needs}, self.checks), condition)
            self.assertFalse(slow({"if": condition, "needs": ["device"]}, self.checks), "The output of a job that is not needed is empty")
        for condition in (None, "always()", "needs.stack.outputs.full_run != 'skip'", "${{ !cancelled() && needs.stack.outputs.full_run == 'run' }}",
                          "${{ !cancelled() && github.actor == 'someone' && needs.stack.outputs.full_run != 'skip' }}",
                          "${{ !cancelled() && github.event_name == 'push' && needs.stack.outputs.full_run != 'skip' }}"):
            self.assertFalse(slow({"if": condition, "needs": "stack"}, self.checks), condition)

    def test_every_job_of_the_checks_is_a_slow_one_or_runs_in_every_pull_request(self):
        # A new job is put into one of the two groups with this test. A slow job without the condition would run once for each pull request of a stack.
        jobs = {key: {"key": key, **job} for key, job in self.checks["jobs"].items()}
        left_out = {key for key, job in jobs.items() if slow(job, self.checks) or key == "device"}
        self.assertIn("needs.stack.outputs.full_run != 'skip'", jobs["device"]["if"])
        self.assertEqual(set(jobs), left_out | ALWAYS)
        self.assertEqual(set(), left_out & ALWAYS)
        asked = {key: found.group(2) for key in left_out if (found := SLOW.fullmatch(str(jobs[key].get("if"))))}
        self.assertEqual({"pictures", "pictures-result"}, {key for key, output in asked.items() if output == "pictures"})

    def test_the_check_of_a_full_run_waits_for_every_job_and_has_its_name_in_a_full_run_alone(self):
        jobs = self.checks["jobs"]
        self.assertIn("Full run", REQUIRED)
        self.assertEqual(set(jobs) - {"full-run", "budgets"}, set(jobs["full-run"]["needs"]))
        self.assertEqual("always() && github.event_name == 'pull_request'", jobs["full-run"]["if"], "It fails also in a run that was cancelled")
        prefix, expression = re.fullmatch(r"(.*?)\$\{\{(.*)\}\}", jobs["full-run"]["name"]).groups()
        for event in ("pull_request", "push", "workflow_dispatch", "schedule"):
            # The output is empty when the job that finds the place failed, was cancelled or did not run.
            for place in ("skip", "run", ""):
                python = expression.replace("github.event_name", repr(event)).replace("needs.stack.outputs.full_run", repr(place)).replace("&&", "and").replace("||", "or")
                name = prefix + eval(python.strip(), {"__builtins__": {}})  # noqa: S307
                self.assertEqual(event == "pull_request" and place != "skip", name == "Full run", f"{event} {place!r}: {name}")

    def test_no_other_job_and_two_workflows_alone_can_report_the_check_of_a_full_run(self):
        writers = []
        for path in sorted(WORKFLOWS.glob("*.yml")):
            workflow = yaml.safe_load(path.read_text(encoding="utf-8"))
            for key, job in workflow["jobs"].items():
                if (path.name, key) != ("check.yml", "full-run"):
                    self.assertFalse(fnmatch.fnmatchcase("Full run", pattern_of({"key": key, **job})), f"{path.name}:{key}")
                if {"checks", "statuses"} & {scope for part in (workflow, job) for scope, right in (part.get("permissions") or {}).items() if right == "write"}:
                    writers.append(f"{path.name}:{key}")
        # The first one reports it as failed and never as passed (scripts/test_stack_run.py).
        self.assertEqual(["base-change.yml:hold", "stack-results.yml:stack-results"], writers)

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
