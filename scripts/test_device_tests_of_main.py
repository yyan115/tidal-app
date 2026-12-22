import base64
import json
import os
import pathlib
import re
import stat
import subprocess
import sys
import tempfile
import unittest

import yaml

import device_tests_of_main as decision

ROOT = pathlib.Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "device_tests_of_main.py"
WORKFLOWS = ROOT / ".github" / "workflows"
COMMIT, PARENT, HEAD, CODE, TREE, OTHER = ("c" * 40, "a" * 40, "b" * 40, "d" * 40, "1" * 40, "2" * 40)
RUN = 77
WORKFLOW = """
jobs:
  build:
    name: Build
  device:
    name: Android ${{ matrix.api }} tests, part ${{ matrix.part }} of 2
    strategy: {matrix: {api: [29, "37.0"], part: [1, 2]}}
  device-result:
    name: Android ${{ matrix.api }} tests
    strategy: {matrix: {api: [29, "37.0"]}}
"""
NAMES = ["Android 29 tests, part 1 of 2", "Android 29 tests, part 2 of 2", "Android 37.0 tests, part 1 of 2", "Android 37.0 tests, part 2 of 2",
         "Android 29 tests", "Android 37.0 tests"]


def job(name: str, conclusion: str | None = "success", started: str = "10:00", code: str = CODE) -> dict:
    """A job of a run as GitHub lists it. The first step of a job of the matrix with parts names the commit that it had checked out."""
    steps = [f"Take the code of {code}", "Run the device tests"] if "part" in name else ["Set up job"]
    return {"name": name, "conclusion": conclusion, "started_at": f"2026-12-22T{started}:00Z", "completed_at": f"2026-12-22T{started}:30Z",
            "steps": [{"name": step} for step in steps]}


def run(number: int = RUN, event: str = "pull_request", attempts: int = 1, status: str = "completed") -> dict:
    return {"id": number, "event": event, "run_attempt": attempts, "status": status}


def pull(number: int = 5, commit: str = COMMIT, base: str = "main", merged: str | None = "2026-12-22T11:00:00Z") -> dict:
    return {"number": number, "merged_at": merged, "merge_commit_sha": commit, "base": {"ref": base}, "head": {"sha": HEAD}}


class FakeGitHub:
    """Answers the questions of the script for a pull request whose merge has the proof. A test changes the answer that it is about."""
    address, wait = "https://github.com/owner/app", 0

    def __init__(self):
        self.asked: list[str] = []
        self.jobs = {(RUN, 1): [job("Build"), *(job(name) for name in NAMES)]}
        self.answers = {
            f"commits/{COMMIT}": {"sha": COMMIT, "commit": {"tree": {"sha": TREE}}, "parents": [{"sha": PARENT}]},
            f"commits/{COMMIT}/pulls": [pull()],
            f"git/commits/{CODE}": {"tree": {"sha": TREE}},
            f"contents/.github/workflows/check.yml?ref={COMMIT}": {"content": base64.encodebytes(WORKFLOW.encode()).decode()},
            f"actions/workflows/check.yml/runs?head_sha={HEAD}": {"total_count": 1, "workflow_runs": [run()]},
        }

    def set_runs(self, *runs: dict) -> None:
        self.answers[f"actions/workflows/check.yml/runs?head_sha={HEAD}"] = {"total_count": len(runs), "workflow_runs": list(runs)}

    def get(self, path: str):
        self.asked.append(path)
        path = re.sub(r"[?&]per_page=\d+", "", path)
        found = re.fullmatch(r"actions/runs/(\d+)/attempts/(\d+)/jobs&page=(\d+)", path)
        if not found:
            return self.answers[path]
        jobs, page = self.jobs[int(found.group(1)), int(found.group(2))], int(found.group(3))
        # Pages of four jobs, so that the list of a run has more than one.
        return {"total_count": len(jobs), "jobs": jobs[(page - 1) * 4:page * 4]}


class Decision(unittest.TestCase):
    """The device tests of main are left out only with the whole proof. Each test takes one fact of the proof away."""

    def setUp(self):
        self.github = FakeGitHub()

    def runs(self, reason: str) -> str:
        skip, text = decision.decide(self.github, COMMIT)
        self.assertFalse(skip, text)
        self.assertIn("The device tests run. ", text)
        self.assertIn(reason, text)
        return text

    def skips(self) -> str:
        skip, text = decision.decide(self.github, COMMIT)
        self.assertTrue(skip, text)
        return text

    def test_the_same_tree_with_every_device_job_passed_leaves_them_out_and_shows_the_proof(self):
        text = self.skips()
        run_link = "[77](https://github.com/owner/app/actions/runs/77/attempts/1)"
        for proof in ("[#5](https://github.com/owner/app/pull/5)", COMMIT, HEAD, CODE, TREE, run_link, "6 of 6 device jobs"):
            self.assertIn(proof, text)

    def test_device_jobs_that_ran_on_another_tree_run_them(self):
        # The checks of a pull request that is behind its base ran on the merge of the two, which has other files than its head and than main after the merge.
        self.github.answers[f"git/commits/{CODE}"] = {"tree": {"sha": OTHER}}
        text = self.runs("on another tree than that of the commit")
        self.assertIn(OTHER, text, "The summary shows both trees")
        self.assertIn(TREE, text)

    def test_a_pull_request_of_a_stack_that_went_into_the_branch_below_it_counts(self):
        self.github.answers[f"commits/{COMMIT}/pulls"] = [pull(base="the-branch-below")]
        self.skips()

    def test_a_device_job_that_does_not_say_what_it_had_checked_out_runs_them(self):
        whole = job(NAMES[1])["steps"]
        for steps in ([], whole[1:], [*whole, whole[0]], [{"name": "Take the code of main"}], [{"name": f"Take the code of {CODE} "}]):
            self.github.jobs[RUN, 1] = [{**job(name), "steps": steps} if name == NAMES[1] else job(name) for name in NAMES]
            self.runs(f"'{NAMES[1]}' of run 77 does not say which commit it had checked out")

    def test_device_jobs_with_two_commits_run_them(self):
        self.github.jobs[RUN, 1] = [job(name, code=COMMIT if name == NAMES[3] else CODE) for name in NAMES]
        self.runs("had 2 commits checked out")

    def test_a_commit_without_one_merged_pull_request_runs_them(self):
        for pulls in ([], [pull(merged=None)], [pull(commit=OTHER)], [pull(5), pull(6)]):
            self.github.answers[f"commits/{COMMIT}/pulls"] = pulls
            self.runs("pull requests were merged as this commit")

    def test_a_pull_request_that_github_names_a_moment_later_is_found(self):
        answers = [[], [pull()]]
        ask = self.github.get
        self.github.get = lambda path: answers.pop(0) if "/pulls" in path else ask(path)
        self.skips()

    def test_a_device_job_or_a_result_job_that_did_not_pass_runs_them(self):
        for name in (NAMES[1], NAMES[-1]):
            for conclusion in ("failure", "cancelled", "skipped", "timed_out", None):
                self.github.jobs[RUN, 1] = [job(other, conclusion if other == name else "success") for other in NAMES]
                self.runs(f"'{name}' ended with {conclusion} in the first attempt of run 77")

    def test_a_device_job_that_is_missing_or_there_twice_runs_them(self):
        self.github.jobs[RUN, 1] = [job(name) for name in NAMES[1:]]
        self.runs(f"has 0 jobs with the name '{NAMES[0]}'")
        self.github.jobs[RUN, 1] = [job(name) for name in [*NAMES, NAMES[0]]]
        self.runs(f"has 2 jobs with the name '{NAMES[0]}'")

    def test_a_device_job_that_failed_first_and_passed_when_it_was_started_again_runs_them(self):
        self.github.set_runs(run(attempts=2))
        self.github.jobs[RUN, 1] = [job(NAMES[0], "failure"), *(job(name) for name in NAMES[1:])]
        self.github.jobs[RUN, 2] = [job(NAMES[0], started="11:00"), *(job(name) for name in NAMES[1:])]
        self.runs("ended with failure in the first attempt")

    def test_a_device_job_that_passed_and_ran_again_runs_them(self):
        for attempts in (2, 3):
            self.github.set_runs(run(attempts=attempts))
            for attempt in range(2, attempts + 1):
                self.github.jobs[RUN, attempt] = [job(name) for name in NAMES]
            self.github.jobs[RUN, attempts] = [job(NAMES[0], started="11:00"), *(job(name) for name in NAMES[1:])]
            self.runs(f"'{NAMES[0]}' ran again in attempt {attempts}")

    def test_another_job_that_ran_again_changes_nothing(self):
        # GitHub lists the device jobs of the first attempt again, with their old times.
        self.github.set_runs(run(attempts=2))
        self.github.jobs[RUN, 1] = [job("Build", "failure"), *(job(name) for name in NAMES)]
        self.github.jobs[RUN, 2] = [job("Build", started="11:00"), *(job(name) for name in NAMES)]
        self.skips()

    def test_every_run_on_the_same_code_counts(self):
        self.github.set_runs(run(), run(78, event="workflow_dispatch"))
        self.github.jobs[78, 1] = [job(name) for name in NAMES]
        self.assertIn("actions/runs/78/", self.skips())
        self.github.jobs[78, 1] = [job(NAMES[0], "failure"), *(job(name) for name in NAMES[1:])]
        self.runs("in the first attempt of run 78")

    def test_a_run_that_has_not_ended_or_no_run_of_the_pull_request_runs_them(self):
        self.github.set_runs(run(status="in_progress"))
        self.runs("has not ended")
        for runs in ([], [run(event="workflow_dispatch")]):
            self.github.set_runs(*runs)
            self.runs("is not complete, or none is of the pull request")

    def test_a_list_of_runs_that_is_cut_runs_them(self):
        self.github.answers[f"actions/workflows/check.yml/runs?head_sha={HEAD}"] = {"total_count": 2, "workflow_runs": [run()]}
        self.runs("is not complete")

    def test_a_workflow_whose_device_jobs_cannot_be_read_runs_them(self):
        for text, reason in ((WORKFLOW.replace("device-result:", "result:"), "no job device-result"), (WORKFLOW.replace("part: [1, 2]", "size: [1, 2]"), "could not be read"),
                             (WORKFLOW.replace("part: [1, 2]", "part: [1, 1]"), "could not be read"), ("jobs: [", "ParserError"), ("", "TypeError")):
            self.github.answers[f"contents/.github/workflows/check.yml?ref={COMMIT}"] = {"content": base64.b64encode(text.encode()).decode()}
            self.runs(reason)

    def test_an_error_of_any_question_runs_them(self):
        self.skips()
        questions = list(self.github.asked)
        self.assertEqual(7, len(questions))
        answer = self.github.get
        for error in (decision.NotProved("GitHub gave no answer"), KeyError("sha"), subprocess.TimeoutExpired("gh", 60)):
            for question in questions:
                def fail(path: str):
                    if path == question:
                        raise error
                    return answer(path)
                self.github.get = fail
                self.runs("GitHub gave no answer" if isinstance(error, decision.NotProved) else "The question ended with an error")

    def test_an_answer_of_another_form_runs_them(self):
        for path in list(self.github.answers):
            for answer in ({"message": "Not Found"}, [], None):
                github = FakeGitHub()
                github.answers[path] = answer
                self.assertFalse(decision.decide(github, COMMIT)[0], f"{path} {answer}")


class Script(unittest.TestCase):
    """The script as the workflow starts it, with a stand-in for the GitHub command line tool that fails the first FAIL_FIRST calls."""

    def start(self, *arguments: str, fail_first: int = 0, answers: dict | None = None):
        with tempfile.TemporaryDirectory() as name:
            folder = pathlib.Path(name)
            (folder / "gh").write_text(f"""#!{sys.executable} -I
import json, os, pathlib, sys
folder = pathlib.Path({name!r})
with open(folder / "calls", "a") as calls: calls.write(sys.argv[2] + "\\n")
answers = json.loads((folder / "answers.json").read_text())
if len((folder / "calls").read_text().splitlines()) <= {fail_first} or sys.argv[2] not in answers: sys.exit("HTTP 502")
print(json.dumps(answers[sys.argv[2]]))
""", encoding="utf-8")
            (folder / "gh").chmod(stat.S_IRWXU)
            (folder / "calls").write_text("")
            (folder / "answers.json").write_text(json.dumps(answers or {}))
            env = {**os.environ, "PATH": f"{name}:{os.environ['PATH']}", "GITHUB_REPOSITORY": "owner/app", "DECISION_WAIT_SECONDS": "0",
                   "GITHUB_OUTPUT": f"{name}/output", "GITHUB_STEP_SUMMARY": f"{name}/summary"}
            done = subprocess.run([sys.executable, str(SCRIPT), *arguments], env=env, capture_output=True, text=True, timeout=60)
            read = lambda file: (folder / file).read_text() if (folder / file).exists() else ""  # noqa: E731
            return done, read("output"), read("summary"), read("calls").splitlines()

    def answers(self) -> dict:
        github = FakeGitHub()
        decision.decide(github, COMMIT)
        # The whole list of the jobs is on the first page of the stand-in.
        return {f"repos/owner/app/{path}": FakeGitHub().get(path) if "/attempts/" not in path else {"total_count": 7, "jobs": github.jobs[RUN, 1]} for path in github.asked}

    def test_the_decision_goes_to_the_output_and_the_proof_to_the_summary(self):
        done, output, summary, _ = self.start(COMMIT, answers=self.answers())
        self.assertEqual((0, "device_tests=skip\n"), (done.returncode, output), done.stdout + done.stderr)
        self.assertIn(TREE, summary)
        self.assertIn(summary, done.stdout)

    def test_a_question_without_an_answer_is_asked_again(self):
        done, output, _, calls = self.start(COMMIT, fail_first=2, answers=self.answers())
        self.assertEqual("device_tests=skip\n", output, done.stdout + done.stderr)
        self.assertEqual(1, len(set(calls[:3])))

    def test_a_github_that_never_answers_runs_the_device_tests_and_does_not_fail_the_job(self):
        done, output, summary, calls = self.start(COMMIT)
        self.assertEqual((0, "device_tests=run\n", 3), (done.returncode, output, len(calls)), done.stderr)
        self.assertIn("GitHub gave no answer", summary)
        self.assertIn("HTTP 502", summary)

    def test_a_wrong_argument_stops_before_any_question(self):
        for arguments in ((), ("main",), ("--help",), (COMMIT, COMMIT), ("c" * 41,)):
            done, output, _, calls = self.start(*arguments)
            self.assertEqual((2, "", []), (done.returncode, output, calls), arguments)


def workflow(name: str) -> dict:
    return yaml.safe_load((WORKFLOWS / name).read_text(encoding="utf-8"))


def holds(condition: str, event: str, output: str, cancelled: bool = False) -> bool:
    """The value of the condition of a job in a run of an event, with an output of the decision."""
    text = condition.removeprefix("${{").removesuffix("}}")
    for expression, value in (("needs.device-decision.outputs.device_tests", repr(output)), ("github.event_name", repr(event)), ("always()", "True"),
                              ("cancelled()", repr(cancelled)), ("&&", " and "), ("||", " or ")):
        text = text.replace(expression, value)
    return bool(eval(re.sub(r"!(?!=)", " not ", text).strip(), {"__builtins__": {}}))


class DecisionInTheChecks(unittest.TestCase):
    """The jobs of the checks that read the decision, and the events that can leave them out."""

    def setUp(self):
        self.jobs = workflow("check.yml")["jobs"]

    def test_the_jobs_that_are_left_out_are_the_jobs_whose_result_the_script_proves(self):
        self.assertEqual(sorted(decision.JOBS), sorted(key for key, job in self.jobs.items() if "needs.device-decision" in str(job)))
        # The script reads every device job of the workflow, and no name is the name of another job.
        names = decision.device_jobs((WORKFLOWS / "check.yml").read_text(encoding="utf-8"))
        matrix = self.jobs["device"]["strategy"]["matrix"]
        self.assertEqual({"device": len(matrix["api"]) * len(matrix["part"]), "device-result": len(matrix["api"])}, {key: len(found) for key, found in names.items()})
        self.assertIn("Android 37.0 device tests, part 10 of 10", names["device"])
        self.assertIn("Android 29 device tests", names["device-result"])

    def test_the_first_step_of_a_device_job_names_the_commit_that_it_takes(self):
        first, *others = self.jobs["device"]["steps"]
        self.assertEqual(decision.STEP + "${{ github.sha }}", first["name"])
        self.assertTrue(first["uses"].startswith("actions/checkout@"))
        # Without a ref the action takes the commit that the name says, and nothing takes another one after it.
        self.assertEqual({"persist-credentials": False}, first["with"])
        self.assertFalse([step for step in others if "checkout" in f"{step.get('uses')} {step.get('run')}" or decision.STEP in step.get("name", "")])

    def test_no_event_but_a_push_can_leave_out_the_device_tests(self):
        for key in decision.JOBS:
            for event in ("pull_request", "workflow_dispatch", "schedule", "merge_group"):
                for output in ("", "run", "skip"):
                    self.assertTrue(holds(self.jobs[key]["if"], event, output), f"{key} {event} {output!r}")

    def test_a_push_leaves_them_out_only_for_the_word_skip(self):
        for key in decision.JOBS:
            # The output is empty when the job of the decision failed or was stopped.
            for output in ("", "run", "Skip", "true"):
                self.assertTrue(holds(self.jobs[key]["if"], "push", output), f"{key} {output!r}")
            self.assertFalse(holds(self.jobs[key]["if"], "push", "skip"), key)

    def test_a_cancelled_run_starts_no_device_job_and_still_reports_the_result(self):
        self.assertFalse(holds(self.jobs["device"]["if"], "pull_request", "", cancelled=True))
        self.assertTrue(holds(self.jobs["device-result"]["if"], "pull_request", "", cancelled=True))

    def test_the_decision_is_made_only_for_a_push_and_nothing_else_waits_for_it(self):
        job = self.jobs["device-decision"]
        self.assertEqual("github.event_name == 'push'", job["if"])
        self.assertNotIn("needs", job)
        self.assertEqual("${{ steps.decision.outputs.device_tests }}", job["outputs"]["device_tests"])
        self.assertEqual("decision", job["steps"][-1]["id"])
        waiting = [key for key, other in self.jobs.items() if "device-decision" in str(other.get("needs", ""))]
        # The time check waits for every job. The jobs that save the caches of main and the job that builds for the device tests start at once.
        self.assertEqual(["device", "device-result", "budgets"], waiting)

    def test_the_run_by_hand_asks_the_same_question_with_the_same_rights(self):
        by_hand = workflow("device-tests-decision.yml")
        # YAML reads the key "on" as the value true.
        self.assertEqual({"workflow_dispatch"}, set(by_hand[True]))
        self.assertIs(True, by_hand[True]["workflow_dispatch"]["inputs"]["commit"]["required"])
        asks, answers = self.jobs["device-decision"], by_hand["jobs"]["device-decision"]
        for step, commit in ((asks["steps"][-1], "${{ github.sha }}"), (answers["steps"][-1], "${{ inputs.commit }}")):
            self.assertEqual('python3 scripts/device_tests_of_main.py "$COMMIT"', step["run"])
            self.assertEqual({"GH_TOKEN": "${{ github.token }}", "COMMIT": commit}, step["env"])
        self.assertEqual({"contents": "read", "actions": "read", "pull-requests": "read"}, asks["permissions"])
        self.assertEqual(asks["permissions"], answers["permissions"])


if __name__ == "__main__":
    unittest.main()
