import base64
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

import device_tests_of_main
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
            "run_attempt": attempt, "head_branch": f"b-{of}", "head_repository": {"full_name": REPOSITORY}, "created_at": "2026-12-26T11:00:00Z", **other}


def jobs(name: str = stack_run.CHECK, conclusion: str = "success", base: str | None = MAIN, pictures: str = "success") -> list[dict]:
    steps = ["Set up job", *([stack_run.STEP + base] if base else [])]
    return [{"name": "Build and lint", "conclusion": "success", "steps": []}, {"name": "Picture tests", "conclusion": pictures, "steps": []},
            {"name": name, "conclusion": conclusion, "steps": [{"name": step} for step in steps]}]


def rules(*required: str) -> list[dict]:
    """The rules of a branch as GitHub gives them, with the names of the required checks."""
    checks = [{"context": name, "integration_id": 15368} for name in required]
    return [{"type": "deletion", "ruleset_id": 1}, {"type": "pull_request", "parameters": {"required_approving_review_count": 0}},
            {"type": "required_status_checks", "parameters": {"strict_required_status_checks_policy": True, "required_status_checks": checks}}]


LEFT = "Full run left to the top of the stack"
LIGHT = jobs(LEFT, pictures="skipped")


def many(name: str = stack_run.TESTS_CHECK, conclusion: str = "success", since: str | None = MAIN) -> list[dict]:
    """The jobs of a run of the workflow New tests. Without a commit the step that lists the tests did not run."""
    steps = ["Set up job", *([stack_run.TESTS_STEP + since] if since else [])]
    return [{"name": stack_run.TESTS_LIST, "conclusion": "success", "steps": [{"name": step} for step in steps]}, {"name": name, "conclusion": conclusion, "steps": []}]


class FakeGitHub:
    """A repository with the stack of the pull requests 1, 2 and 3, whose top has passed a full run. A test changes the answer that it is about."""
    repository, address, wait = REPOSITORY, "https://github.com/owner/app", 5

    def __init__(self):
        self.pulls = [pull(3, 2), pull(2, 1), pull(1)]
        # The commits that each end of a history holds.
        self.history = {"main": {OLD_MAIN, MAIN}, "b-1": {OLD_MAIN, MAIN, sha("1")}}
        for number in (1, 2, 3):
            self.push(number, *range(1, number))
        self.runs = {sha("3"): [run(30, 3)], sha("2"): [run(20, 2)], sha("1"): [run(10, 1)]}
        self.jobs = {(30, 1): jobs(), (20, 1): LIGHT, (10, 1): LIGHT}
        # The runs of the workflow New tests on each head.
        self.many: dict[str, list[dict]] = {}
        self.statuses: dict[str, list[dict]] = {}
        # Whether a written status is there for the next question. Without it each call of a test starts with the statuses that the test set.
        self.keeps = False
        self.rules = {"main": rules("Build and lint", stack_run.CHECK)}
        # The branches with an entry in the list of the picture changes at each head.
        self.naming: dict[str, list[str]] = {}
        self.written: list[tuple[str, ...]] = []
        self.asked: list[str] = []
        # The newest commit of main, with the parent and the merged pull request of each commit that merge has made.
        self.tip, self.parents, self.merged = OLD_MAIN, {}, {}
        # Main stands on pull request 9, which stood alone.
        self.pulls.append(pull(9))
        self.merge(9)
        self.parents[MAIN], self.merged[MAIN], self.tip = OLD_MAIN, [{**self.merged[self.tip][0], "merge_commit_sha": MAIN}], MAIN

    def push(self, number: int, *holds: int, head: str = "") -> str:
        """The branch of a pull request has a commit whose history holds the heads of other ones."""
        commit = head or sha(str(number))
        self.history[commit] = {OLD_MAIN, MAIN, commit, *(sha(str(other)) for other in holds)}
        self.history[f"b-{number}"] = self.history[commit]
        for index, item in enumerate(self.pulls):
            if item["number"] == number:
                self.pulls[index] = {**item, "head": {**item["head"], "sha": commit}}
        return commit

    def close(self, *numbers: int) -> None:
        self.pulls = [item for item in self.pulls if item["number"] not in numbers]

    def merge(self, *numbers: int) -> str:
        """Each of these pull requests becomes one commit of main, as when a stack or the lower part of it merges."""
        for number in numbers:
            commit = sha(f"m{number}")
            merged = next(item for item in self.pulls if item["number"] == number)
            self.merged[commit] = [{**merged, "merged_at": "2026-12-26T12:00:00Z", "merge_commit_sha": commit}]
            self.parents[commit], self.tip = self.tip, commit
            self.history["main"].add(commit)
        self.close(*numbers)
        return self.tip

    def run_tests(self, number: int, since: str | None = MAIN, **other) -> None:
        """The pull request ran new tests many times itself, and listed them since a commit."""
        self.many[sha(str(number))] = [run(50 + number, number, **other)]
        self.jobs[50 + number, 1] = many(since=since)

    def name_screens(self, *numbers: int, among: tuple[int, ...] = (1, 2, 3)) -> None:
        """These pull requests name a screen. The list at each head holds the entries of the pull requests up to its own, and old ones of merged branches."""
        self.naming = {sha(str(head)): ["merged-long-ago", *(f"b-{number}" for number in numbers if number <= head)] for head in among}

    def get(self, path: str, *options: str):
        self.asked.append(path)
        if found := re.fullmatch(r"pulls\?state=open&per_page=100&page=(\d+)", path):
            page = int(found.group(1))
            return self.pulls[(page - 1) * 100:page * 100]
        if found := re.fullmatch(r"actions/workflows/(check|new-tests)\.yml/runs\?head_sha=(\w+)&per_page=100", path):
            runs = (self.runs if found.group(1) == "check" else self.many).get(found.group(2), [])
            return {"total_count": len(runs), "workflow_runs": runs}
        if found := re.fullmatch(r"actions/runs/(\d+)/attempts/(\d+)/jobs\?per_page=50&page=1", path):
            listed = self.jobs[int(found.group(1)), int(found.group(2))]
            return {"total_count": len(listed), "jobs": listed}
        if found := re.fullmatch(r"compare/([\w-]+)\.\.\.([\w-]+)\?per_page=1", path):
            base, head = found.groups()
            # behind_by counts the commits of the first one that the second one does not hold.
            return {"merge_base_commit": {"sha": base if base in self.history[head] else OLD_MAIN}, "behind_by": len(self.history.get(base, set()) - self.history[head])}
        if found := re.fullmatch(r"contents/\.github/picture-changes\.json\?ref=(\w+)", path):
            changes = [{"branch": branch, "screens": ["Queue"], "reason": "A reason"} for branch in self.naming.get(found.group(1), ["merged-long-ago"])]
            # GitHub breaks the text into lines.
            return {"encoding": "base64", "content": base64.encodebytes(json.dumps({"changes": changes}).encode()).decode()}
        if found := re.fullmatch(r"rules/branches/([\w-]+)\?per_page=100", path):
            return self.rules.get(found.group(1), [])
        if found := re.fullmatch(r"commits/(\w+)/status\?per_page=100", path):
            return {"statuses": self.statuses.get(found.group(1), [])}
        if found := re.fullmatch(r"commits/(\w+)/pulls\?per_page=100", path):
            return self.merged.get(found.group(1), [])
        if found := re.fullmatch(r"git/commits/(\w+)", path):
            return {"parents": [{"sha": self.parents[found.group(1)]}]}
        if found := re.fullmatch(r"statuses/(\w+)", path):
            self.written.append((found.group(1), *options))
            fields = dict(word.split("=", 1) for word in options if "=" in word)
            if self.keeps and fields:
                # GitHub gives the newest status of each name.
                others = [status for status in self.statuses.get(found.group(1), []) if status["context"] != fields["context"]]
                self.statuses[found.group(1)] = [{**fields, "created_at": "2026-12-26T11:30:00Z"}, *others]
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
            self.assertEqual(("skip", MAIN), (outputs["pictures"], outputs["base"]))
            self.assertIn("The pictures are compared in the run of #3.", text)
        self.assertEqual({"full_run": "run", "pictures": "run", "base": MAIN, "part": "#1, #2, #3"}, self.full(3), "The top judges the whole stack")
        self.assertIn(f"It compares the pictures of #1, #2, #3 with those of {MAIN}.", self.decide(3)[1])
        self.assertEqual([], self.slept)

    def places(self) -> dict[int, tuple[str, str, str]]:
        """What each pull request leaves out, and the commit whose pictures it compares when it draws them."""
        found = {}
        for number in sorted(item["number"] for item in self.github.pulls):
            outputs, _ = self.decide(number)
            found[number] = (outputs["full_run"], outputs["pictures"], outputs["base"] if outputs["pictures"] == "run" else "")
        return found

    def test_a_pull_request_that_names_a_screen_answers_for_its_pictures_alone(self):
        self.github.pulls = [pull(1), *(pull(number, number - 1) for number in range(2, 7))]
        every, heads = tuple(range(1, 7)), {number: sha(str(number)) for number in range(1, 7)}
        self.github.name_screens(3, among=every)
        nothing = ("skip", "skip", "")
        self.assertEqual({1: nothing, 2: ("skip", "run", MAIN), 3: ("skip", "run", heads[2]), 4: nothing, 5: nothing, 6: ("run", "run", heads[3])}, self.places())
        self.github.name_screens(1, 6, among=every)
        self.assertEqual({1: ("skip", "run", MAIN), 2: nothing, 3: nothing, 4: nothing, 5: ("skip", "run", heads[1]), 6: ("run", "run", heads[5])}, self.places())
        # Two that stand side by side can name the same screen, and each answers for its own change of it.
        self.github.name_screens(3, 4, among=every)
        self.assertEqual({1: nothing, 2: ("skip", "run", MAIN), 3: ("skip", "run", heads[2]), 4: ("skip", "run", heads[3]), 5: nothing, 6: ("run", "run", heads[4])}, self.places())
        self.assertIn(f"It compares the pictures of #5, #6 with those of {heads[4]}.", self.decide(6)[1])
        self.assertEqual(["#1, #2", "#1, #2", "#3", "#4", "#5, #6", "#5, #6"], [self.decide(number)[0]["part"] for number in every])

    def test_a_pull_request_draws_when_the_next_one_names_a_screen_also_before_the_rest_of_the_stack_is_open(self):
        # The pull requests are opened from the lowest to the top one, and each is placed when the next one is there.
        self.github.name_screens(2)
        self.github.pulls = [pull(1), pull(2, 1)]
        self.assertEqual({1: ("skip", "run", MAIN), 2: ("run", "run", sha("1"))}, self.places())
        self.github.pulls.append(pull(3, 2))
        self.assertEqual({1: ("skip", "run", MAIN), 2: ("skip", "run", sha("1")), 3: ("run", "run", sha("2"))}, self.places())

    def test_a_full_run_always_draws_the_pictures(self):
        # The check of a full run fails when a job was left out, so the pictures and the other slow jobs have to fit together.
        for named in ((), (1,), (2,), (3,), (1, 2, 3)):
            self.github.name_screens(*named)
            self.assertNotIn(("run", "skip"), [place[:2] for place in self.places().values()], named)

    def test_a_list_of_picture_changes_that_cannot_be_read_gives_a_full_run(self):
        ask = self.github.get
        for answer in (stack_run.NotProved("GitHub gave no answer"), {"message": "Not Found"}, {"content": "e30="}, {"content": base64.b64encode(b"{").decode()}):
            def get(path: str):
                if not path.startswith("contents/"):
                    return ask(path)
                if isinstance(answer, Exception):
                    raise answer
                return answer
            self.github.get = get
            self.assertEqual({"full_run": "run", "pictures": "run", "base": "", "part": ""}, self.full(1), answer)

    def test_without_a_rule_that_waits_for_the_check_every_pull_request_gets_a_full_run(self):
        # The ruleset gets a new check only after the file that lists it is on main. Until then nothing holds back a pull request that left the slow jobs out.
        for listed in ([], rules()[:2], rules(), rules("Build and lint"), rules("Full run left to the top of the stack")):
            self.github.rules["main"] = listed
            for number in (1, 2):
                outputs, text = self.decide(number)
                # Its pictures are compared with those of its own base.
                self.assertEqual({"full_run": "run", "pictures": "run", "base": "", "part": ""}, outputs)
                self.assertIn(f"No rule of main waits for the check 'Full run', so nothing would hold #{number} back", text)
            self.assertEqual(MAIN, self.full(3)["base"])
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
            self.assertEqual({"full_run": "run", "pictures": "run", "base": "", "part": ""}, self.full(1), answer)

    def test_a_pull_request_that_stands_alone_gets_a_full_run_from_its_own_base(self):
        self.github.pulls = [pull(1), pull(7)]
        self.assertEqual({"full_run": "run", "pictures": "run", "base": MAIN, "part": "#1"}, self.full(1))
        self.assertNotIn("contents/", " ".join(self.github.asked), "Nothing is asked about the pictures of other pull requests")

    def test_a_pull_request_of_a_fork_is_never_part_of_a_stack(self):
        for repository in ("someone/app", None):
            self.github.pulls = [pull(1), pull(2, 1, repository=repository)]
            self.full(1)
            self.assertEqual(sha("1"), self.full(2)["base"])
            # The branch of a fork can have the name of a branch of this repository.
            self.github.pulls = [pull(1, repository=repository), pull(2, 1)]
            self.full(1)
            self.assertEqual(sha("1"), self.full(2)["base"])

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
        self.assertIn("No other pull request stands on top", self.decide(7)[1])
        self.full(7)
        self.full(8)

    def test_a_stack_that_lost_a_pull_request_in_the_middle_is_two(self):
        self.github.close(2)
        self.assertEqual((MAIN, sha("2")), (self.full(1)["base"], self.full(3)["base"]))

    def test_the_next_pull_request_gets_a_full_run_after_the_top_was_closed(self):
        self.github.close(3)
        self.assertEqual(MAIN, self.full(2)["base"])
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
            self.assertEqual({"full_run": "run", "pictures": "run", "base": "", "part": ""}, self.full(1), answer)


class PlaceOfTheNewTests(World):
    """Whether a pull request leaves the many runs of new tests out, and since which commit the others list them."""

    def decide(self, number: int) -> tuple[dict[str, str], str]:
        return stack_run.decide_tests(self.github, number, sha(str(number)))

    def setUp(self):
        super().setUp()
        self.github.rules["main"] = rules(stack_run.CHECK, stack_run.TESTS_CHECK)

    def test_the_top_runs_the_tests_of_the_whole_stack_and_the_others_leave_them_to_it(self):
        for number in (1, 2):
            outputs, text = self.decide(number)
            self.assertEqual({"new_tests": "skip", "base": MAIN}, outputs, text)
            self.assertIn("leaves the many runs of new and changed tests to #3, the top of the stack #1, #2, #3", text)
        self.assertEqual({"new_tests": "run", "base": MAIN}, self.decide(3)[0], "The commit below the stack, and not the branch of #2")

    def test_a_pull_request_that_stands_alone_answers_for_its_own_change(self):
        self.github.pulls = [pull(1), pull(7)]
        self.assertEqual({"new_tests": "run", "base": ""}, self.decide(1)[0])

    def test_nothing_is_left_out_while_no_rule_waits_for_the_check(self):
        for listed in ([], rules(), rules(stack_run.CHECK), rules("Left to the top of the stack, New tests, many runs")):
            self.github.rules["main"] = listed
            outputs, text = self.decide(1)
            self.assertEqual({"new_tests": "run", "base": ""}, outputs)
            self.assertIn("No rule of main waits for the check 'New tests, many runs'", text)
        # The rule of the full run says nothing about these runs, and the other way round.
        self.github.rules["main"] = rules(stack_run.TESTS_CHECK)
        self.assertEqual("skip", self.decide(1)[0]["new_tests"])
        self.assertEqual("run", stack_run.decide(self.github, 1, sha("1"))[0]["full_run"])

    def test_an_answer_that_is_missing_or_cannot_be_read_leaves_nothing_out(self):
        for answer in (stack_run.NotProved("GitHub gave no answer"), subprocess.TimeoutExpired("gh", 60), {"message": "Not Found"}, None, [{}]):
            self.github.get = mock.Mock(side_effect=answer) if isinstance(answer, Exception) else mock.Mock(return_value=answer)
            self.assertEqual({"new_tests": "run", "base": ""}, self.decide(1)[0], answer)
        self.assertEqual({"new_tests": "run", "base": ""}, stack_run.decide_tests(FakeGitHub(), 1, sha("old"))[0], "A commit that is no longer the head")


class Result(unittest.TestCase):
    """The check of a full run. The ruleset counts a job that was skipped as passed, so this check has to fail for it."""

    def setUp(self):
        self.needs = {key: {"result": "success", "outputs": {}} for key in ("stack", "device-decision", "scripts", "build", "pictures-result", "device", "device-result")}
        self.needs["stack"]["outputs"] = {"full_run": "run", "pictures": "run", "base": MAIN}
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
        for listed in (LIGHT, jobs(LEFT), jobs("Full run outside a pull request", "skipped"), jobs(conclusion="skipped"), [], jobs() + jobs()):
            self.github.jobs[30, 1] = listed
            self.assertIn("was no full run", self.granted())

    def test_a_run_that_judged_the_change_from_the_branch_below_gives_nothing(self):
        # The pull requests below were closed when the run began and are open again. The pictures were compared with those of the branch below alone.
        for base in (sha("2"), None):
            self.github.jobs[30, 1] = jobs(base=base)
            self.assertIn("which is no commit of main", self.granted())
        self.github.jobs[30, 1] = jobs(base=OLD_MAIN)
        self.granted(1, 2)

    def test_every_part_of_the_stack_needs_the_comparison_of_its_own_pictures(self):
        # The second pull request names a screen, so the first one and the second one draw as well, although they leave the other slow jobs to the top.
        self.github.name_screens(2)
        self.github.jobs[30, 1], drawn = jobs(base=sha("2")), {(10, 1): jobs(LEFT), (20, 1): jobs(LEFT, base=sha("1"))}
        self.assertIn("#1: The run 10 of #1 compared no pictures", self.granted())
        self.github.jobs |= drawn
        self.granted(1, 2)
        for number, first, wrong in ((1, (10, 1), LIGHT), (1, (10, 1), jobs(LEFT, base=sha("2"))), (1, (10, 1), jobs(LEFT, pictures="failure")), (1, (10, 1), []),
                                     (2, (20, 1), jobs(LEFT)), (2, (20, 1), jobs(LEFT, base=sha("3"))), (2, (20, 1), jobs(LEFT, base=None)), (2, (20, 1), LIGHT)):
            self.github.written.clear()
            self.github.jobs |= {**drawn, first: wrong}
            self.assertIn(f"#{number}: The run {first[0]} of #{number}", self.granted(*{1, 2} - {number}))
        self.github.jobs |= drawn
        for conclusion in (None, "failure", "cancelled"):
            self.github.written.clear()
            self.github.runs[sha("1")] = [run(10, 1, conclusion)]
            self.assertIn("#1: The newest run of #1 has not passed", self.granted(2))

    def test_a_top_that_compared_the_whole_stack_proves_nothing_once_a_pull_request_names_a_screen(self):
        self.github.name_screens(3)
        self.assertIn("The run 30 of #3 judged the change from " + MAIN + ", which is no commit of #2", self.granted())
        self.github.jobs[30, 1] = jobs(base=sha("2"))
        self.assertIn("compared no pictures", self.granted())
        self.github.jobs[20, 1] = jobs(LEFT)
        self.granted(1, 2)

    def test_a_pull_request_needs_the_newest_commit_of_its_part_to_hold_it(self):
        self.github.name_screens(3)
        self.github.jobs |= {(30, 1): jobs(base=sha("2")), (20, 1): jobs(LEFT)}
        # The top holds the new commit of the first one, and the second one, which drew the pictures for both, does not.
        head = self.github.push(1, head=sha("1-new"))
        self.github.history[sha("3")].add(head)
        self.assertIn(f"#1: the head of #2 does not hold {head}", self.granted(2))

    def test_a_pull_request_that_drew_its_own_pictures_waits_for_a_full_run_that_holds_it(self):
        # Each of the three is a part of its own. The first one got a new commit and passed its own run, and the ones above still stand on the old commit.
        self.github.name_screens(2)
        head = self.github.push(1, head=sha("1-new"))
        self.github.runs[head] = [run(11, 1)]
        self.github.jobs |= {(30, 1): jobs(base=sha("2")), (20, 1): jobs(LEFT, base=sha("1")), (11, 1): jobs(LEFT)}
        text = self.granted()
        self.assertIn(f"#1: the head of #3 does not hold {head}", text)
        self.assertIn(f"#2: The run 20 of #2 judged the change from {sha('1')}, which is no commit of #1", text)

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
        self.assertIn(f"#1: has the check 'Full run' on {sha('1')}", self.granted(2))

    def test_a_pull_request_that_was_moved_to_main_needs_a_new_commit_whatever_the_top_runs(self):
        self.github.statuses[sha("1")] = [{"context": "Full run", "state": "failure", "created_at": "2026-12-26T11:30:00Z"}]
        self.github.runs[sha("3")] = [run(30, 3, created_at="2026-12-26T12:00:00Z")]
        self.assertIn("#1: its base was changed to main after its checks, so it needs a new commit.", self.granted(2))

    def test_a_failed_status_of_a_changed_base_stays_until_a_full_run_of_the_top_that_was_made_after_it(self):
        self.github.statuses[sha("2")] = [{"context": "Other", "state": "success"}, {"context": "Full run", "state": "failure", "created_at": "2026-12-26T11:30:00Z"}]
        # The run of the top was made at 11:00, before the change. A run that is started again keeps the time when it was made, and the same second proves nothing.
        for newest in (run(30, 3), run(30, 3, run_started_at="2026-12-26T12:00:00Z"), run(30, 3, created_at="2026-12-26T11:30:00Z")):
            self.github.written.clear()
            self.github.runs[sha("3")] = [newest]
            self.assertIn("#2: its base was changed after its checks, so it needs a new commit or a new full run of #3.", self.granted(1))
        self.github.written.clear()
        self.github.runs[sha("3")] = [run(30, 3, created_at="2026-12-26T11:30:01Z")]
        self.granted(1, 2)

    def test_a_new_commit_has_no_failed_status(self):
        self.github.statuses[sha("2")] = [{"context": "Full run", "state": "failure", "created_at": "2026-12-26T11:30:00Z"}]
        head = self.github.push(2, 1, head=sha("2-new"))
        self.github.history[sha("3")].add(head)
        _, text = stack_run.grant(self.github)
        self.assertEqual([sha("1"), head], [written[0] for written in self.github.written], text)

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


class Hold(World):
    """The workflow Change of a base names the commit whose checks judged it from another base. That commit, and no other, gets the check Full run as failed."""

    def setUp(self):
        super().setUp()
        self.github.pulls = [pull(7)]
        self.up_to_date()

    def up_to_date(self, *holds: int) -> None:
        """The head of pull request 7 holds every commit of main, and the heads of these pull requests."""
        self.github.push(7, *holds)
        self.github.history[sha("7")] |= self.github.history["main"]

    def held(self, repository: str = REPOSITORY, *written: str) -> str:
        self.github.written.clear()
        text = stack_run.hold(self.github, sha("7"), repository)
        self.assertEqual(list(written), [status[0] for status in self.github.written], text)
        return text

    def test_the_commit_of_the_run_fails_the_check_with_the_reason_and_nothing_else_is_judged(self):
        self.github.pulls.append(pull(8))
        text = self.held(REPOSITORY, sha("7"))
        fields = ("-X", "POST", "-f", "state=failure", "-f", "context=Full run",
                  "-f", "description=The base was changed after the checks. Push a new commit. Below the top of a stack, a new full run of the top counts too.")
        self.assertEqual([(sha("7"), *fields)], self.github.written)
        self.assertIn(f"#7: the base was changed after the checks, so the check 'Full run' failed on {sha('7')}.", text)
        self.assertEqual(["pulls?state=open&per_page=100&page=1", f"compare/main...{sha('7')}?per_page=1", f"statuses/{sha('7')}"], self.github.asked)
        # GitHub takes 140 characters.
        self.assertLessEqual(len(stack_run.MOVED), 140)

    def test_the_failure_is_written_again_for_each_change_and_over_a_passed_check(self):
        # Its time says which runs were made after the latest change.
        self.github.statuses[sha("7")] = [{"context": "Full run", "state": "success"}]
        for _ in range(2):
            self.held(REPOSITORY, sha("7"))

    def test_a_commit_that_is_no_head_of_an_open_pull_request_is_left_alone(self):
        # GitHub rebases the pull requests of a stack after it has moved them, and a pull request can be closed or pushed again.
        for pulls in ([], [pull(7, head=sha("7-new"))], [pull(8)]):
            self.github.pulls = pulls
            self.assertIn("No open pull request from owner/app has the head", self.held())

    def test_a_pull_request_that_is_behind_its_base_is_left_alone(self):
        # GitHub moved it to main after the one below was merged, and main holds a commit that it does not have. The ruleset wants it brought up to date anyway.
        self.github.history["main"].add(sha("merged"))
        self.assertIn(f"The head {sha('7')} of #7 is behind its base, so it needs a new commit anyway", self.held())
        # The commit of the base in the pull request can be older than the branch, so the branch decides.
        self.assertEqual(MAIN, self.github.pulls[0]["base"]["sha"])

    def test_a_pull_request_into_another_branch_is_compared_with_that_branch(self):
        self.github.pulls = [pull(7, 6)]
        self.github.push(6)
        self.assertIn("is behind its base", self.held())
        self.up_to_date(6)
        self.held(REPOSITORY, sha("7"))

    def test_one_pull_request_that_is_up_to_date_is_enough_when_two_have_the_head(self):
        # A status belongs to the commit, so it stands for both.
        self.github.pulls = [pull(7), pull(8, 6, head=sha("7"))]
        self.github.push(6)
        self.assertIn("#7, #8: the base was changed", self.held(REPOSITORY, sha("7")))

    def test_a_pull_request_of_a_fork_is_held(self):
        for repository, named in (("someone/app", "someone/app"), (None, "")):
            self.github.pulls = [pull(7, repository=repository)]
            self.held(named, sha("7"))

    def test_a_fork_cannot_fail_the_commit_of_a_pull_request_of_this_repository(self):
        # A fork can open a pull request with the commit of one of this repository and change its base.
        self.github.pulls = [pull(7), pull(8, head=sha("7"), repository="someone/app")]
        self.held("someone/app")
        self.held(REPOSITORY, sha("7"))
        # A run of this repository says nothing about a commit that only a fork has as a head.
        self.github.pulls = [pull(8, head=sha("7"), repository="someone/app")]
        self.held(REPOSITORY)

    def test_an_answer_that_is_missing_writes_nothing_and_ends_the_job(self):
        ask = self.github.get
        for failing in ("pulls", "compare"):
            def get(path: str, *options: str):
                if path.startswith(failing):
                    raise stack_run.NotProved("GitHub gave no answer")
                return ask(path, *options)
            self.github.get = get
            with self.assertRaises(stack_run.NotProved):
                self.held()
            self.assertEqual([], self.github.written)


class GrantNewTests(World):
    """The check of the many runs goes to the pull requests below the top when the top has run the tests of the whole stack."""

    def setUp(self):
        super().setUp()
        self.github.many = {sha("3"): [run(35, 3)]}
        self.github.jobs[35, 1] = many()

    def granted(self, *numbers: int, name: str = stack_run.TESTS_CHECK) -> str:
        self.github.written.clear()
        whole, text = stack_run.grant(self.github)
        self.assertTrue(whole, text)
        self.assertEqual([sha(str(number)) for number in numbers], [written[0] for written in self.github.written if f"context={name}" in written], text)
        return text

    def test_the_runs_of_the_top_give_the_check_to_every_pull_request_below_it(self):
        self.granted(1, 2)
        fields = ("-X", "POST", "-f", "state=success", "-f", "context=New tests, many runs", "-f", "target_url=https://github.com/owner/app/actions/runs/35",
                  "-f", f"description=The many runs of #3 passed on {sha('3')[:9]}, which holds this commit.")
        self.assertEqual([(sha("1"), *fields), (sha("2"), *fields)], [written for written in self.github.written if "context=New tests, many runs" in written])

    def test_each_of_the_two_checks_comes_without_the_other(self):
        self.github.runs[sha("3")] = [run(30, 3, None)]
        self.granted(1, 2)
        self.granted(name=stack_run.CHECK)
        self.github.runs[sha("3")], self.github.many[sha("3")] = [run(30, 3)], [run(35, 3, "failure")]
        self.assertIn("The newest run of new-tests.yml of #3 has not passed: completed, failure.", self.granted())
        self.granted(1, 2, name=stack_run.CHECK)

    def test_only_a_newest_run_that_passed_and_ran_the_tests_counts(self):
        for runs, words in (([], "#3 has no run of new-tests.yml"), ([run(36, 3, None), run(35, 3)], "in_progress"), ([run(35, 3, "cancelled")], "cancelled")):
            self.github.many[sha("3")] = runs
            self.assertIn(words, self.granted())
        self.github.many[sha("3")] = [run(35, 3)]
        for listed in (many("Left to the top of the stack, New tests, many runs", since=None), many(conclusion="failure"), []):
            self.github.jobs[35, 1] = listed
            self.assertIn("The run 35 of #3 ran no test many times.", self.granted())

    def test_a_run_that_listed_the_tests_of_the_top_alone_gives_nothing(self):
        # The top was opened or checked before it was the top of this stack.
        for since, words in ((sha("2"), f"listed the tests since {sha('2')}, which is no commit of main"), (None, "listed the tests since no commit")):
            self.github.jobs[35, 1] = many(since=since)
            self.assertIn(words, self.granted())
        # Main has moved on, and the older commit of main holds none of the stack.
        self.github.jobs[35, 1] = many(since=OLD_MAIN)
        self.granted(1, 2)

    def test_a_push_to_the_middle_takes_the_check_from_that_pull_request_alone(self):
        new = self.github.push(2, 1, head=sha("2-new"))
        text = self.granted(1)
        self.assertIn(f"#2: the head of #3 does not hold {new}, so it waits for another run there.", text)

    def test_a_check_that_is_there_is_not_written_again(self):
        self.github.statuses[sha("1")] = [{"context": stack_run.TESTS_CHECK, "state": "success"}]
        # The check of the full run is another one.
        self.github.statuses[sha("2")] = [{"context": stack_run.CHECK, "state": "success"}, {"context": stack_run.TESTS_CHECK, "state": "pending"}]
        self.assertIn(f"#1: has the check 'New tests, many runs' on {sha('1')}.", self.granted(2))


class MergedNewTests(World):
    """After a push to main: the tests of a merged part of a stack run there, because the top ran them in a later form."""

    def setUp(self):
        super().setUp()
        self.github.run_tests(3)
        self.github.run_tests(9, since=OLD_MAIN)
        patch = mock.patch.object(device_tests_of_main.time, "sleep")
        patch.start()
        self.addCleanup(patch.stop)

    def decide(self, commit: str) -> tuple[dict[str, str], str]:
        return stack_run.decide_merged(self.github, commit)

    def test_a_whole_stack_lists_no_test_again(self):
        outputs, text = self.decide(self.github.merge(1, 2, 3))
        self.assertEqual({"new_tests": "skip", "base": ""}, outputs, text)
        self.assertNotIn(f"commits/{sha('m2')}/pulls?per_page=100", self.github.asked, "The run of the top answers for the whole stack")

    def test_a_part_of_a_stack_lists_the_tests_of_that_part(self):
        # The second pull request of the part comes in the same push or in a later one.
        for number, words in ((1, "#1 came to main"), (2, "#1, #2 came to main")):
            outputs, text = self.decide(self.github.merge(number))
            self.assertEqual({"new_tests": "run", "base": MAIN}, outputs, text)
            self.assertIn(words, text)

    def test_the_tests_before_the_part_are_not_listed(self):
        self.github.run_tests(1)
        self.assertEqual({"new_tests": "run", "base": sha("m1")}, self.decide(self.github.merge(1, 2))[0])

    def test_a_run_that_listed_the_tests_of_one_pull_request_answers_for_that_one_alone(self):
        self.github.run_tests(2, since=sha("1"))
        self.assertEqual({"new_tests": "run", "base": MAIN}, self.decide(self.github.merge(1, 2))[0], "#1 has no run")
        self.github.run_tests(1)
        self.assertEqual({"new_tests": "skip", "base": ""}, self.decide(self.github.tip)[0], "Each has a run of its own")

    def test_a_run_that_did_not_pass_or_left_the_tests_out_is_no_run(self):
        commit = self.github.merge(1)
        for conclusion in ("failure", "cancelled", None):
            self.github.run_tests(1, conclusion=conclusion)
            self.assertEqual({"new_tests": "run", "base": MAIN}, self.decide(commit)[0], conclusion)
        self.github.run_tests(1)
        self.github.jobs[51, 1] = many("Left to the top of the stack, New tests, many runs", since=None)
        self.assertEqual({"new_tests": "run", "base": MAIN}, self.decide(commit)[0])

    def test_the_way_back_through_main_has_an_end(self):
        # The runs before this question existed do not name the commit since which they listed the tests.
        self.github.run_tests(1, since=None)
        commit = self.github.merge(1)
        self.github.parents[commit] = commit
        self.assertEqual({"new_tests": "skip", "base": ""}, self.decide(commit)[0])
        self.assertEqual(stack_run.STEPS, self.github.asked.count(f"git/commits/{commit}"))
        # Without any run, the pull requests before the end may have none either, so the list starts at the commit before the push.
        del self.github.many[sha("1")]
        outputs, text = self.decide(commit)
        self.assertEqual({"new_tests": "run", "base": ""}, outputs)
        self.assertIn(f"The last {stack_run.STEPS} commits of main lead to no run", text)

    def test_an_answer_that_is_missing_or_cannot_be_read_lists_the_tests_of_the_push(self):
        outputs, text = self.decide(sha("by hand"))
        self.assertEqual({"new_tests": "run", "base": ""}, outputs)
        self.assertIn("0 pull requests were merged as this commit", text)
        # Main holds a part of a stack, and the question stops in the middle.
        self.github.merge(1, 2)
        del self.github.parents[sha("m1")]
        self.assertEqual({"new_tests": "run", "base": ""}, self.decide(self.github.tip)[0])
        for answer in (stack_run.NotProved("GitHub gave no answer"), subprocess.TimeoutExpired("gh", 60), {"message": "Not Found"}, None, [{}]):
            self.github.get = mock.Mock(side_effect=answer) if isinstance(answer, Exception) else mock.Mock(return_value=answer)
            self.assertEqual({"new_tests": "run", "base": ""}, self.decide(sha("m2"))[0], answer)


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
        github = FakeGitHub()
        stack_run.decide(github, 1, sha("1"))
        answers = {f"repos/owner/app/{path}": github.get(path) for path in dict.fromkeys(github.asked)}
        done, output, summary, _ = self.start("place", "1", sha("1"), answers=answers)
        self.assertEqual((0, f"full_run=skip\npictures=skip\nbase={MAIN}\npart=#1, #2, #3\n"), (done.returncode, output), done.stderr)
        self.assertIn("leaves the slow jobs to #3", summary)

    def test_the_place_of_the_new_tests_goes_to_the_output(self):
        github = FakeGitHub()
        github.rules["main"] = rules(stack_run.TESTS_CHECK)
        stack_run.decide_tests(github, 1, sha("1"))
        answers = {f"repos/owner/app/{path}": github.get(path) for path in dict.fromkeys(github.asked)}
        done, output, summary, _ = self.start("tests", "1", sha("1"), answers=answers)
        self.assertEqual((0, f"new_tests=skip\nbase={MAIN}\n"), (done.returncode, output), done.stderr)
        self.assertIn("### New tests, many runs", summary)

    def test_the_answer_for_a_push_to_main_goes_to_the_output(self):
        github = FakeGitHub()
        github.run_tests(9, since=OLD_MAIN)
        commit = github.merge(1, 2)
        stack_run.decide_merged(github, commit)
        answers = {f"repos/owner/app/{path}": github.get(path) for path in dict.fromkeys(github.asked)}
        done, output, summary, _ = self.start("merged", commit, answers=answers)
        self.assertEqual((0, f"new_tests=run\nbase={MAIN}\n"), (done.returncode, output), done.stderr)
        self.assertIn("### New tests, many runs", summary)
        self.assertEqual("new_tests=run\nbase=\n", self.start("merged", commit)[1])

    def test_a_github_that_never_answers_gives_a_full_run_and_no_check(self):
        self.assertEqual("new_tests=run\nbase=\n", self.start("tests", "1", sha("1"))[1])
        done, output, summary, calls = self.start("place", "1", sha("1"))
        self.assertEqual((0, "full_run=run\npictures=run\nbase=\npart=\n", 3), (done.returncode, output, len(calls)), done.stderr)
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

    def test_the_hold_of_a_changed_base_is_written_with_the_command_line_tool(self):
        github = FakeGitHub()
        github.pulls = [pull(7)]
        github.push(7)
        github.history[sha("7")] |= github.history["main"]
        stack_run.hold(github, sha("7"), REPOSITORY)
        answers = {f"repos/owner/app/{path}": github.get(path) for path in dict.fromkeys(github.asked)}
        done, _, summary, calls = self.start("hold", sha("7"), REPOSITORY, answers=answers)
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertEqual([["api", f"repos/owner/app/statuses/{sha('7')}", *github.written[0][1:]]], [call for call in calls if "POST" in call])
        self.assertIn("### Full run", summary)
        self.assertNotEqual(0, self.start("hold", sha("7"), REPOSITORY)[0].returncode, "Without an answer the job fails")

    def test_a_wrong_call_stops_before_any_question(self):
        for arguments in ((), ("place",), ("tests",), ("tests", "1", "main"), ("merged",), ("merged", "main"), ("merged", "1", sha("1")), ("place", "1", "main"),
                          ("place", "one", sha("1")), ("result", "x"), ("grant", "1"), ("hold",), ("hold", sha("1")), ("hold", "main", REPOSITORY), ("other",)):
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
        self.assertEqual({key: f"${{{{ steps.{ask['id']}.outputs.{key} }}}}" for key in ("full_run", "pictures", "base", "part")}, self.jobs[stack_run.PLACE]["outputs"])

    def test_the_full_run_names_the_commit_from_which_the_pictures_are_compared(self):
        step = self.jobs["full-run"]["steps"][-1]
        self.assertTrue(step["name"].startswith(stack_run.STEP))
        self.assertEqual({"NEEDS": "${{ toJSON(needs) }}"}, step["env"])
        self.assertEqual("python3 scripts/stack_run.py result", step["run"])
        base = next(item["env"]["BASE_SHA"] for item in self.jobs["pictures"]["steps"] if "base_pictures.sh" in item.get("run", ""))
        self.assertEqual("${{ needs.stack.outputs.base || github.event.pull_request.base.sha }}", base)
        self.assertEqual(stack_run.STEP + base, step["name"])
        self.assertEqual(stack_run.PICTURE_CHECK, self.jobs["pictures-result"]["name"])
        self.assertTrue((ROOT / stack_run.PICTURES).is_file())

    def test_the_results_of_the_stacks_are_written_by_the_code_of_main_alone(self):
        workflow = yaml.safe_load((WORKFLOWS / "stack-results.yml").read_text(encoding="utf-8"))
        # YAML reads the key "on" as the value true. GitHub runs this event with the workflow file and the code of main.
        names = [yaml.safe_load((WORKFLOWS / file).read_text(encoding="utf-8"))["name"] for file in ("check.yml", stack_run.TESTS_WORKFLOW, "base-change.yml")]
        self.assertEqual({"workflow_run": {"workflows": names, "types": ["completed"]}}, workflow[True])
        (job,) = workflow["jobs"].values()
        self.assertEqual({"contents": "read", "actions": "read", "pull-requests": "read", "statuses": "write"}, job["permissions"])
        self.assertEqual("github.event.workflow_run.conclusion == 'success'", job["if"])
        take, report, hold = job["steps"]
        self.assertEqual({"persist-credentials": False}, take["with"], "No code of a pull request is taken")
        self.assertEqual("python3 scripts/stack_run.py grant", report["run"])
        self.assertEqual({"GH_TOKEN": "${{ github.token }}"}, report["env"], "Nothing of the event reaches the shell")
        changed = f"github.event.workflow_run.name == '{names[2]}'"
        self.assertEqual((changed.replace("==", "!="), changed), (report["if"], hold["if"]))
        # The commit and the repository are what GitHub says about the run, and nothing of the text of a pull request.
        self.assertEqual({"GH_TOKEN": "${{ github.token }}", "HEAD_SHA": "${{ github.event.workflow_run.head_sha }}",
                          "HEAD_REPOSITORY": "${{ github.event.workflow_run.head_repository.full_name }}"}, hold["env"])
        self.assertEqual('python3 scripts/stack_run.py hold "$HEAD_SHA" "$HEAD_REPOSITORY"', hold["run"])
        # A run that is cancelled for a newer one would lose a hold, and a step that may fail would hide it.
        self.assertNotIn("concurrency", {**workflow, **job})
        for part in (job, *job["steps"]):
            self.assertNotIn("continue-on-error", part)

    def test_a_change_of_the_base_only_starts_the_workflow_of_the_results(self):
        workflow = yaml.safe_load((WORKFLOWS / "base-change.yml").read_text(encoding="utf-8"))
        # The event pull_request gives a run no permission to write, and GitHub starts it. It blocks pull_request_target on a public repository.
        self.assertEqual({"pull_request": {"types": ["edited"]}}, workflow[True])
        self.assertEqual({}, workflow["permissions"])
        (job,) = workflow["jobs"].values()
        # A change of the title or of the text has no changes.base. The job is skipped then, the run does not end with success, and Stack results does nothing.
        self.assertEqual("github.event.changes.base && github.event.pull_request.state == 'open'", job["if"])
        self.assertNotIn("permissions", job)
        # No action, no checkout, and nothing of the event in the shell line.
        (step,) = job["steps"]
        self.assertEqual({"name", "run"}, set(step))
        self.assertNotIn("${{", step["run"])
        self.assertEqual(0, subprocess.run(["bash", "-e", "-c", step["run"]], capture_output=True, timeout=60).returncode)

    def test_the_checks_do_not_start_for_a_change_of_the_title(self):
        # Such a run would skip its jobs, and the ruleset counts a job that was skipped as passed.
        events = yaml.safe_load((WORKFLOWS / "check.yml").read_text(encoding="utf-8"))[True]
        self.assertIsNone(events["pull_request"], "GitHub starts the checks when a pull request is opened or gets a commit, and for nothing else")


if __name__ == "__main__":
    unittest.main()
