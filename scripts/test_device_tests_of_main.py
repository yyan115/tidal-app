import base64
import datetime
import hashlib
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

import device_tests_of_main as decision
import outside_device_tests as outside

ROOT = pathlib.Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "device_tests_of_main.py"
WORKFLOWS = ROOT / ".github" / "workflows"
COMMIT, PARENT, HEAD, CODE, TREE, OTHER = ("c" * 40, "a" * 40, "b" * 40, "d" * 40, "1" * 40, "2" * 40)
# The merge of a pull request with main, which its checks have checked out, and the commit of main before COMMIT with the head and the run of its pull request.
MERGE, MERGE_TREE, OLD_HEAD, OLD_CODE = ("e" * 40, "3" * 40, "f" * 40, "9" * 40)
RUN, OLD_RUN = 77, 66
LIST = (ROOT / outside.LIST).read_bytes()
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
LEFT_OUT = ["Android ${{ matrix.api }} tests, part ${{ matrix.part }} of 2"]
NAMES = ["Android 29 tests, part 1 of 2", "Android 29 tests, part 2 of 2", "Android 37.0 tests, part 1 of 2", "Android 37.0 tests, part 2 of 2",
         "Android 29 tests", "Android 37.0 tests"]


def job(name: str, conclusion: str | None = "success", started: str = "10:00", code: str = CODE) -> dict:
    """A job of a run as GitHub lists it. The first step of a job of the matrix with parts names the commit that it had checked out."""
    steps = [f"Take the code of {code}", "Run the device tests"] if "part" in name else ["Set up job"]
    return {"name": name, "conclusion": conclusion, "started_at": f"2026-12-22T{started}:00Z", "completed_at": f"2026-12-22T{started}:30Z",
            "steps": [{"name": step} for step in steps]}


def run(number: int = RUN, event: str = "pull_request", attempts: int = 1, status: str = "completed") -> dict:
    return {"id": number, "event": event, "run_attempt": attempts, "status": status}


def pull(number: int = 5, commit: str = COMMIT, base: str = "main", merged: str | None = "2026-12-22T11:00:00Z", head: str = HEAD) -> dict:
    return {"number": number, "merged_at": merged, "merge_commit_sha": commit, "base": {"ref": base}, "head": {"sha": head}}


def files(**changed: str | None) -> dict[str, tuple[str, str]]:
    """The files of a commit, as mode and content by path. A changed file is given by its path with the new content, or with None when it is gone."""
    whole = {path: ("100644", "first") for path in ("CHANGELOG.md", "app/build.gradle.kts", "app/src/main/App.kt", "scripts/limit.sh", "scripts/test_limits.py")}
    whole[outside.LIST] = ("100644", hashlib.sha1(b"blob %d\0" % len(LIST) + LIST).hexdigest())
    for path, content in changed.items():
        whole[path] = ("100644", content)
        if content is None:
            del whole[path]
    return whole


class FakeGitHub:
    """Answers the questions of the script for a commit of main whose pull request has the proof, and for a pull request that is built on that commit. A test
    changes the answer that it is about."""
    address, wait = "https://github.com/owner/app", 0
    now = datetime.datetime(2026, 12, 22, 12, tzinfo=datetime.timezone.utc)

    def __init__(self):
        self.asked: list[str] = []
        self.jobs = {(RUN, 1): [job("Build"), *(job(name) for name in NAMES)], (OLD_RUN, 1): [job(name, code=OLD_CODE) for name in NAMES]}
        self.trees = {TREE: files(), MERGE_TREE: files(**{"CHANGELOG.md": "second", "scripts/test_new.py": "first"})}
        workflow = {"content": base64.encodebytes(WORKFLOW.encode()).decode()}
        self.answers = {
            f"commits/{COMMIT}": {"sha": COMMIT, "commit": {"tree": {"sha": TREE}}},
            f"commits/{MERGE}": {"sha": MERGE, "commit": {"tree": {"sha": MERGE_TREE}}},
            f"compare/{COMMIT}...main": {"merge_base_commit": {"sha": COMMIT}},
            f"compare/{MERGE}...main": {"merge_base_commit": {"sha": COMMIT}},
            f"commits/{COMMIT}/pulls": [pull()],
            f"commits/{PARENT}/pulls": [pull(4, commit=PARENT, head=OLD_HEAD)],
            f"git/commits/{COMMIT}": {"tree": {"sha": TREE}, "parents": [{"sha": PARENT}]},
            f"git/commits/{PARENT}": {"tree": {"sha": TREE}, "parents": [{"sha": OTHER}]},
            f"git/commits/{CODE}": {"tree": {"sha": TREE}},
            f"git/commits/{OLD_CODE}": {"tree": {"sha": TREE}},
            f"contents/.github/workflows/check.yml?ref={COMMIT}": workflow,
            f"contents/.github/workflows/check.yml?ref={MERGE}": workflow,
        }
        self.set_runs(run())
        self.set_runs(run(OLD_RUN), on=OLD_HEAD)
        for commit in (COMMIT, PARENT):
            self.set_runs(on=commit)

    def set_runs(self, *runs: dict, on: str = HEAD) -> None:
        self.answers[f"actions/workflows/check.yml/runs?head_sha={on}"] = {"total_count": len(runs), "workflow_runs": list(runs)}

    def leave_out(self, number: int = RUN, attempt: int = 1) -> None:
        """The run left the device tests out. The jobs that count them ran and passed."""
        self.jobs[number, attempt] = [job("Build"), *(job(name, "skipped") for name in LEFT_OUT), *(job(name) for name in NAMES[4:])]

    def get(self, path: str):
        self.asked.append(path)
        path = re.sub(r"[?&]per_page=\d+", "", path)
        if found := re.fullmatch(r"git/trees/([0-9a-f]{40})\?recursive=1", path):
            listed = [{"path": path, "mode": mode, "type": "blob", "sha": content} for path, (mode, content) in self.trees[found.group(1)].items()]
            return {"truncated": False, "tree": [{"path": "app", "mode": "040000", "type": "tree", "sha": found.group(1)}, *listed]}
        found = re.fullmatch(r"actions/runs/(\d+)/attempts/(\d+)/jobs&page=(\d+)", path)
        if not found:
            return self.answers[path]
        jobs, page = self.jobs[int(found.group(1)), int(found.group(2))], int(found.group(3))
        # Pages of four jobs, so that the list of a run has more than one.
        return {"total_count": len(jobs), "jobs": jobs[(page - 1) * 4:page * 4]}


class Asks(unittest.TestCase):
    commit = COMMIT

    def setUp(self):
        self.github = FakeGitHub()

    def runs(self, reason: str) -> str:
        skip, text = decision.decide(self.github, self.commit)
        self.assertFalse(skip, text)
        self.assertIn("The device tests run. ", text)
        self.assertIn(reason, text)
        return text

    def skips(self) -> str:
        skip, text = decision.decide(self.github, self.commit)
        self.assertTrue(skip, text)
        return text


class Decision(Asks):
    """The device tests of main are left out only with the whole proof. Each test takes one fact of the proof away."""

    def test_the_same_tree_with_every_device_job_passed_leaves_them_out_and_shows_the_proof(self):
        text = self.skips()
        run_link = "[77](https://github.com/owner/app/actions/runs/77/attempts/1)"
        for proof in ("[#5](https://github.com/owner/app/pull/5)", COMMIT, HEAD, CODE, TREE, run_link, "6 of 6 device jobs"):
            self.assertIn(proof, text)

    def test_device_jobs_that_ran_on_another_input_run_them(self):
        # The checks of a pull request that is behind its base ran on the merge of the two, which has other files than its head and than main after the merge.
        self.github.answers[f"git/commits/{CODE}"] = {"tree": {"sha": OTHER}}
        self.github.trees[OTHER] = files(**{"app/src/main/App.kt": "second"})
        text = self.runs("1 of 1 changed files can reach the device tests: `app/src/main/App.kt`.")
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
            self.runs("No run of the checks on the head of pull request #5 is of the pull request")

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
        self.assertEqual(9, len(questions))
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
        for commit in (COMMIT, MERGE):
            self.github = FakeGitHub()
            decision.decide(self.github, commit)
            questions = {re.sub(r"[?&]per_page=\d+", "", question) for question in self.github.asked}
            asked = [path for path in self.github.answers if path in questions]
            self.assertGreater(len(asked), 5)
            for path in asked:
                for answer in ({"message": "Not Found"}, [], None):
                    github = FakeGitHub()
                    github.answers[path] = answer
                    self.assertFalse(decision.decide(github, commit)[0], f"{commit} {path} {answer}")

    def test_a_result_that_is_a_week_old_runs_them(self):
        self.github.now += datetime.timedelta(days=decision.DAYS - 1)
        self.skips()
        self.github.now += datetime.timedelta(days=1)
        self.runs("passed 7 days ago, and a result counts for 7 days")

    def test_a_pull_request_that_left_them_out_leads_to_the_commit_of_main_before_it(self):
        self.github.leave_out()
        text = self.skips()
        self.assertIn("actions/runs/77/attempts/1) left the device tests out", text)
        self.assertIn("actions/runs/66/attempts/1), 6 of 6 device jobs passed", text)
        # The commit before has another input, so its result says nothing about this one.
        self.github.answers[f"git/commits/{PARENT}"]["tree"]["sha"] = OTHER
        self.github.trees[OTHER] = files(**{"scripts/limit.sh": "second"})
        self.runs("`scripts/limit.sh`")

    def test_a_part_of_a_stack_that_was_merged_without_the_top_runs_them(self):
        # The checks of the pull request left the device tests to the full run of the top, which had other files. Main tests the files that it has now.
        self.github.leave_out()
        self.github.answers[f"git/commits/{PARENT}"]["tree"]["sha"] = OTHER
        self.github.trees[OTHER] = files(**{"app/src/main/App.kt": "before the stack"})
        self.assertIn("actions/runs/77/attempts/1) left the device tests out", self.runs("`app/src/main/App.kt`"))

    def test_the_way_back_ends_after_some_commits(self):
        self.github.leave_out()
        self.github.leave_out(OLD_RUN)
        # The commit before the first one is the first one again, and none of them has a result.
        self.github.answers[f"git/commits/{PARENT}"]["parents"][0]["sha"] = COMMIT
        self.runs("The last 10 commits of main left the device tests out")

    def test_a_run_that_left_them_out_first_and_ran_them_when_it_was_started_again_counts_as_neither(self):
        self.github.set_runs(run(attempts=2))
        self.github.leave_out()
        self.github.jobs[RUN, 2] = [job(name) for name in NAMES]
        self.runs(f"has 0 jobs with the name '{NAMES[0]}'")
        self.github.leave_out(attempt=2)
        self.skips()

    def test_a_skipped_job_beside_a_device_job_is_no_run_that_left_them_out(self):
        self.github.jobs[RUN, 1] = [job(LEFT_OUT[0], "skipped"), job(NAMES[0], "failure"), *(job(name) for name in NAMES[1:])]
        self.runs(f"'{NAMES[0]}' ended with failure")
        self.github.jobs[RUN, 1] = [job(LEFT_OUT[0], "failure")]
        self.runs(f"has 0 jobs with the name '{NAMES[0]}'")


class PullRequest(Asks):
    """A pull request takes the result of the device tests of main when it changes only files that cannot reach them."""
    commit = MERGE

    def change(self, **changed: str | None) -> None:
        self.github.trees[MERGE_TREE] = files(**changed)

    def test_files_that_cannot_reach_the_device_tests_leave_them_out_and_the_summary_names_them(self):
        text = self.skips()
        for proof in (MERGE, COMMIT, CODE, "`CHANGELOG.md`, `scripts/test_new.py`", "[#5](https://github.com/owner/app/pull/5)", "6 of 6 device jobs"):
            self.assertIn(proof, text)

    def test_every_kind_of_input_runs_them(self):
        inputs = {
            "code of a module": "app/src/main/kotlin/App.kt", "resources": "app/src/main/res/values/strings.xml", "code of core": "core/src/main/kotlin/Core.kt",
            "device tests": "app/src/androidTest/kotlin/HomeTest.kt", "parts of the device tests": "app/src/androidTest/assets/device-test-parts.json",
            "helpers of the tests": "app/src/sharedTest/kotlin/Fake.kt", "unit tests": "app/src/test/kotlin/RuleTest.kt",
            "answers for the tests": "core/src/test/resources/fixtures/live/home.json", "rules of Lint": "lint-rules/src/main/kotlin/Rules.kt",
            "build file": "build.gradle.kts", "build file of a module": "core/build.gradle.kts", "settings of the build": "gradle.properties",
            "versions of the libraries": "gradle/libs.versions.toml", "locked libraries": "gradle/verification-metadata.xml", "Gradle": "gradlew",
            "version of the app": "VERSION", "licence in the app": "LICENSE", "library licence in the app": "docs/licenses/Apache-2.0.txt",
            "checks": ".github/workflows/check.yml", "action": ".github/actions/run-on-emulator/action.yml", "script of a device job": "scripts/run_device_tests.sh",
            "stand-in for a watch": "scripts/watch_standin/Listener.java", "script that reads the results": "scripts/check_job_times.py",
            "time budgets": ".github/time-budgets.json", "limits": ".github/limits.json", "table of the limits": "scripts/limits.tsv",
            "required checks": ".github/required-checks.txt", "decision": "scripts/device_tests_of_main.py", "reader of the list": "scripts/outside_device_tests.py",
            "count of the parts": "scripts/device_result.sh", "new script": "scripts/something_new.py", "new workflow": ".github/workflows/new.yml",
            "new folder": "docs/new/page.md", "new file at the top": "NEW.md", "file with a listed name in another place": "app/CHANGELOG.md",
            "folder with the name of a listed file": "CHANGELOG.md/new", "test of the scripts in a folder": "scripts/test_new/tool.py",
        }
        for kind, path in inputs.items():
            self.change(**{"CHANGELOG.md": "second", path: "second"})
            self.assertIn(f"`{path}`", self.runs("1 of 2 changed files can reach the device tests"), kind)

    def test_an_input_that_is_gone_or_has_another_mode_runs_them(self):
        self.change(**{"app/src/main/App.kt": None})
        self.runs("`app/src/main/App.kt`")
        # An input that moves to a listed place is gone from its own.
        self.change(**{"scripts/limit.sh": None, "scripts/test_limit.py": "first"})
        self.runs("1 of 2 changed files can reach the device tests: `scripts/limit.sh`")
        self.change()
        self.github.trees[MERGE_TREE]["scripts/limit.sh"] = ("100755", "first")
        self.runs("`scripts/limit.sh`")

    def test_a_pull_request_cannot_put_its_own_files_on_the_list(self):
        # The list of the pull request is another one than the list of main, which decides.
        self.change(**{outside.LIST: "second", "scripts/something_new.py": "first"})
        self.runs(f"The commit has another {outside.LIST} than the one that decides")
        self.change(**{outside.LIST: None})
        self.runs(f"The commit has another {outside.LIST} than the one that decides")

    def test_a_list_that_names_itself_or_the_decision_leaves_nothing_out(self):
        scripts = ("device_tests_of_main.py", "outside_device_tests.py", "device_result.sh")
        self.assertEqual({outside.LIST, ".github/workflows/check.yml", *(f"scripts/{name}" for name in scripts)}, set(decision.OWN))
        for path in decision.OWN:
            text = LIST + f"{path} | A way around\n".encode()
            with tempfile.TemporaryDirectory() as folder, mock.patch.object(decision, "ROOT", pathlib.Path(folder)):
                (pathlib.Path(folder) / ".github").mkdir()
                (pathlib.Path(folder) / outside.LIST).write_bytes(text)
                identifier = hashlib.sha1(b"blob %d\0" % len(text) + text).hexdigest()
                self.change(**{outside.LIST: identifier, "CHANGELOG.md": "second"})
                self.github.trees[TREE] = files(**{outside.LIST: identifier})
                self.runs(f"{outside.LIST} names a file that makes the decision")

    def test_the_files_are_held_against_the_commit_of_main_under_a_whole_stack(self):
        # The commit of main that the pull request holds is the one under the stack, so the changes of the pull requests below it count as well.
        self.github.answers[f"compare/{MERGE}...main"] = {"merge_base_commit": {"sha": PARENT}}
        self.assertIn("actions/runs/66/attempts/1), 6 of 6", self.skips())
        self.github.answers[f"git/commits/{PARENT}"]["tree"]["sha"] = OTHER
        self.github.trees[OTHER] = files(**{"app/src/main/App.kt": "before the change below"})
        self.runs("`app/src/main/App.kt`")

    def test_a_list_of_files_that_is_cut_runs_them(self):
        answer = self.github.get
        for truncated in (True, None):
            self.github.get = lambda path: {**answer(path), "truncated": truncated} if "git/trees" in path else answer(path)
            self.runs("GitHub did not list every file")

    def test_a_result_of_main_that_is_no_proof_runs_them(self):
        self.github.jobs[RUN, 1] = [job(name, "failure" if name == NAMES[2] else "success") for name in NAMES]
        self.runs(f"'{NAMES[2]}' ended with failure in the first attempt of run 77")
        self.github.set_runs(run(status="in_progress"))
        self.runs("has not ended")

    def test_a_device_job_that_failed_on_that_commit_of_main_runs_them(self):
        by_hand = run(80, event="workflow_dispatch", attempts=2, status="in_progress")
        self.github.set_runs(by_hand, on=COMMIT)
        for conclusion, attempt in (("failure", 1), ("timed_out", 2)):
            for number in (1, 2):
                self.github.jobs[80, number] = [job(NAMES[1], conclusion if number == attempt else None), job(NAMES[2], "cancelled")]
            self.runs(f"'{NAMES[1]}' ended with {conclusion} in run 80")
        # A run that has not ended says nothing yet, and another job says nothing about the device tests.
        for number in (1, 2):
            self.github.jobs[80, number] = [job("Build", "failure"), job(NAMES[1], None), job(NAMES[2])]
        self.skips()

    def test_a_name_of_a_file_cannot_write_into_the_summary(self):
        self.change(**{"app/a\n::error::b|c`d": "first"})
        self.assertIn("`app/a\\n::error::b\\|c'd`", self.runs("1 of 1 changed files"))
        self.change(**{f"app/{number:02}": "first" for number in range(12)})
        self.assertIn("`app/09` and 2 more", self.runs("12 of 12 changed files"))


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
        told = {f"repos/owner/app/{path}": FakeGitHub().get(path) if "/attempts/" not in path else {"total_count": 7, "jobs": github.jobs[RUN, 1]} for path in github.asked}
        # The script reads the clock of the computer, and a result counts for a few days only. So these answers are of yesterday, and not of a day that passes.
        yesterday = datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(days=1)
        return json.loads(json.dumps(told).replace("2026-12-22", yesterday.strftime("%Y-%m-%d")))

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


def holds(condition: str, event: str, output: str, cancelled: bool = False, full_run: str = "", pictures: str = "") -> bool:
    """The value of the condition of a job in a run of an event, with the outputs of the decision and of the place in the stack."""
    text = condition.removeprefix("${{").removesuffix("}}")
    for expression, value in (("needs.device-decision.outputs.device_tests", repr(output)), ("needs.stack.outputs.full_run", repr(full_run)),
                              ("needs.stack.outputs.pictures", repr(pictures)), ("github.event_name", repr(event)), ("github.workflow", "'Check'"), ("always()", "True"),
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
        self.assertEqual({"device": len(matrix["api"]) * len(matrix["part"]), "device-result": len(matrix["api"]), decision.LEFT_OUT: 1},
                         {key: len(found) for key, found in names.items()})
        self.assertEqual([self.jobs["device"]["name"]], names[decision.LEFT_OUT])
        self.assertIn("Android 37.0 device tests, part 8 of 8", names["device"])
        self.assertIn("Android 29 device tests", names["device-result"])

    def test_the_first_step_of_a_device_job_names_the_commit_that_it_takes(self):
        first, *others = self.jobs["device"]["steps"]
        self.assertEqual(decision.STEP + "${{ github.sha }}", first["name"])
        self.assertTrue(first["uses"].startswith("actions/checkout@"))
        # Without a ref the action takes the commit that the name says, and nothing takes another one after it.
        self.assertEqual({"persist-credentials": False}, first["with"])
        self.assertFalse([step for step in others if "checkout" in f"{step.get('uses')} {step.get('run')}" or decision.STEP in step.get("name", "")])

    def test_no_event_but_a_push_and_a_pull_request_can_leave_out_the_device_tests(self):
        for key in decision.JOBS:
            for event in ("workflow_dispatch", "schedule", "merge_group"):
                for output in ("", "run", "skip"):
                    self.assertTrue(holds(self.jobs[key]["if"], event, output), f"{key} {event} {output!r}")

    def test_they_are_left_out_only_for_the_word_skip(self):
        for event in ("push", "pull_request"):
            for key in decision.JOBS:
                # The output is empty when the job of the decision failed or was stopped.
                for output in ("", "run", "Skip", "true"):
                    self.assertTrue(holds(self.jobs[key]["if"], event, output), f"{key} {event} {output!r}")
            self.assertFalse(holds(self.jobs["device"]["if"], event, "skip"), event)
        self.assertFalse(holds(self.jobs["device-result"]["if"], "push", "skip"))

    def test_the_required_checks_report_for_a_pull_request_that_left_the_device_tests_out(self):
        # GitHub gives a matrix that is skipped one name without its values, and the ruleset would wait for the name of each version without an end.
        result = self.jobs["device-result"]
        self.assertTrue(holds(result["if"], "pull_request", "skip"))
        step = result["steps"][-1]
        self.assertEqual("${{ needs.device-decision.outputs.device_tests }}", step["env"]["DEVICE_TESTS"])
        self.assertEqual("${{ needs.device.result }}", step["env"]["DEVICE_JOBS"])
        self.assertTrue(step["run"].startswith("scripts/device_result.sh "))

    def test_a_cancelled_run_starts_no_device_job_and_still_reports_the_result(self):
        self.assertFalse(holds(self.jobs["device"]["if"], "pull_request", "", cancelled=True))
        self.assertTrue(holds(self.jobs["device-result"]["if"], "pull_request", "", cancelled=True))

    def test_the_decision_is_made_for_a_push_and_a_pull_request_and_nothing_else_waits_for_it(self):
        job = self.jobs["device-decision"]
        for event in ("push", "pull_request", "workflow_dispatch", "schedule", "merge_group"):
            self.assertEqual(event in ("push", "pull_request"), holds(job["if"], event, ""), event)
            self.assertFalse(holds(job["if"], event, "", cancelled=True), event)
        # The place in the stack is skipped after a push and can fail. GitHub skips a job after that unless its condition names the state of the run.
        self.assertEqual("stack", job["needs"])
        self.assertIn("!cancelled()", job["if"])
        self.assertEqual(["stack", "device-decision"], list(self.jobs)[:2], "Other jobs wait for these two, so they stand first")
        self.assertEqual("${{ steps.decision.outputs.device_tests }}", job["outputs"]["device_tests"])
        self.assertEqual("decision", job["steps"][-1]["id"])
        waiting = [key for key, other in self.jobs.items() if "device-decision" in str(other.get("needs", ""))]
        # The check of a full run and the time check wait for every job. The other jobs do not wait for the decision.
        self.assertEqual(["device", "device-result", "full-run", "budgets"], waiting)

    def test_a_pull_request_below_the_top_of_a_stack_starts_no_device_job_and_still_reports_the_result(self):
        for output in ("", "run", "skip"):
            self.assertFalse(holds(self.jobs["device"]["if"], "pull_request", output, full_run="skip"))
            self.assertTrue(holds(self.jobs["device-result"]["if"], "pull_request", output, full_run="skip"))
        self.assertEqual("${{ needs.stack.outputs.full_run }}", self.jobs["device-result"]["steps"][-1]["env"]["FULL_RUN"])

    def test_main_tests_a_part_of_a_stack_itself(self):
        # The job that finds the place in a stack is skipped on a push, so its output is empty. Every job of the checks runs then. The device tests run unless they are
        # proved, and the pull request that left them to the top of its stack proves nothing (see the test of a part of a stack above).
        self.assertFalse(holds(self.jobs["stack"]["if"], "push", ""))
        for key, job in self.jobs.items():
            if key not in ("stack", "regression", "full-run"):
                self.assertTrue(holds(job.get("if", "always()"), "push", "run"), key)

    def test_a_pull_request_is_judged_by_the_script_and_the_list_of_main(self):
        take, ask = self.jobs["device-decision"]["steps"]
        self.assertTrue(take["uses"].startswith("actions/checkout@"))
        self.assertEqual("${{ github.event_name == 'pull_request' && 'main' || github.sha }}", take["with"]["ref"])
        # The question is about the commit that the other jobs of the run have checked out, and the script is started as the one of an earlier main is.
        self.assertEqual("${{ github.sha }}", ask["env"]["COMMIT"])
        self.assertEqual('python3 scripts/device_tests_of_main.py "$COMMIT"', ask["run"])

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


class NightlyRun(unittest.TestCase):
    """The nightly run runs every device test on main, also after changes whose checks left them out. It has no way to leave one out."""

    def setUp(self):
        self.nightly, self.checks = workflow("nightly.yml"), workflow("check.yml")["jobs"]
        self.device = self.nightly["jobs"]["device"]

    def script(self, job: dict) -> str:
        """The commands that a job runs on its emulator."""
        return next(step for step in job["steps"] if step.get("uses") == "./.github/actions/run-on-emulator")["with"]["script"]

    def test_it_starts_every_night_on_main(self):
        # GitHub starts a schedule on the newest commit of the default branch.
        times = [entry["cron"].split() for entry in self.nightly[True]["schedule"]]
        self.assertTrue([time for time in times if time[0].isdigit() and time[1].isdigit() and time[2:] == ["*", "*", "*"]], times)
        for step in self.device["steps"]:
            self.assertNotIn("ref", step.get("with", {}))

    def test_it_never_asks_whether_the_device_tests_can_be_left_out(self):
        text = (WORKFLOWS / "nightly.yml").read_text(encoding="utf-8")
        for word in ("device_tests_of_main", "outside_device_tests", "outside-device-tests", "device-decision", "check.yml", "device_tests ="):
            self.assertNotIn(word, text)
        self.assertEqual(["start", "device-build"], self.device["needs"])
        # A run of the schedule has no inputs, so the condition holds in every night, also after a failed build (see also scripts/test_nightly_jobs.py).
        self.assertEqual("${{ needs.start.outputs.run != 'false' && !cancelled() && !inputs.queues_only && (inputs.only || 'everything') == 'everything' }}",
                         self.device["if"])
        for step in self.device["steps"]:
            self.assertIn(step.get("if"), (None, "always()"), step.get("name"))
            self.assertNotIn("continue-on-error", step)

    def test_it_runs_every_test_on_every_android_version_of_the_checks(self):
        self.assertLessEqual(set(map(str, self.checks["device"]["strategy"]["matrix"]["api"])), set(map(str, self.device["strategy"]["matrix"]["api"])))
        self.assertNotIn("exclude", self.device["strategy"]["matrix"])
        # The script gets the version, a number of parts and the part of the job, and the matrix has a job for every part of every pair, so that every part
        # runs (scripts/test_run_device_tests.py). With FULL_MATRIX a part runs every row of the matrix, every size of the lists, the tour of the screens
        # and the crawler.
        parts = self.device["strategy"]["matrix"]["part"]
        self.assertEqual(list(range(1, len(parts) + 1)), parts)
        self.assertRegex(self.script(self.device), rf'"The device tests" scripts/run_device_tests\.sh \$\{{\{{ matrix\.api \}}\}} {len(parts)} \$PART \|\| code=\$\?\n')
        self.assertEqual("1", next(step for step in self.device["steps"] if "FULL_MATRIX" in step.get("env", {}))["env"]["FULL_MATRIX"])

    def test_it_runs_the_checks_from_outside_the_app_too(self):
        # The parts of the checks run these scripts after the tests. The check of the times is about the parts alone.
        scripts = set(re.findall(r"scripts/check_\w+\.sh", self.script(self.checks["device"])))
        self.assertEqual({"scripts/check_outside_events.sh", "scripts/check_first_press.sh"}, scripts)
        lines = self.script(self.device).splitlines()
        for script in scripts:
            # They run after a failed test as well, and each failure fails the job (see ChecksAfterTheDeviceTests of scripts/test_nightly_jobs.py).
            self.assertTrue([line for line in lines if line.startswith("scripts/limit.sh ") and line.endswith(f" {script} || code=1")], script)


if __name__ == "__main__":
    unittest.main()
