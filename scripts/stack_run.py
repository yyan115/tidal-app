#!/usr/bin/env python3
"""Lets the pull requests of a stack share one full run of the checks.

A full run builds, tests and measures everything, and it takes about 200 minutes of the runners. The head of the top pull request of a stack holds the
changes of every pull request below it, so a full run of the top tests all of them together. The pull requests below it run only the checks that judge
their own change, and they cannot be merged before the full run of the top has passed.

place NUMBER HEAD is the first job of the checks of a pull request. A pull request leaves the slow jobs out when another open pull request goes into its
branch. Both have to come from this repository, and the pull requests have to stand in one row. The open pull requests are read from GitHub at that moment,
because the event of the run is older: a stack is put together after its pull requests were opened, and a run that is started again has the event of its
first attempt. A pull request that was opened less than SETTLE seconds ago looks again until then, because the next one of its stack is opened right after
it. The slow jobs are left out only while the rules of the branch that the stack goes into wait for the check CHECK. Nothing else holds back a pull request that
left them out, because the ruleset counts a job that was skipped as passed. In every other case, and when GitHub gives no answer that can be read, the run is a
full one.

The pictures are compared in parts of the stack. A pull request that names a screen in PICTURES, because it changes its look, is a part of its own and answers for
its pictures alone. The pull requests between two of them are one part, and none of them may change a picture. The last pull request of a part draws the pictures,
also when it leaves the other slow jobs out, and compares them with those of the commit below the part. So a picture that a pull request changes by accident is seen
as well when another one of the stack names the same screen.

result is the last but one job of the checks. It reads the results of all other jobs and fails unless each of them passed. That matters because the ruleset
of main counts a job that was skipped as passed, and a run that is cancelled early skips its slow jobs. The job has the name CHECK in a full run only, and
the ruleset requires that name. In a run that left the slow jobs out it has another name, so the check is missing there and the pull request waits.

grant is the workflow Stack results. It runs with the code of main each time a run of the checks has passed. For every stack whose top has passed a full run,
it reports the check to the pull requests below, as a commit status with the same name. It needs all of this:
1. The newest run of the checks on the head of the top has ended and passed, and its job CHECK passed, so it was a full run.
2. The pictures of the part of the stack with the pull request were compared with those of the commit below that part. The run on the last pull request of the part
   shows it. A run that began when the stack had other parts, or none, did not compare them.
3. The head of the top, and that of the last pull request of the part, hold the head of the pull request that gets the check.
A status belongs to one commit, so a push takes it away. The script reads only what GitHub says now, and it only adds a check that is proved, so it can run at any
time and in any order. GitHub advises against a check run that a workflow creates itself, because a newer run of a workflow on the commit can hide it.

What reaches main:
- A whole stack: the last commit of main has the files that the full run of the top tested, because the ruleset wants a branch that is up to date.
- A part of a stack: the files of that commit had no full run of their own. The run of the checks on main leaves no slow job out, and the device tests run
  there as well, because the checks of that pull request left them out (scripts/device_tests_of_main.py).
When the top is closed without a merge, start all jobs of the checks of the next pull request again. It is the top then and gets a full run.
A pull request whose base is changed by hand keeps the results of its runs, and they judged the change from the old base. The workflow Change of a base reports the
check as failed for its head commit then, and grant leaves such a commit alone. The next commit gets checks of its own.

Usage: scripts/stack_run.py place NUMBER HEAD | result | grant
GITHUB_REPOSITORY and GH_TOKEN say where to ask. place writes full_run and pictures (skip or run), base, the commit below the part, and part, its pull requests, to
GITHUB_OUTPUT. result
reads NEEDS, the results of the jobs as GitHub gives them. DECISION_WAIT_SECONDS is the time between two tries of a question, 5 when it is not set.
"""
import base64
import datetime
import itertools
import json
import os
import re
import sys
import time
from typing import NamedTuple

from device_tests_of_main import MAIN, GitHub, NotProved, jobs_of, runs_on

# The name of the required check.
CHECK = "Full run"
# The name of the step of the job CHECK. The commit whose pictures the run compared follows it, because GitHub tells it nowhere else.
STEP = "Judge the change from "
# The list of the screens whose look a pull request changes, by its branch, and the job that counts the picture tests of every size.
PICTURES = ".github/picture-changes.json"
PICTURE_CHECK = "Picture tests"
# The key of the job that finds the place of the pull request in its stack.
PLACE = "stack"
# The seconds in which the next pull request of a stack is opened. They follow each other after about seven seconds.
SETTLE = 30


class Unclear(NotProved):
    """A state that GitHub shows and that proves nothing, or nothing yet."""


class Pull(NamedTuple):
    """An open pull request. own says that its branch is in this repository and not in a fork."""
    number: int
    branch: str
    head: str
    base_branch: str
    base: str
    own: bool
    opened: datetime.datetime


def now() -> datetime.datetime:
    return datetime.datetime.now(datetime.timezone.utc)


def open_pulls(github) -> list[Pull]:
    pulls: list[Pull] = []
    for page in itertools.count(1):
        found = github.get(f"pulls?state=open&per_page=100&page={page}")
        for pull in found:
            head, base = pull["head"], pull["base"]
            # GitHub names no repository when a fork was deleted.
            own = (head["repo"] or {}).get("full_name") == github.repository
            opened = datetime.datetime.fromisoformat(pull["created_at"].replace("Z", "+00:00"))
            pulls.append(Pull(pull["number"], head["ref"], head["sha"], base["ref"], base["sha"], own, opened))
        if len(found) < 100:
            return pulls


def above(pull: Pull, pulls: list[Pull]) -> list[Pull]:
    """The pull requests that go into the branch of this one."""
    return [other for other in pulls if pull.own and other.own and other.base_branch == pull.branch != MAIN]


def below(pull: Pull, pulls: list[Pull]) -> list[Pull]:
    """The pull requests whose branch this one goes into."""
    return [other for other in pulls if pull.own and other.own and other.branch == pull.base_branch != MAIN]


def stack_of(pull: Pull, pulls: list[Pull]) -> list[Pull]:
    """The stack of a pull request from the lowest to the top one. A pull request that stands alone is a stack of one."""
    stack = [pull]
    for neighbours, end, place in ((above, -1, len), (below, 0, lambda _: 0)):
        while found := neighbours(stack[end], pulls):
            numbers = ", ".join(f"#{other.number}" for other in found)
            if len(found) > 1 or found[0] in stack:
                raise Unclear(f"The pull requests around #{stack[end].number} do not stand in one row: {numbers}.")
            stack.insert(place(stack), found[0])
    return stack


def place(github, number: int, head: str) -> tuple[Pull, list[Pull]]:
    """The pull request and its stack. Waits for the next pull request of the stack while this one has just been opened."""
    while True:
        pulls = open_pulls(github)
        found = [pull for pull in pulls if pull.number == number and pull.head == head]
        if len(found) != 1:
            raise Unclear(f"The open pull requests do not hold #{number} with the commit {head}.")
        pull = found[0]
        stack = stack_of(pull, pulls)
        left = SETTLE - (now() - pull.opened).total_seconds()
        if not pull.own or stack[-1] != pull or left <= 0:
            return pull, stack
        time.sleep(min(github.wait, left))


def required(github, branch: str) -> bool:
    """Whether a rule of the branch waits for the check. GitHub gives the rules that are in force to everyone who can read the repository."""
    return any(check["context"] == CHECK for rule in github.get(f"rules/branches/{branch}?per_page=100") if rule["type"] == "required_status_checks"
               for check in rule["parameters"]["required_status_checks"])


def parts_of(github, stack: list[Pull]) -> list[list[Pull]]:
    """The parts of the stack whose pictures are compared together, the lowest one first. The list at the head of the top holds the entries of every pull request
    below it."""
    if len(stack) == 1:
        return [stack]
    listed = json.loads(base64.b64decode(github.get(f"contents/{PICTURES}?ref={stack[-1].head}")["content"]))["changes"]
    naming, parts = {entry["branch"] for entry in listed}, [stack[:1]]
    for lower, pull in itertools.pairwise(stack):
        if naming & {lower.branch, pull.branch}:
            parts.append([pull])
        else:
            parts[-1].append(pull)
    return parts


def described(stack: list[Pull]) -> str:
    return ", ".join(f"#{pull.number}" for pull in stack)


def decide(github, number: int, head: str) -> tuple[dict[str, str], str]:
    """The outputs of the job and the text that says why. Without an answer the run is a full one, and it judges the change from the base of the pull request."""
    try:
        pull, stack = place(github, number, head)
        if stack[-1] != pull and not required(github, stack[0].base_branch):
            raise Unclear(f"No rule of {stack[0].base_branch} waits for the check '{CHECK}', so nothing would hold #{number} back without the slow jobs.")
        parts = parts_of(github, stack)
        at = next(index for index, part in enumerate(parts) if pull in part)
    except Exception as error:  # An answer that cannot be read is no proof, whatever is wrong with it.
        reason = str(error) if isinstance(error, NotProved) else f"The question ended with an error: {type(error).__name__}: {error}"
        return {"full_run": "run", "pictures": "run", "base": "", "part": ""}, f"This is a full run. {reason}"
    part, base = parts[at], parts[at - 1][-1].head if at else stack[0].base
    outputs = {"full_run": "run", "pictures": "run" if part[-1] == pull else "skip", "base": base, "part": described(part)}
    pictures = f"It compares the pictures of {described(part)} with those of {base}." if part[-1] == pull else f"The pictures are compared in the run of #{part[-1].number}."
    if stack[-1] != pull:
        return {**outputs, "full_run": "skip"}, (
            f"This run leaves the slow jobs to #{stack[-1].number}, the top of the stack {described(stack)}. {pictures} The check '{CHECK}' comes to this pull request "
            f"when the full run of #{stack[-1].number} has passed on a commit that holds this one. When the pull requests above are closed without a merge, start all jobs "
            f"of this run again.")
    if len(stack) > 1:
        return outputs, f"This is the full run of the stack {described(stack)}. {pictures}"
    return outputs, "This is a full run. No other pull request stands on top of this one or below it."


def result(needs: dict) -> tuple[bool, str]:
    """Whether every job of a full run passed. A run that left the slow jobs out has nothing to say."""
    if needs[PLACE]["outputs"].get("full_run") == "skip":
        return True, f"This run left the slow jobs to the top of the stack. The check '{CHECK}' comes from the full run there."
    # The jobs that count the parts of the device tests pass only when every part passed, or when all parts were left out with proof.
    proved = needs["device-decision"]["outputs"].get("device_tests") == "skip" and needs["device-result"]["result"] == "success"
    failed = [f"{key}: {job['result']}" for key, job in needs.items() if job["result"] != "success" and not (key == "device" and job["result"] == "skipped" and proved)]
    return not failed, f"Jobs that did not pass: {', '.join(failed)}." if failed else f"All {len(needs)} jobs of the full run passed."


def passed_run(github, pull: Pull) -> tuple[dict, list[dict]]:
    """The newest run of the checks on the head of a pull request with its jobs. Fails when that run has not passed."""
    runs = [run for run in runs_on(github, pull.head) if run["event"] == "pull_request" and run["head_branch"] == pull.branch
            and (run["head_repository"] or {}).get("full_name") == github.repository]
    if not runs:
        raise Unclear(f"#{pull.number} has no run of the checks on {pull.head}.")
    run = max(runs, key=lambda run: run["run_number"])
    if (run["status"], run["conclusion"]) != ("completed", "success"):
        raise Unclear(f"The newest run of #{pull.number} has not passed: {run['status']}, {run['conclusion']}.")
    return run, jobs_of(github, run["id"], run["run_attempt"])


def compared(github, parts: list[list[Pull]], at: int, run: dict, jobs: list[dict]) -> None:
    """Fails unless the run on the last pull request of a part compared the pictures of the part with those of the commit below it."""
    pull = parts[at][-1]
    if [job["conclusion"] for job in jobs if job["name"] == PICTURE_CHECK] != ["success"]:
        raise Unclear(f"The run {run['id']} of #{pull.number} compared no pictures. Start all its jobs again.")
    judged = [step["name"].removeprefix(STEP) for job in jobs if job["name"].startswith(CHECK) for step in job["steps"] if step["name"].startswith(STEP)]
    into = parts[0][0].base_branch
    if len(judged) != 1 or not (judged[0] == parts[at - 1][-1].head if at else holds(github, into, judged[0])):
        raise Unclear(f"The run {run['id']} of #{pull.number} judged the change from {', '.join(judged) or 'no base'}, which is no commit of "
                      f"{f'#{parts[at - 1][-1].number}' if at else into}. Start all its jobs again.")


def holds(github, end: str, commit: str) -> bool:
    """Whether the history that ends at a commit or a branch holds the commit."""
    return github.get(f"compare/{commit}...{end}?per_page=1")["merge_base_commit"]["sha"] == commit


def state_of(github, commit: str) -> str:
    """The state of the check that was reported to a commit as a commit status, which is empty without one. GitHub gives the newest status of each name."""
    statuses = github.get(f"commits/{commit}/status?per_page=100")["statuses"]
    return next((status["state"] for status in statuses if status["context"] == CHECK), "")


def grant_stack(github, stack: list[Pull]) -> list[str]:
    """Reports the check to each pull request below the top that the full run of the top proves. The lines say what was done."""
    top, lines = stack[-1], []
    run, jobs = passed_run(github, top)
    if [job["conclusion"] for job in jobs if job["name"] == CHECK] != ["success"]:
        raise Unclear(f"The run {run['id']} of #{top.number} was no full run.")
    parts = parts_of(github, stack)
    compared(github, parts, len(parts) - 1, run, jobs)
    for at, part in enumerate(parts):
        try:
            if part[-1] != top:
                compared(github, parts, at, *passed_run(github, part[-1]))
        except Unclear as missing:
            lines += [f"#{pull.number}: {missing}" for pull in part]
            continue
        for pull in part:
            if pull == top:
                continue
            apart = [end for end in dict.fromkeys((part[-1], top)) if end != pull and not holds(github, end.head, pull.head)]
            if apart:
                lines.append(f"#{pull.number}: the head of #{apart[0].number} does not hold {pull.head}, so it waits for another run there.")
            elif (state := state_of(github, pull.head)) == "success":
                lines.append(f"#{pull.number}: has the check on {pull.head}.")
            elif state == "failure":
                lines.append(f"#{pull.number}: its base was changed after its checks, so it needs a new commit.")
            else:
                github.get(f"statuses/{pull.head}", "-X", "POST", "-f", "state=success", "-f", f"context={CHECK}", "-f", f"target_url={github.address}/actions/runs/{run['id']}",
                           "-f", f"description=The full run of #{top.number} passed on {top.head[:9]}, which holds this commit.")
                lines.append(f"#{pull.number}: got the check on {pull.head} from run {run['id']} of #{top.number}.")
    return lines


def grant(github) -> tuple[bool, str]:
    """Goes through every stack. A stack that has no proof yet is no error. An answer of GitHub that is missing or cannot be read is one."""
    pulls, lines, whole = open_pulls(github), [], True
    for top in pulls:
        if not below(top, pulls) or above(top, pulls):
            continue
        try:
            stack = stack_of(top, pulls)
            lines += [f"Stack {described(stack)}:", *grant_stack(github, stack)]
        except Unclear as missing:
            lines.append(f"#{top.number}: {missing}")
        except Exception as error:  # The other stacks get their checks all the same, and the job fails.
            lines.append(f"#{top.number}: {type(error).__name__}: {error}")
            whole = False
    return whole, "\n".join(lines) or "No stack is open."


def write(variable: str, text: str) -> None:
    if os.environ.get(variable):
        with open(os.environ[variable], "a", encoding="utf-8") as file:
            file.write(text)


def main(arguments: list[str]) -> int:
    command, passed = arguments[:1], True
    if command == ["place"] and len(arguments) == 3 and arguments[1].isdigit() and re.fullmatch(r"[0-9a-f]{40}", arguments[2]):
        pass
    elif command not in (["result"], ["grant"]) or len(arguments) != 1:
        print("Usage: scripts/stack_run.py place NUMBER HEAD | result | grant", file=sys.stderr)
        return 2
    if command == ["result"]:
        passed, text = result(json.loads(os.environ["NEEDS"]))
    else:
        github = GitHub(os.environ["GITHUB_REPOSITORY"], float(os.environ.get("DECISION_WAIT_SECONDS", "5")))
        if command == ["place"]:
            outputs, text = decide(github, int(arguments[1]), arguments[2])
            write("GITHUB_OUTPUT", "".join(f"{key}={value}\n" for key, value in outputs.items()))
        else:
            passed, text = grant(github)
    print(text)
    write("GITHUB_STEP_SUMMARY", f"### {CHECK}\n\n" + text.replace("\n", "\n\n") + "\n")
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
