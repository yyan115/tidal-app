#!/usr/bin/env python3
"""Decides whether the device tests have to run for a commit, and shows the proof.

The checks ask for a push to main and for a pull request. The device tests take most of the runners of a run, and on inputs that they passed on before they
prove nothing new. So they are left out when GitHub shows that they passed on a commit whose files are the same, except for files that cannot reach them.

.github/outside-device-tests.txt lists the files that cannot reach them. The device jobs delete these files before they start
(scripts/outside_device_tests.py), so a result never depends on one of them. Every other file is an input: the code and the resources of every module, the
build files, the workflow of the checks, its actions and scripts, the time budgets, the list and this script. A pull request that changes one input runs the
device tests, and so does one that changes the list, because the list is no part of itself. The checks of a pull request take this script and the list from
main and not from the pull request.

The device tests are left out when GitHub shows all of this:

1. A commit of main has the inputs of the commit. After a push it is the commit itself. For a pull request it is the commit of main that it is built on.
2. One pull request was merged as that commit of main. A pull request of a stack counts as well, although it goes into the branch of the one below it: when
   the stack merges, GitHub puts one commit for each of its pull requests on main.
3. Every run of the checks on the head of that pull request has ended, and one of them is the run of the pull request.
4. In the first attempt of each of these runs every device job and every job that counts them passed, no later attempt ran one of them again, and the result is
   less than DAYS days old. The names of the jobs come from the workflow file of the commit, so a job that is missing is found.
5. Every device job of these runs had checked out one and the same commit, and that commit has the inputs too. A pull request is checked on a merge of its
   head with its base, which GitHub names nowhere in its answers about the run, so each device job writes the commit into the name of its first step.
6. No device job failed in another run of the checks on that commit of main.

When the pull request of that commit left the device tests out itself, the same questions go to the commit of main before it, for up to STEPS commits.

In every other case the device tests run, and so they do when GitHub does not answer or when an answer cannot be read. The script then says what is missing.
A run of the checks that is started by hand never asks, so it runs the device tests at any time. The nightly run never asks either.

Usage: scripts/device_tests_of_main.py COMMIT
GITHUB_REPOSITORY and GH_TOKEN say where to ask. The decision is written to GITHUB_OUTPUT as device_tests=skip or device_tests=run, and the decision with its
proof to GITHUB_STEP_SUMMARY. DECISION_WAIT_SECONDS is the time between two tries of a question, 5 when it is not set.
"""
import base64
import datetime
import hashlib
import itertools
import json
import os
import pathlib
import re
import subprocess
import sys
import time

import yaml

from outside_device_tests import LIST, Outside

ROOT = pathlib.Path(__file__).resolve().parent.parent
MAIN = "main"
WORKFLOW = "check.yml"
# The files that make and count the decision. A list that names one of them is wrong, and nothing is left out then.
OWN = (LIST, f".github/workflows/{WORKFLOW}", "scripts/device_tests_of_main.py", "scripts/outside_device_tests.py", "scripts/device_result.sh")
# The jobs of the workflow that are left out, and so the jobs that must have passed on the same code.
JOBS = ("device", "device-result")
# The name of the first step of a device job. The commit that the job had checked out follows it.
STEP = "Take the code of "
# The key of the one name that GitHub gives all device jobs when they are left out. The matrix is not written out in it.
LEFT_OUT = "left out"
TRIES = 3
# The runner, the emulator and the images of Android change without a commit. The nightly run meets such a change in the next night, and an old result says
# nothing about it.
DAYS = 7
# The commits of main that are asked, one after the other, while each of them left the device tests out.
STEPS = 10


class NotProved(Exception):
    """A fact that GitHub does not show, so the device tests run."""


class GitHub:
    def __init__(self, repository: str, wait: float):
        self.repository = repository
        self.address = f"https://github.com/{repository}"
        self.wait = wait
        self.now = datetime.datetime.now(datetime.timezone.utc)

    def get(self, path: str, *options: str):
        """The answer of the GitHub API for a path of the repository. A question without an answer is asked again. The options are those of gh, such as the
        fields of a commit status that is written."""
        for attempt in range(1, TRIES + 1):
            done = subprocess.run(["gh", "api", f"repos/{self.repository}/{path}", *options], capture_output=True, text=True, timeout=60)
            if done.returncode == 0:
                return json.loads(done.stdout)
            if attempt < TRIES:
                time.sleep(self.wait)
        raise NotProved(f"GitHub gave no answer for {path}: {(done.stderr or done.stdout).strip()[:300]}")


def pull_request(github, commit: str) -> dict:
    """The pull request that was merged as the commit. GitHub can need some seconds after a merge until it names it."""
    for attempt in range(1, TRIES + 1):
        merged = [pull for pull in github.get(f"commits/{commit}/pulls?per_page=100")
                  if pull.get("merged_at") and pull["merge_commit_sha"] == commit]
        if merged:
            break
        if attempt < TRIES:
            time.sleep(github.wait)
    if len(merged) != 1:
        raise NotProved(f"{len(merged)} pull requests were merged as this commit, and the proof needs one.")
    return merged[0]


def device_jobs(workflow: str) -> dict[str, list[str]]:
    """The names that each job of JOBS has in the runs of a workflow file, with its matrix written out."""
    jobs, names = yaml.safe_load(workflow)["jobs"], {}
    for key in JOBS:
        if key not in jobs:
            raise NotProved(f"The workflow of the commit has no job {key}.")
        matrix, names[key] = jobs[key]["strategy"]["matrix"], []
        for values in itertools.product(*matrix.values()):
            name = jobs[key]["name"]
            for variable, value in zip(matrix, values):
                name = re.sub(r"\$\{\{\s*matrix\." + re.escape(variable) + r"\s*\}\}", str(value), name)
            names[key].append(name)
    every = [name for key in JOBS for name in names[key]]
    if not all(names.values()) or any("${{" in name for name in every) or len(set(every)) != len(every):
        raise NotProved("The names of the device jobs could not be read from the workflow of the commit.")
    return {**names, LEFT_OUT: [jobs[JOBS[0]]["name"]]}


def jobs_of(github, run: int, attempt: int) -> list[dict]:
    """The jobs of one attempt of a run. GitHub answers with an error when it is asked for a hundred jobs of a run with 275 of them that was started again (seen on
    2026-12-27), so a page has fifty."""
    jobs: list[dict] = []
    for page in itertools.count(1):
        answer = github.get(f"actions/runs/{run}/attempts/{attempt}/jobs?per_page=50&page={page}")
        jobs += answer["jobs"]
        if len(jobs) >= answer["total_count"] or not answer["jobs"]:
            return jobs


def named(jobs: list[dict], name: str, where: str) -> dict:
    found = [job for job in jobs if job["name"] == name]
    if len(found) != 1:
        raise NotProved(f"{where} has {len(found)} jobs with the name '{name}', and the proof needs one.")
    return found[0]


def code_of(job: dict, where: str) -> str:
    """The commit that a device job had checked out, from the name of its step."""
    found = [step["name"].removeprefix(STEP) for step in job["steps"] if step["name"].startswith(STEP)]
    if len(found) != 1 or not re.fullmatch(r"[0-9a-f]{40}", found[0]):
        raise NotProved(f"'{job['name']}' of {where} does not say which commit it had checked out.")
    return found[0]


def left_out(jobs: list[dict], names: dict[str, list[str]]) -> bool:
    """Whether an attempt of a run left the device tests out. GitHub then lists one skipped job for all of them, with the name as the workflow writes it."""
    skipped = [job for job in jobs if job["name"] in names[LEFT_OUT] and job["conclusion"] == "skipped"]
    return len(skipped) == 1 and not any(job["name"] in names[JOBS[0]] for job in jobs)


def check_run(github, run: dict, names: dict[str, list[str]]) -> str | None:
    """The commit that every device job of the run had checked out, or None when the run left them out. Fails unless each of them passed in the first attempt of
    the run and never ran again."""
    if run["status"] != "completed":
        raise NotProved(f"Run {run['id']} of the checks on the same code has not ended.")
    attempts = [jobs_of(github, run["id"], attempt) for attempt in range(1, run["run_attempt"] + 1)]
    if all(left_out(jobs, names) for jobs in attempts):
        return None
    passed = {name: named(attempts[0], name, f"The first attempt of run {run['id']}") for key in JOBS for name in names[key]}
    for name, job in passed.items():
        if job["conclusion"] != "success":
            raise NotProved(f"'{name}' ended with {job['conclusion']} in the first attempt of run {run['id']}.")
        age = (github.now - datetime.datetime.fromisoformat(job["completed_at"].replace("Z", "+00:00"))).days
        if age >= DAYS:
            raise NotProved(f"'{name}' of run {run['id']} passed {age} days ago, and a result counts for {DAYS} days.")
    for attempt, later in enumerate(attempts[1:], 2):
        for name, job in passed.items():
            # GitHub lists a job that did not run again with the times of the attempt that ran it.
            listed = named(later, name, f"Attempt {attempt} of run {run['id']}")
            if any(listed[key] != job[key] for key in ("started_at", "completed_at", "conclusion")):
                raise NotProved(f"'{name}' ran again in attempt {attempt} of run {run['id']}.")
    codes = {code_of(passed[name], f"run {run['id']}") for name in names[JOBS[0]]}
    if len(codes) != 1:
        raise NotProved(f"The device jobs of run {run['id']} had {len(codes)} commits checked out, and the proof needs one.")
    return codes.pop()


def runs_on(github, commit: str, workflow: str = WORKFLOW) -> list[dict]:
    """Every run of the checks, or of another workflow, on a commit."""
    answer = github.get(f"actions/workflows/{workflow}/runs?head_sha={commit}&per_page=100")
    if len(answer["workflow_runs"]) != answer["total_count"]:
        raise NotProved(f"The list of the runs of the checks on {commit} is not complete.")
    return answer["workflow_runs"]


def shown(paths: list[str]) -> str:
    """The first paths of a list in a form that can stand in a table and in the log, whatever characters a name has."""
    names = [json.dumps(path)[1:-1].replace("|", "\\|").replace("`", "'") for path in paths[:10]]
    return ", ".join(f"`{name}`" for name in names) + (f" and {len(paths) - 10} more" if len(paths) > 10 else "")


class Inputs:
    """The files of a commit, to hold the files of other commits against."""

    def __init__(self, github, tree: str):
        self.github, self.tree = github, tree
        self.trees: dict[str, dict[str, tuple[str, str]]] = {}

    def files(self, tree: str) -> dict[str, tuple[str, str]]:
        """The mode and the content of every file of a tree, by its path."""
        if tree not in self.trees:
            answer = self.github.get(f"git/trees/{tree}?recursive=1")
            if answer["truncated"] is not False:
                raise NotProved(f"GitHub did not list every file of the tree {tree}.")
            self.trees[tree] = {entry["path"]: (entry["mode"], entry["sha"]) for entry in answer["tree"] if entry["type"] != "tree"}
        return self.trees[tree]

    def outside(self) -> Outside:
        """The list of the files that cannot reach the device tests. The one of this checkout counts, and the commit must have the same."""
        content = (ROOT / LIST).read_bytes()
        # The identifier that git gives the content of a file.
        identifier = hashlib.sha1(b"blob %d\0" % len(content) + content).hexdigest()
        if self.files(self.tree).get(LIST, ("", ""))[1] != identifier:
            raise NotProved(f"The commit has another {LIST} than the one that decides.")
        outside = Outside(content.decode("utf-8"))
        if any(outside.covers(path) for path in OWN):
            raise NotProved(f"{LIST} names a file that makes the decision.")
        return outside

    def differing(self, tree: str) -> list[str]:
        """The files that are not the same in another tree. Fails when one of them can reach the device tests."""
        if tree == self.tree:
            return []
        here, there, outside = self.files(self.tree), self.files(tree), self.outside()
        changed = sorted(path for path in here.keys() | there.keys() if here.get(path) != there.get(path))
        reaching = [path for path in changed if not outside.covers(path)]
        if reaching:
            raise NotProved(f"{len(reaching)} of {len(changed)} changed files can reach the device tests: {shown(reaching)}.")
        return changed


def tested(github, commit: str, inputs: Inputs, names: dict[str, list[str]], facts: list[tuple[str, str]]) -> bool:
    """Whether the device tests passed on the inputs in the checks of the pull request that was merged as the commit of main. False when these checks left them
    out."""
    pull = pull_request(github, commit)
    head = pull["head"]["sha"]
    facts.append(("Merged pull request", f"[#{pull['number']}]({github.address}/pull/{pull['number']}), head {head}"))
    runs, passed = runs_on(github, head), False
    if not any(run["event"] == "pull_request" for run in runs):
        raise NotProved(f"No run of the checks on the head of pull request #{pull['number']} is of the pull request.")
    count = sum(len(names[key]) for key in JOBS)
    for run in runs:
        code, link = check_run(github, run, names), f"[{run['id']}]({github.address}/actions/runs/{run['id']}/attempts/1)"
        if code is None:
            facts.append(("Run of the checks", f"{link} left the device tests out"))
            continue
        tree = github.get(f"git/commits/{code}")["tree"]["sha"]
        facts.append(("Run of the checks", f"{link}, {count} of {count} device jobs passed in the first attempt and none ran again, on commit {code}, "
                      f"tree {tree}"))
        inputs.differing(tree)
        passed = True
    return passed


def no_failure_on(github, commit: str, names: dict[str, list[str]]) -> None:
    """Fails when a run of the checks on the commit of main itself had a device job that failed. A run that has not ended says nothing yet."""
    for run in runs_on(github, commit):
        for attempt in range(1, run["run_attempt"] + 1):
            for job in jobs_of(github, run["id"], attempt):
                if job["conclusion"] in ("failure", "timed_out") and any(job["name"] in names[key] for key in JOBS):
                    raise NotProved(f"'{job['name']}' ended with {job['conclusion']} in run {run['id']} on commit {commit} of main.")


def prove(github, commit: str, facts: list[tuple[str, str]]) -> None:
    """Adds each fact that GitHub shows to the list, and stops with NotProved at the first one that it does not show."""
    asked = github.get(f"commits/{commit}")
    commit, tree = asked["sha"], asked["commit"]["tree"]["sha"]
    facts.append(("Commit", f"{commit}, tree {tree}"))
    inputs = Inputs(github, tree)
    # The newest commit of main that the commit holds. It is the commit itself after a push to main.
    base = github.get(f"compare/{commit}...{MAIN}?per_page=1")["merge_base_commit"]["sha"]
    names: dict[str, list[str]] = {}
    for _ in range(STEPS):
        of_main = github.get(f"git/commits/{base}")
        facts.append(("Commit of main", f"{base}, tree {of_main['tree']['sha']}"))
        differing = inputs.differing(of_main["tree"]["sha"])
        if differing:
            facts.append(("Files that differ and cannot reach the device tests", shown(differing)))
        if not names:
            answer = github.get(f"contents/.github/workflows/{WORKFLOW}?ref={commit}")
            names = device_jobs(base64.b64decode(answer["content"]).decode("utf-8"))
        if base != commit:
            no_failure_on(github, base, names)
        if tested(github, base, inputs, names, facts):
            return
        base = of_main["parents"][0]["sha"]
    raise NotProved(f"The last {STEPS} commits of main left the device tests out.")


def decide(github, commit: str) -> tuple[bool, str]:
    """Whether the device tests can be left out, and the text that says why."""
    facts: list[tuple[str, str]] = []
    try:
        prove(github, commit, facts)
        skip, reason = True, "The device tests passed on the same inputs before, so they are not run again."
    except NotProved as missing:
        skip, reason = False, f"The device tests run. {missing}"
    except Exception as error:  # An answer that cannot be read is no proof, whatever is wrong with it.
        skip, reason = False, f"The device tests run. The question ended with an error: {type(error).__name__}: {error}"
    table = "".join(f"| {fact} | {proof} |\n" for fact, proof in facts)
    return skip, f"### Device tests\n\n{reason}\n" + (f"\n| Fact | Proof |\n| --- | --- |\n{table}" if table else "")


def main(arguments: list[str]) -> int:
    if len(arguments) != 1 or not re.fullmatch(r"[0-9a-f]{7,40}", arguments[0]):
        print("Usage: scripts/device_tests_of_main.py COMMIT", file=sys.stderr)
        return 2
    skip, text = decide(GitHub(os.environ["GITHUB_REPOSITORY"], float(os.environ.get("DECISION_WAIT_SECONDS", "5"))), arguments[0])
    print(text)
    for variable, line in (("GITHUB_STEP_SUMMARY", text), ("GITHUB_OUTPUT", f"device_tests={'skip' if skip else 'run'}\n")):
        if os.environ.get(variable):
            with open(os.environ[variable], "a", encoding="utf-8") as file:
                file.write(line)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
