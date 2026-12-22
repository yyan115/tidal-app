#!/usr/bin/env python3
"""Decides whether the device tests have to run for a commit of main, and shows the proof.

The ruleset of main asks that a pull request is up to date with main before it merges. The commit that a merge puts on main then has the code of the head of the
pull request, file for file, and the device tests passed on that code minutes before. Running them again on the same code takes 32 runners and proves
nothing new, so the checks of main leave them out when GitHub shows all of this:

1. One pull request was merged into main as this commit.
2. The commit and the head of the pull request have the same tree, which is the identifier that git makes from the content of every file.
3. The head holds the commit that main had before the merge. The checks of a pull request run on the merge of its head with main, and that merge has the tree of
   the head only then.
4. Every run of the checks on the head has ended, and one of them is the run of the pull request.
5. In the first attempt of each of these runs every device job and every job that counts them passed, and no later attempt ran one of them again. The names of
   the jobs come from the workflow file of the commit, so a job that is missing is found.

In every other case the device tests run, and so they do when GitHub does not answer or when an answer cannot be read. The script then says what is missing.
A run of the checks that is started by hand never asks, so it runs the device tests of main at any time.

Usage: scripts/device_tests_of_main.py COMMIT
GITHUB_REPOSITORY and GH_TOKEN say where to ask. The decision is written to GITHUB_OUTPUT as device_tests=skip or device_tests=run, and the decision with its proof
to GITHUB_STEP_SUMMARY. DECISION_WAIT_SECONDS is the time between two tries of a question, 5 when it is not set.
"""
import base64
import itertools
import json
import os
import re
import subprocess
import sys
import time

import yaml

MAIN = "main"
WORKFLOW = "check.yml"
# The jobs of the workflow that are left out, and so the jobs that must have passed on the same code.
JOBS = ("device", "device-result")
TRIES = 3


class NotProved(Exception):
    """A fact that GitHub does not show, so the device tests run."""


class GitHub:
    def __init__(self, repository: str, wait: float):
        self.repository = repository
        self.address = f"https://github.com/{repository}"
        self.wait = wait

    def get(self, path: str):
        """The answer of the GitHub API for a path of the repository. A question without an answer is asked again."""
        for attempt in range(1, TRIES + 1):
            done = subprocess.run(["gh", "api", f"repos/{self.repository}/{path}"], capture_output=True, text=True, timeout=60)
            if done.returncode == 0:
                return json.loads(done.stdout)
            if attempt < TRIES:
                time.sleep(self.wait)
        raise NotProved(f"GitHub gave no answer for {path}: {(done.stderr or done.stdout).strip()[:300]}")


def pull_request(github, commit: str) -> dict:
    """The pull request that was merged into main as the commit. GitHub can need some seconds after a merge until it names it."""
    for attempt in range(1, TRIES + 1):
        merged = [pull for pull in github.get(f"commits/{commit}/pulls?per_page=100")
                  if pull.get("merged_at") and pull["merge_commit_sha"] == commit and pull["base"]["ref"] == MAIN]
        if merged:
            break
        if attempt < TRIES:
            time.sleep(github.wait)
    if len(merged) != 1:
        raise NotProved(f"{len(merged)} pull requests were merged into {MAIN} as this commit, and the proof needs one.")
    return merged[0]


def device_jobs(workflow: str) -> list[str]:
    """The names of the device jobs of a workflow file, with the matrix of each job written out."""
    jobs, names = yaml.safe_load(workflow)["jobs"], []
    for key in JOBS:
        if key not in jobs:
            raise NotProved(f"The workflow of the commit has no job {key}.")
        matrix = jobs[key]["strategy"]["matrix"]
        for values in itertools.product(*matrix.values()):
            name = jobs[key]["name"]
            for variable, value in zip(matrix, values):
                name = re.sub(r"\$\{\{\s*matrix\." + re.escape(variable) + r"\s*\}\}", str(value), name)
            names.append(name)
    if not names or any("${{" in name for name in names) or len(set(names)) != len(names):
        raise NotProved("The names of the device jobs could not be read from the workflow of the commit.")
    return names


def jobs_of(github, run: int, attempt: int) -> list[dict]:
    """The jobs of one attempt of a run."""
    jobs: list[dict] = []
    for page in itertools.count(1):
        answer = github.get(f"actions/runs/{run}/attempts/{attempt}/jobs?per_page=100&page={page}")
        jobs += answer["jobs"]
        if len(jobs) >= answer["total_count"] or not answer["jobs"]:
            return jobs


def named(jobs: list[dict], name: str, where: str) -> dict:
    found = [job for job in jobs if job["name"] == name]
    if len(found) != 1:
        raise NotProved(f"{where} has {len(found)} jobs with the name '{name}', and the proof needs one.")
    return found[0]


def check_run(github, run: dict, names: list[str]) -> None:
    """Fails unless every device job passed in the first attempt of the run and never ran again."""
    if run["status"] != "completed":
        raise NotProved(f"Run {run['id']} of the checks on the same code has not ended.")
    first = jobs_of(github, run["id"], 1)
    passed = {name: named(first, name, f"The first attempt of run {run['id']}") for name in names}
    for name, job in passed.items():
        if job["conclusion"] != "success":
            raise NotProved(f"'{name}' ended with {job['conclusion']} in the first attempt of run {run['id']}.")
    for attempt in range(2, run["run_attempt"] + 1):
        later = jobs_of(github, run["id"], attempt)
        for name, job in passed.items():
            # GitHub lists a job that did not run again with the times of the attempt that ran it.
            listed = named(later, name, f"Attempt {attempt} of run {run['id']}")
            if any(listed[key] != job[key] for key in ("started_at", "completed_at", "conclusion")):
                raise NotProved(f"'{name}' ran again in attempt {attempt} of run {run['id']}.")


def prove(github, commit: str, facts: list[tuple[str, str]]) -> None:
    """Adds each fact that GitHub shows to the list, and stops with NotProved at the first one that it does not show."""
    pushed = github.get(f"commits/{commit}")
    commit, tree = pushed["sha"], pushed["commit"]["tree"]["sha"]
    facts.append(("Commit of main", f"{commit}, tree {tree}"))

    pull = pull_request(github, commit)
    head = pull["head"]["sha"]
    head_tree = github.get(f"git/commits/{head}")["tree"]["sha"]
    facts.append(("Merged pull request", f"[#{pull['number']}]({github.address}/pull/{pull['number']}), head {head}, tree {head_tree}"))
    if head_tree != tree:
        raise NotProved(f"The head of pull request #{pull['number']} has another tree than the commit.")

    parent = pushed["parents"][0]["sha"]
    behind = github.get(f"compare/{parent}...{head}?per_page=1")["behind_by"]
    if behind != 0:
        raise NotProved(f"The head of pull request #{pull['number']} is {behind} commits behind the main that it was merged into.")
    facts.append(("State of the pull request", f"Up to date with {parent}, which main had before the merge"))

    answer = github.get(f"contents/.github/workflows/{WORKFLOW}?ref={commit}")
    names = device_jobs(base64.b64decode(answer["content"]).decode("utf-8"))
    answer = github.get(f"actions/workflows/{WORKFLOW}/runs?head_sha={head}&per_page=100")
    runs = answer["workflow_runs"]
    if len(runs) != answer["total_count"] or not any(run["event"] == "pull_request" for run in runs):
        raise NotProved(f"The list of the runs of the checks on the head of pull request #{pull['number']} is not complete, or none is of the pull request.")
    for run in runs:
        check_run(github, run, names)
        facts.append(("Run of the checks", f"[{run['id']}]({github.address}/actions/runs/{run['id']}/attempts/1), {len(names)} of {len(names)} device jobs "
                      "passed in the first attempt and none ran again"))


def decide(github, commit: str) -> tuple[bool, str]:
    """Whether the device tests can be left out, and the text that says why."""
    facts: list[tuple[str, str]] = []
    try:
        prove(github, commit, facts)
        skip, reason = True, "The device tests passed on the same code before the merge, so they are not run again."
    except NotProved as missing:
        skip, reason = False, f"The device tests run. {missing}"
    except Exception as error:  # An answer that cannot be read is no proof, whatever is wrong with it.
        skip, reason = False, f"The device tests run. The question ended with an error: {type(error).__name__}: {error}"
    table = "".join(f"| {fact} | {proof} |\n" for fact, proof in facts)
    return skip, f"### Device tests of main\n\n{reason}\n" + (f"\n| Fact | Proof |\n| --- | --- |\n{table}" if table else "")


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
