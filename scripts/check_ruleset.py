#!/usr/bin/env python3
"""Fails when the ruleset of GitHub does not require a check that .github/required-checks.txt lists.

The file is changed in the pull request that adds a job, and scripts/test_required_checks.py holds it against the workflows. The ruleset is changed on
GitHub after the merge, because a check that no other pull request reports yet would stop all of them. Until then a change can be merged although the
new check failed. This check runs in every pull request, so nothing else is merged before the ruleset follows.

A name counts when it is in the file at BASE and in the file that is checked out, so a pull request that adds, renames or removes a required check does
not fail for its own change. A name that only the ruleset has is printed and does not fail: no change gets past it.

The rules are read with the gh tool from the rules that are in force for the branch, so a ruleset that is switched off requires nothing.

Usage: scripts/check_ruleset.py BASE [BRANCH]   (BRANCH defaults to main)
BASE is the commit that the pull request goes into. GITHUB_REPOSITORY names the repository.
"""
import json
import os
import pathlib
import subprocess
import sys
import time

LIST = ".github/required-checks.txt"
TRIES = 4


def listed(text: str) -> list[str]:
    return [line.strip() for line in text.splitlines() if line.strip() and not line.startswith("#")]


def quoted(names: list[str]) -> str:
    """The names in quotation marks, because a name can hold a comma."""
    return ", ".join(f'"{name}"' for name in names)


def file_at(commit: str) -> str:
    done = subprocess.run(["git", "show", f"{commit}:{LIST}"], capture_output=True, text=True)
    if done.returncode:
        raise SystemExit(f"::error::{LIST} of {commit} cannot be read: {done.stderr.strip()}")
    return done.stdout


def required_on_github(repository: str, branch: str) -> list[str]:
    """The names of the checks that the rules of the branch require. GitHub is asked again when it does not answer."""
    address = f"repos/{repository}/rules/branches/{branch}?per_page=100"
    for attempt in range(1, TRIES + 1):
        done = subprocess.run(["gh", "api", address, "--paginate", "--jq", ".[] | @json"], capture_output=True, text=True)
        if done.returncode == 0:
            rules = [json.loads(line) for line in done.stdout.splitlines() if line.strip()]
            return [check["context"] for rule in rules if rule["type"] == "required_status_checks"
                    for check in rule["parameters"]["required_status_checks"]]
        if attempt < TRIES:
            time.sleep(float(os.environ.get("RULESET_WAIT", "5")))
    raise SystemExit(f"::error::The rules of {branch} cannot be read, so nothing shows that they require every check: {(done.stderr or done.stdout).strip()}")


def main(arguments: list[str]) -> int:
    if len(arguments) not in (1, 2):
        print("Usage: scripts/check_ruleset.py BASE [BRANCH]", file=sys.stderr)
        return 2
    branch = arguments[1] if len(arguments) == 2 else "main"
    base, merged = listed(file_at(arguments[0])), listed(pathlib.Path(LIST).read_text(encoding="utf-8"))
    required = required_on_github(os.environ["GITHUB_REPOSITORY"], branch)
    unlisted = [name for name in required if name not in base and name not in merged]
    if unlisted:
        print(f"The ruleset requires these checks, which {LIST} does not list: {quoted(unlisted)}")
    missing = [name for name in base if name in merged and name not in required]
    if missing:
        print(f"::error::The ruleset of {branch} on GitHub does not require these checks of {LIST}, so a change could be merged although they failed: "
              f"{quoted(missing)}. Add them to the ruleset, and start this job again.")
        return 1
    print(f"The ruleset of {branch} requires every check that {LIST} lists.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
