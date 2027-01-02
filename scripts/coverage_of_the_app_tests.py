#!/usr/bin/env python3
"""Takes the coverage that the three jobs of the unit tests of the app measured, so that the fourth job checks the floor for the tests of all three.

The checks of a pull request run the unit tests in four jobs at the same time. Each of the three that run the tests of the app hands over the report of the
coverage tool when its tests have passed, as the artifact unit-coverage-of-part- with its number. This script waits for the three and takes them. It
fails when one of these jobs ended without handing its report over, because its tests did not pass then, and when a report does not come within
COVERAGE_WAIT_SECONDS. That time counts from the moment at which each job that is waited for has begun: while a night takes the machines, a job can wait for one for
longer than its tests need, and on 2027-01-02 a pull request was red for that.

Usage: scripts/coverage_of_the_app_tests.py FOLDER
The report of part N is FOLDER/part-N/testDebugUnitTest.ic. GITHUB_REPOSITORY, GITHUB_RUN_ID, GITHUB_RUN_ATTEMPT and GH_TOKEN say which run to read.
COVERAGE_WAIT_SECONDS is 600 when it is not set, and COVERAGE_POLL_SECONDS, the time between two questions, 10.
"""
import os
import pathlib
import shutil
import subprocess
import sys
import time

import apps_handoff

PARTS = (1, 2, 3)
ARTIFACT = "unit-coverage-of-part-{}"
REPORT = "testDebugUnitTest.ic"
# The end of the name of the job of a part, in front of which GitHub puts the name of a job that called the checks.
JOB = "unit tests, part {} of 4"


class Coverage(apps_handoff.Handoff):
    def states(self) -> dict[int, str]:
        """How the job of each part stands, as far as GitHub tells it: queued, in_progress or completed."""
        done = subprocess.run(["gh", "api", f"repos/{self.repository}/actions/runs/{self.run}/attempts/{self.attempt}/jobs?per_page=100", "--paginate",
                               "--jq", '.jobs[] | "\\(.status) \\(.name)"'], capture_output=True, text=True)
        jobs = [line.lower().split(" ", 1) for line in done.stdout.splitlines() if " " in line] if done.returncode == 0 else []
        return {part: state for state, name in jobs for part in PARTS if name.endswith(JOB.format(part))}

    def take(self, part: int, folder: pathlib.Path) -> bool:
        target = folder / f"part-{part}"
        shutil.rmtree(target, ignore_errors=True)
        target.mkdir(parents=True)
        done = subprocess.run(["gh", "run", "download", self.run, "--repo", self.repository, "--name", ARTIFACT.format(part), "--dir", str(target)],
                              capture_output=True, text=True)
        if done.returncode or not (target / REPORT).is_file():
            apps_handoff.say(f"The download of the coverage of part {part} failed: {(done.stderr or done.stdout).strip() or 'it holds no ' + REPORT}")
            return False
        return True

    def wait_for(self, folder: pathlib.Path, limit: float) -> int:
        # scripts/check_job_times.py reads the two moments and does not count the wait against the time budget of the job.
        apps_handoff.say(f"Moment of the job: coverage_asked {apps_handoff.now()}")
        asked, waiting, failures = time.monotonic(), list(PARTS), 0
        began = asked
        while True:
            # The states are asked first, so that a report that was handed over just before the end of its job is seen.
            states = self.states()
            ended = {part for part, state in states.items() if state == "completed"}
            if any(states.get(part) == "queued" for part in waiting):
                began = time.monotonic()
            waited = time.monotonic() - began
            for part in list(waiting):
                if self.artifact(ARTIFACT.format(part)):
                    if self.take(part, folder):
                        waiting.remove(part)
                    else:
                        failures += 1
                elif part in ended:
                    apps_handoff.say(f"::error::Part {part} of the unit tests ended without its coverage, because its tests did not pass. Every part has to pass.")
                    return 1
            if not waiting:
                apps_handoff.say(f"Moment of the job: coverage_came {apps_handoff.now()}")
                apps_handoff.say(f"Took the coverage of the three parts after {time.monotonic() - asked:.0f} seconds of waiting.")
                return 0
            if failures >= 3:
                apps_handoff.say("::error::The coverage of the tests of the app could not be downloaded.")
                return 1
            if waited >= limit:
                apps_handoff.say(f"::error::Part {' and '.join(map(str, waiting))} of the unit tests handed over no coverage within {waited:.0f} seconds.")
                return 1
            time.sleep(self.poll)


def main(arguments: list[str]) -> int:
    if len(arguments) != 1:
        print("Usage: scripts/coverage_of_the_app_tests.py FOLDER", file=sys.stderr)
        return 2
    environment = {"HANDOFF_POLL_SECONDS": os.environ.get("COVERAGE_POLL_SECONDS", "10"), **os.environ}
    try:
        coverage = Coverage(environment)
    except KeyError as error:
        print(f"{error.args[0]} is not set.", file=sys.stderr)
        return 2
    return coverage.wait_for(pathlib.Path(arguments[0]), float(os.environ.get("COVERAGE_WAIT_SECONDS", "600")))


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
