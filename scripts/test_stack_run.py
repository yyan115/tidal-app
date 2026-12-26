import datetime
import json
import os
import pathlib
import re
import stat
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

import yaml

import stack_run

ROOT = pathlib.Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "stack_run.py"
WORKFLOWS = ROOT / ".github" / "workflows"
REPOSITORY = "owner/app"
MAIN, OLD_MAIN = "a" * 40, "9" * 40
NOW = datetime.datetime(2026, 12, 26, 12, tzinfo=datetime.timezone.utc)


def sha(name: str) -> str:
    """A commit for a name, such as 2 for the head of pull request 2."""
    return name.encode().hex().rjust(40, "0")


def pull(number: int, below: int | None = None, head: str = "", repository: str | None = REPOSITORY, age: int = 3600) -> dict:
    """Pull request NUMBER from the branch b-NUMBER, which goes into the branch of another one or into main."""
    base = {"ref": "main", "sha": MAIN} if below is None else {"ref": f"b-{below}", "sha": sha(str(below))}
    opened = (NOW - datetime.timedelta(seconds=age)).strftime("%Y-%m-%dT%H:%M:%SZ")
    return {"number": number, "created_at": opened, "base": base,
            "head": {"ref": f"b-{number}", "sha": head or sha(str(number)), "repo": repository and {"full_name": repository}}}


def run(number: int, of: int, conclusion: str | None = "success", attempt: int = 1, **other) -> dict:
    return {"id": number, "run_number": number, "event": "pull_request", "status": "completed" if conclusion else "in_progress", "conclusion": conclusion,
            "run_attempt": attempt, "head_branch": f"b-{of}", "head_repository": {"full_name": REPOSITORY}, **other}


def jobs(name: str = stack_run.CHECK, conclusion: str = "success", base: str | None = MAIN) -> list[dict]:
    steps = ["Set up job", *([stack_run.STEP + base] if base else [])]
    return [{"name": "Build and lint", "conclusion": "success", "steps": []}, {"name": name, "conclusion": conclusion, "steps": [{"name": step} for step in steps]}]


def rules(*required: str) -> list[dict]:
    """The rules of a branch as GitHub gives them, with the names of the required checks."""
    checks = [{"context": name, "integration_id": 15368} for name in required]
    return [{"type": "deletion", "ruleset_id": 1}, {"type": "pull_request", "parameters": {"required_approving_review_count": 0}},
            {"type": "required_status_checks", "parameters": {"strict_required_status_checks_policy": True, "required_status_checks": checks}}]


LIGHT = jobs("Full run left to the top of the stack")


class FakeGitHub:
    """A repository with the stack of the pull requests 1, 2 and 3, whose top has passed a full run. A test changes the answer that it is about."""
    repository, address, wait = REPOSITORY, "https://github.com/owner/app", 5

    def __init__(self):
        self.pulls = [pull(3, 2), pull(2, 1), pull(1)]
        # The commits that each end of a history holds.
        self.history = {"main": {OLD_MAIN, MAIN}, "b-1": {OLD_MAIN, MAIN, sha("1")}}
        self.push(3, 1, 2)
        self.runs = {sha("3"): [run(30, 3)], sha("2"): [run(20, 2)], sha("1"): [run(10, 1)]}
        self.jobs = {(30, 1): jobs(), (20, 1): LIGHT, (10, 1): LIGHT}
        self.statuses: dict[str, list[dict]] = {}
        self.rules = {"main": rules("Build and lint", stack_run.CHECK)}
        self.written: list[tuple[str, ...]] = []
        self.asked: list[str] = []

    def push(self, number: int, *holds: int, head: str = "") -> str:
        """The branch of a pull request has a commit whose history holds the heads of other ones."""
        commit = head or sha(str(number))
        self.history[commit] = {OLD_MAIN, MAIN, commit, *(sha(str(other)) for other in holds)}
        for index, item in enumerate(self.pulls):
            if item["number"] == number:
                self.pulls[index] = {**item, "head": {**item["head"], "sha": commit}}
        return commit

    def close(self, *numbers: int) -> None:
        self.pulls = [item for item in self.pulls if item["number"] not in numbers]

    def get(self, path: str, *options: str):
        self.asked.append(path)
        if found := re.fullmatch(r"pulls\?state=open&per_page=100&page=(\d+)", path):
            page = int(found.group(1))
            return self.pulls[(page - 1) * 100:page * 100]
        if found := re.fullmatch(r"actions/workflows/check\.yml/runs\?head_sha=(\w+)&per_page=100", path):
            runs = self.runs.get(found.group(1), [])
            return {"total_count": len(runs), "workflow_runs": runs}
        if found := re.fullmatch(r"actions/runs/(\d+)/attempts/(\d+)/jobs\?per_page=100&page=1", path):
            listed = self.jobs[int(found.group(1)), int(found.group(2))]
            return {"total_count": len(listed), "jobs": listed}
        if found := re.fullmatch(r"compare/(\w+)\.\.\.([\w-]+)\?per_page=1", path):
            return {"merge_base_commit": {"sha": found.group(1) if found.group(1) in self.history[found.group(2)] else OLD_MAIN}}
        if found := re.fullmatch(r"rules/branches/([\w-]+)\?per_page=100", path):
            return self.rules.get(found.group(1), [])
        if found := re.fullmatch(r"commits/(\w+)/status\?per_page=100", path):
            return {"statuses": self.statuses.get(found.group(1), [])}
        if found := re.fullmatch(r"statuses/(\w+)", path):
            self.written.append((found.group(1), *options))
            return {"state": "success"}
        raise AssertionError(f"The script asked for {path}")


class World(unittest.TestCase):
    def setUp(self):
        self.github = FakeGitHub()
        self.clock = NOW
        self.slept: list[float] = []
        for name, stand_in in (("now", lambda: self.clock), ("time", mock.Mock(sleep=self.sleep))):
            patch = mock.patch.object(stack_run, name, stand_in)
            patch.start()
            self.addCleanup(patch.stop)

    def sleep(self, seconds: float) -> None:
        self.slept.append(seconds)
        self.clock += datetime.timedelta(seconds=seconds)


class Place(World):
    """Whether a run leaves the slow jobs out. Everything but a clear place below another pull request is a full run."""

    def decide(self, number: int, head: str = "") -> tuple[dict[str, str], str]:
        return stack_run.decide(self.github, number, head or sha(str(number)))

    def full(self, number: int, head: str = "") -> dict[str, str]:
        outputs, text = self.decide(number, head)
        self.assertEqual("run", outputs["full_run"], text)
        return outputs

    def test_the_pull_requests_below_the_top_leave_the_slow_jobs_to_it(self):
        for number in (1, 2):
            outputs, text = self.decide(number)
            self.assertEqual("skip", outputs["full_run"], text)
            self.assertIn("leaves the slow jobs to #3, the top of the stack #1, #2, #3", text)
        self.assertEqual({"full_run": "run", "base": MAIN, "branches": "b-1 b-2 b-3"}, self.full(3), "The top judges the whole stack")
        self.assertEqual([], self.slept)

    def test_without_a_rule_that_waits_for_the_check_every_pull_request_gets_a_full_run(self):
        # The ruleset gets a new check only after the file that lists it is on main. Until then nothing holds back a pull request that left the slow jobs out.
        for listed in ([], rules()[:2], rules(), rules("Build and lint"), rules("Full run left to the top of the stack")):
            self.github.rules["main"] = listed
            for number in (1, 2):
                outputs, text = self.decide(number)
                # It is judged from its own base, because the entries of the pull requests above are not its own.
                self.assertEqual({"full_run": "run", "base": "", "branches": ""}, outputs)
                self.assertIn(f"No rule of main waits for the check 'Full run', so nothing would hold #{number} back", text)
            self.assertEqual("b-1 b-2 b-3", self.full(3)["branches"])
        self.github.rules["main"] = rules("Full run")
        self.assertEqual("skip", self.decide(1)[0]["full_run"])

    def test_the_rules_are_those_of_the_branch_that_the_stack_goes_into(self):
        self.github.rules = {"b-1": rules("Full run"), "b-2": rules("Full run"), "main": rules("Build and lint")}
        for number in (1, 2):
            self.full(number)
        # A stack that goes into another branch than main has no rule that holds it.
        self.github.pulls = [{**pull(1), "base": {"ref": "other", "sha": MAIN}}, pull(2, 1)]
        self.github.rules = {"main": rules("Full run")}
        self.assertIn("No rule of other waits for the check", self.decide(1)[1])
        self.github.rules["other"] = rules("Full run")
        self.assertEqual("skip", self.decide(1)[0]["full_run"])

    def test_rules_that_are_missing_or_cannot_be_read_give_a_full_run(self):
        ask = self.github.get
        for answer in (stack_run.NotProved("GitHub gave no answer"), subprocess.TimeoutExpired("gh", 60), {"message": "Not Found"}, None, [{}],
                       [{"type": "required_status_checks"}], [{"type": "required_status_checks", "parameters": {"required_status_checks": [{}]}}]):
            def get(path: str):
                if not path.startswith("rules/"):
                    return ask(path)
                if isinstance(answer, Exception):
                    raise answer
                return answer
            self.github.get = get
            self.assertEqual({"full_run": "run", "base": "", "branches": ""}, self.full(1), answer)

    def test_a_pull_request_that_stands_alone_gets_a_full_run_from_its_own_base(self):
        self.github.pulls = [pull(1), pull(7)]
        self.assertEqual({"full_run": "run", "base": MAIN, "branches": "b-1"}, self.full(1))

    def test_a_pull_request_of_a_fork_is_never_part_of_a_stack(self):
        for repository in ("someone/app", None):
            self.github.pulls = [pull(1), pull(2, 1, repository=repository)]
            self.full(1)
            self.assertEqual(sha("1"), self.full(2)["base"])
            # The branch of a fork can have the name of a branch of this repository.
            self.github.pulls = [pull(1, repository=repository), pull(2, 1)]
            self.full(1)
            self.assertEqual("b-2", self.full(2)["branches"])

    def test_pull_requests_that_do_not_stand_in_one_row_get_full_runs(self):
        self.github.pulls = [pull(1), pull(2, 1), pull(3, 1)]
        self.assertIn("do not stand in one row: #2, #3", self.decide(1)[1])
        for number in (1, 2, 3):
            self.full(number)
        self.github.pulls = [pull(1, 2), pull(2, 1)]
        for number in (1, 2):
            self.full(number)

    def test_main_is_no_branch_of_a_stack(self):
        from_main = pull(8, 1)
        from_main["head"]["ref"] = "main"
        self.github.pulls = [pull(1), pull(7), from_main]
        self.assertEqual("b-7", self.full(7)["branches"])
        self.full(8)

    def test_a_stack_that_lost_a_pull_request_in_the_middle_is_two(self):
        self.github.close(2)
        self.assertEqual("b-1", self.full(1)["branches"])
        self.assertEqual((sha("2"), "b-3"), (self.full(3)["base"], self.full(3)["branches"]))

    def test_the_next_pull_request_gets_a_full_run_after_the_top_was_closed(self):
        self.github.close(3)
        self.assertEqual("b-1 b-2", self.full(2)["branches"])
        self.assertEqual("skip", self.decide(1)[0]["full_run"])

    def test_every_page_of_the_open_pull_requests_is_read(self):
        self.github.pulls = [pull(1), *(pull(number) for number in range(100, 250)), pull(2, 1)]
        self.assertEqual("skip", self.decide(1)[0]["full_run"])

    def test_a_pull_request_that_was_just_opened_waits_for_the_next_one_of_its_stack(self):
        self.github.pulls = [pull(1, age=12)]
        self.full(1)
        self.assertEqual([5, 5, 5, 3], self.slept, "It looks again until the pull request is 30 seconds old")
        self.clock, self.slept, ask = NOW, [], self.github.get

        def get(path: str):
            if self.slept:
                self.github.pulls = [pull(1, age=12), pull(2, 1, age=1)]
            return ask(path)
        self.github.get = get
        self.assertEqual("skip", self.decide(1)[0]["full_run"])
        self.assertEqual([5], self.slept)

    def test_a_run_for_a_commit_that_is_no_longer_the_head_is_a_full_run(self):
        self.full(1, head=sha("old"))
        self.github.close(1)
        self.full(1)

    def test_an_answer_that_is_missing_or_cannot_be_read_gives_a_full_run(self):
        for answer in (stack_run.NotProved("GitHub gave no answer"), subprocess.TimeoutExpired("gh", 60), {"message": "Not Found"}, None, [{}], [{**pull(1), "created_at": None}]):
            self.github.get = mock.Mock(side_effect=answer) if isinstance(answer, Exception) else mock.Mock(return_value=answer)
            self.assertEqual({"full_run": "run", "base": "", "branches": ""}, self.full(1), answer)


class Result(unittest.TestCase):
    """The check of a full run. The ruleset counts a job that was skipped as passed, so this check has to fail for it."""

    def setUp(self):
        self.needs = {key: {"result": "success", "outputs": {}} for key in ("stack", "device-decision", "scripts", "build", "pictures-result", "device", "device-result")}
        self.needs["stack"]["outputs"] = {"full_run": "run", "base": MAIN, "branches": "b-1"}
        self.needs["device-decision"]["outputs"] = {"device_tests": "run"}

    def test_it_passes_only_when_every_job_passed(self):
        self.assertTrue(stack_run.result(self.needs)[0])
        for key in self.needs:
            for outcome in ("failure", "cancelled", "skipped"):
                passed, text = stack_run.result({**self.needs, key: {**self.needs[key], "result": outcome}})
                self.assertFalse(passed, f"{key} {outcome}")
                self.assertIn(f"{key}: {outcome}", text)

    def test_a_run_that_was_cancelled_before_its_slow_jobs_started_fails(self):
        needs = {key: {"result": "skipped", "outputs": {}} for key in self.needs}
        needs["stack"] = {"result": "cancelled", "outputs": {}}
        self.assertFalse(stack_run.result(needs)[0])

    def test_device_tests_that_were_left_out_with_proof_count_as_passed(self):
        self.needs["device"]["result"] = "skipped"
        self.assertFalse(stack_run.result(self.needs)[0], "The decision was to run them")
        self.needs["device-decision"]["outputs"] = {"device_tests": "skip"}
        self.assertTrue(stack_run.result(self.needs)[0])
        for outcome in ("failure", "cancelled", "skipped"):
            self.assertFalse(stack_run.result({**self.needs, "device": {"result": "failure", "outputs": {}}})[0])
            self.assertFalse(stack_run.result({**self.needs, "device-result": {"result": outcome, "outputs": {}}})[0], outcome)


class Grant(World):
    """The check goes to the pull requests below the top only with the whole proof, and only to their heads."""

    def granted(self, *numbers: int) -> str:
        """The pull requests that got the check, in the order of the stack."""
        whole, text = stack_run.grant(self.github)
        self.assertTrue(whole, text)
        self.assertEqual([sha(str(number)) for number in numbers], [written[0] for written in self.github.written], text)
        return text

    def test_a_full_run_of_the_top_gives_the_check_to_every_pull_request_below_it(self):
        self.granted(1, 2)
        fields = ("-X", "POST", "-f", "state=success", "-f", "context=Full run", "-f", "target_url=https://github.com/owner/app/actions/runs/30",
                  "-f", f"description=The full run of #3 passed on {sha('3')[:9]}, which holds this commit.")
        self.assertEqual([(sha("1"), *fields), (sha("2"), *fields)], self.github.written)

    def test_a_pull_request_that_stands_alone_reports_its_own_check(self):
        self.github.pulls = [pull(3)]
        self.assertIn("No stack is open", self.granted())

    def test_a_run_of_the_top_that_has_not_passed_gives_nothing(self):
        for conclusion in (None, "failure", "cancelled", "timed_out", "skipped"):
            self.github.runs[sha("3")] = [run(30, 3, conclusion)]
            self.assertIn("has not passed", self.granted())
        self.github.runs[sha("3")] = []
        self.assertIn("has no run of the checks", self.granted())

    def test_a_failed_job_that_is_started_again_gives_the_check_when_it_passes(self):
        self.github.runs[sha("3")] = [run(30, 3, "failure")]
        self.github.jobs[30, 1] = jobs(conclusion="failure")
        self.granted()
        self.github.runs[sha("3")] = [run(30, 3, attempt=2)]
        self.github.jobs[30, 2] = jobs()
        self.granted(1, 2)

    def test_the_newest_of_two_runs_for_one_commit_decides(self):
        self.github.jobs[31, 1] = jobs()
        for newest in ("failure", None):
            self.github.runs[sha("3")] = [run(31, 3, newest), run(30, 3)]
            self.granted()
        self.github.runs[sha("3")] = [run(30, 3, "failure"), run(31, 3)]
        self.assertIn("from run 31", self.granted(1, 2))

    def test_a_run_of_something_else_on_the_same_commit_says_nothing(self):
        for other in ({"event": "workflow_dispatch"}, {"event": "push"}, {"head_branch": "b-9"}, {"head_repository": {"full_name": "someone/app"}}, {"head_repository": None}):
            self.github.runs[sha("3")] = [run(30, 3, **other)]
            self.assertIn("has no run of the checks", self.granted())

    def test_a_run_without_the_slow_jobs_gives_nothing(self):
        # The top stood below another pull request when its run began, and that one was closed.
        for listed in (LIGHT, jobs("Full run outside a pull request", "skipped"), jobs(conclusion="skipped"), [], jobs() + jobs()):
            self.github.jobs[30, 1] = listed
            self.assertIn("was no full run", self.granted())

    def test_a_run_that_judged_the_change_from_the_branch_below_gives_nothing(self):
        # The pull requests below were closed when the run began and are open again. The pictures were compared with those of the branch below alone.
        for base in (sha("2"), None):
            self.github.jobs[30, 1] = jobs(base=base)
            self.assertIn("which is no commit of main", self.granted())
        self.github.jobs[30, 1] = jobs(base=OLD_MAIN)
        self.granted(1, 2)

    def test_a_push_to_the_middle_takes_the_check_from_that_pull_request_alone(self):
        self.github.push(2, 1, head=sha("2-new"))
        self.assertIn("#2: the head of #3 does not hold", self.granted(1))

    def test_a_push_to_the_top_or_to_all_waits_for_the_new_run(self):
        head = self.github.push(3, 1, 2, head=sha("3-new"))
        self.granted()
        self.github.runs[head], self.github.jobs[33, 1] = [run(33, 3)], jobs()
        self.granted(1, 2)
        # After a rebase every commit is a new one, and the runs of the old ones say nothing about them.
        self.github.written.clear()
        for number in (1, 2, 3):
            self.github.push(number, head=sha(f"{number}-rebased"))
        self.granted()

    def test_a_check_is_written_only_for_the_head_that_a_pull_request_has_now(self):
        self.github.push(1, head=sha("1-new"))
        self.github.push(3, 1, 2, head=sha("3"))
        self.assertIn(f"does not hold {sha('1-new')}", self.granted(2))

    def test_a_stack_that_lost_a_pull_request_gives_only_what_is_still_proved(self):
        self.github.close(3)
        self.assertIn("was no full run", self.granted())
        self.github = FakeGitHub()
        self.github.close(2)
        self.assertIn("No stack is open", self.granted())
        # The lowest one was merged alone. The branch of the next one goes into main then and keeps its commit until it is brought up to date.
        self.github = FakeGitHub()
        self.github.close(1)
        self.github.pulls = [{**item, "base": pull(9)["base"]} if item["number"] == 2 else item for item in self.github.pulls]
        self.granted(2)

    def test_a_check_that_is_there_is_not_written_again(self):
        self.github.statuses[sha("1")] = [{"context": "Full run", "state": "success"}]
        self.github.statuses[sha("2")] = [{"context": "Full run", "state": "pending"}, {"context": "Other", "state": "success"}]
        self.assertIn(f"#1: has the check on {sha('1')}", self.granted(2))

    def test_an_error_in_one_stack_fails_the_job_and_the_other_stack_gets_its_checks(self):
        self.github.pulls += [pull(5, 4), pull(4)]
        self.github.push(5, 4)
        self.github.push(4)
        self.github.runs[sha("5")], self.github.jobs[50, 1] = [run(50, 5)], jobs()
        ask = self.github.get
        for error in (stack_run.NotProved("GitHub gave no answer"), KeyError("steps"), subprocess.TimeoutExpired("gh", 60)):
            def get(path: str, *options: str):
                if path.startswith("actions/runs/30/"):
                    raise error
                return ask(path, *options)
            self.github.get, self.github.written = get, []
            whole, text = stack_run.grant(self.github)
            self.assertFalse(whole)
            self.assertIn(f"#3: {type(error).__name__}", text)
            self.assertEqual([sha("4")], [written[0] for written in self.github.written])


class Script(unittest.TestCase):
    """The script as the workflows start it, with a stand-in for the GitHub command line tool."""

    def start(self, *arguments: str, answers: dict | None = None, **variables: str):
        with tempfile.TemporaryDirectory() as name:
            folder = pathlib.Path(name)
            (folder / "gh").write_text(f"""#!{sys.executable} -I
import json, pathlib, sys
folder = pathlib.Path({name!r})
with open(folder / "calls", "a") as calls: calls.write(json.dumps(sys.argv[1:]) + "\\n")
answers = json.loads((folder / "answers.json").read_text())
if sys.argv[2] not in answers: sys.exit("HTTP 502")
print(json.dumps(answers[sys.argv[2]]))
""", encoding="utf-8")
            (folder / "gh").chmod(stat.S_IRWXU)
            (folder / "calls").write_text("")
            (folder / "answers.json").write_text(json.dumps(answers or {}))
            env = {**os.environ, "PATH": f"{name}:{os.environ['PATH']}", "GITHUB_REPOSITORY": REPOSITORY, "DECISION_WAIT_SECONDS": "0",
                   "GITHUB_OUTPUT": f"{name}/output", "GITHUB_STEP_SUMMARY": f"{name}/summary", **variables}
            done = subprocess.run([sys.executable, str(SCRIPT), *arguments], env=env, capture_output=True, text=True, timeout=60)
            read = lambda file: (folder / file).read_text() if (folder / file).exists() else ""  # noqa: E731
            return done, read("output"), read("summary"), [json.loads(line) for line in read("calls").splitlines()]

    def test_the_place_goes_to_the_output(self):
        answers = {"repos/owner/app/pulls?state=open&per_page=100&page=1": FakeGitHub().pulls, "repos/owner/app/rules/branches/main?per_page=100": FakeGitHub().rules["main"]}
        done, output, summary, _ = self.start("place", "1", sha("1"), answers=answers)
        self.assertEqual((0, f"full_run=skip\nbase={MAIN}\nbranches=b-1 b-2 b-3\n"), (done.returncode, output), done.stderr)
        self.assertIn("leaves the slow jobs to #3", summary)

    def test_a_github_that_never_answers_gives_a_full_run_and_no_check(self):
        done, output, summary, calls = self.start("place", "1", sha("1"))
        self.assertEqual((0, "full_run=run\nbase=\nbranches=\n", 3), (done.returncode, output, len(calls)), done.stderr)
        self.assertIn("GitHub gave no answer", summary)
        self.assertNotEqual(0, self.start("grant")[0].returncode)

    def test_the_check_is_written_with_the_command_line_tool(self):
        github = FakeGitHub()
        stack_run.grant(github)
        answers = {f"repos/owner/app/{path}": github.get(path) for path in dict.fromkeys(github.asked)}
        done, _, _, calls = self.start("grant", answers=answers)
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertEqual([["api", f"repos/owner/app/statuses/{written[0]}", *written[1:]] for written in github.written[:2]], [call for call in calls if "POST" in call])

    def test_the_result_is_read_from_the_results_of_the_jobs(self):
        needs = {"stack": {"result": "success", "outputs": {}}, "device-decision": {"result": "success", "outputs": {}}, "device-result": {"result": "success", "outputs": {}}}
        self.assertEqual(0, self.start("result", NEEDS=json.dumps(needs))[0].returncode)
        self.assertEqual(1, self.start("result", NEEDS=json.dumps({**needs, "build": {"result": "skipped", "outputs": {}}}))[0].returncode)
        self.assertEqual(0, self.start("result", NEEDS=json.dumps({"stack": {"result": "success", "outputs": {"full_run": "skip"}}}))[0].returncode)
        self.assertNotEqual(0, self.start("result", NEEDS="")[0].returncode)

    def test_a_wrong_call_stops_before_any_question(self):
        for arguments in ((), ("place",), ("place", "1", "main"), ("place", "one", sha("1")), ("result", "x"), ("grant", "1"), ("other",)):
            done, output, _, calls = self.start(*arguments)
            self.assertEqual((2, "", []), (done.returncode, output, calls), arguments)


class Workflows(unittest.TestCase):
    """The jobs around the script. scripts/test_required_jobs.py holds which jobs can be left out."""

    def setUp(self):
        self.jobs = yaml.safe_load((WORKFLOWS / "check.yml").read_text(encoding="utf-8"))["jobs"]

    def test_the_place_is_decided_by_the_script_of_main(self):
        take, ask = self.jobs[stack_run.PLACE]["steps"]
        self.assertEqual("main", take["with"]["ref"])
        self.assertEqual({"GH_TOKEN": "${{ github.token }}", "NUMBER": "${{ github.event.pull_request.number }}", "HEAD_SHA": "${{ github.event.pull_request.head.sha }}"}, ask["env"])
        self.assertIn('python3 scripts/stack_run.py place "$NUMBER" "$HEAD_SHA"', ask["run"])
        self.assertEqual({key: f"${{{{ steps.{ask['id']}.outputs.{key} }}}}" for key in ("full_run", "base", "branches")}, self.jobs[stack_run.PLACE]["outputs"])

    def test_the_full_run_names_the_commit_from_which_the_pictures_are_compared(self):
        step = self.jobs["full-run"]["steps"][-1]
        self.assertTrue(step["name"].startswith(stack_run.STEP))
        self.assertEqual({"NEEDS": "${{ toJSON(needs) }}"}, step["env"])
        self.assertEqual("python3 scripts/stack_run.py result", step["run"])
        base = next(item["env"]["BASE_SHA"] for item in self.jobs["pictures"]["steps"] if "base_pictures.sh" in item.get("run", ""))
        self.assertEqual("${{ needs.stack.outputs.base || github.event.pull_request.base.sha }}", base)
        self.assertEqual(stack_run.STEP + base, step["name"])

    def test_the_results_of_the_stacks_are_written_by_the_code_of_main_alone(self):
        workflow = yaml.safe_load((WORKFLOWS / "stack-results.yml").read_text(encoding="utf-8"))
        # YAML reads the key "on" as the value true. GitHub runs this event with the workflow file and the code of main.
        self.assertEqual({"workflow_run": {"workflows": ["Check"], "types": ["completed"]}}, workflow[True])
        (job,) = workflow["jobs"].values()
        self.assertEqual({"contents": "read", "actions": "read", "pull-requests": "read", "statuses": "write"}, job["permissions"])
        self.assertEqual("github.event.workflow_run.conclusion == 'success'", job["if"])
        take, report = job["steps"]
        self.assertEqual({"persist-credentials": False}, take["with"], "No code of a pull request is taken")
        self.assertEqual("python3 scripts/stack_run.py grant", report["run"])
        self.assertEqual({"GH_TOKEN": "${{ github.token }}"}, report["env"], "Nothing of the event reaches the shell")


if __name__ == "__main__":
    unittest.main()
