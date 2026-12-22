#!/usr/bin/env python3
"""Takes the app and the test app that the build job of the run hands over, so that a job that runs device tests needs no Gradle.

The build job of a run builds both once and uploads them as the artifact apps-for-device-tests. A device job starts at the same time as the build job,
so that its emulator starts while the app is built. This script waits for the artifact and puts the files where Gradle puts them. All jobs of a run
have the same commit checked out, so the apps are those that the job would build itself.

The result is 0 when the apps are there, 3 when the job has to build them itself, because the build job did not hand over in time or the download
failed, and 4 when the build job failed. It uploads the artifact apps-for-device-tests-failed-ATTEMPT then, so that no job waits for it.

A build job that has no runner is waited for during HANDOFF_WAIT_SECONDS only: device jobs hold runners too, and a build job that waits for one of
theirs would never start. A build job that runs by then ends sooner than a build in this job would, so it gets HANDOFF_BUILD_SECONDS more.

The artifacts are asked for with the entity tag of the earlier answer. GitHub does not count an answer "not modified" against the limit of the
requests of the token, which is 1000 an hour for the whole repository, and the waiting jobs ask every few seconds.

Usage: scripts/apps_handoff.py [asks]
With "asks" the script takes nothing and prints true when the build job has no runner yet, and false when it runs or has ended. A job that may have
to build the apps itself restores the libraries for that, and no other job does.
GITHUB_REPOSITORY, GITHUB_RUN_ID, GITHUB_RUN_ATTEMPT and GH_TOKEN say which run to read.
HANDOFF_WAIT_SECONDS limits the wait, 420 when it is not set, HANDOFF_BUILD_SECONDS is the time that a running build job gets more, 300 when it is not
set, and HANDOFF_POLL_SECONDS is the time between two questions, 5 when it is not set. The name of the build job ends with BUILD_JOB.

A wait of HANDOFF_NOTICE_SECONDS or more, 210 when it is not set, is told as a notice of the job, with its start. A build job that got its
runner at once hands over after about two and a half minutes, so a longer wait is the sign of a build job that waited for a runner.
scripts/check_job_times.py reads the notice and does not count the part of the wait in which the build job had no runner against the time
budget of the job.
"""
import datetime
import json
import os
import pathlib
import shutil
import subprocess
import sys
import time

ARTIFACT = "apps-for-device-tests"
FAILED = "apps-for-device-tests-failed"
NOTICE = "Wait for the build"
BUILD_JOB = "build for device tests"
# The folder of the artifact, and what it has to hold.
FOLDER = pathlib.Path("app/build/outputs/apk")
APPS = (pathlib.Path("debug/app-debug.apk"), pathlib.Path("androidTest/debug/app-debug-androidTest.apk"))
TAKEN, BUILD_HERE, BUILD_FAILED = 0, 3, 4


def say(text: str) -> None:
    print(text, flush=True)


class Handoff:
    def __init__(self, environment: dict[str, str]):
        self.repository = environment["GITHUB_REPOSITORY"]
        self.run = environment["GITHUB_RUN_ID"]
        self.attempt = environment.get("GITHUB_RUN_ATTEMPT", "1")
        self.limit = float(environment.get("HANDOFF_WAIT_SECONDS", "420"))
        self.more = float(environment.get("HANDOFF_BUILD_SECONDS", "300"))
        self.poll = float(environment.get("HANDOFF_POLL_SECONDS", "5"))
        self.notice = float(environment.get("HANDOFF_NOTICE_SECONDS", "210"))
        self.tags: dict[str, str] = {}
        self.complained: set[str] = set()

    def artifact(self, name: str) -> bool:
        """Whether the run has a live artifact of this name."""
        command = ["gh", "api", "-i", f"repos/{self.repository}/actions/runs/{self.run}/artifacts?name={name}"]
        if name in self.tags:
            command[3:3] = ["-H", f"If-None-Match: {self.tags[name]}"]
        done = subprocess.run(command, capture_output=True, text=True)
        head, _, body = done.stdout.replace("\r\n", "\n").partition("\n\n")
        lines = head.splitlines()
        status = lines[0].split()[1] if lines and len(lines[0].split()) > 1 else ""
        if status == "304":
            return False
        try:
            if status != "200":
                raise ValueError(f"GitHub answered {status or 'nothing'}")
            artifacts = json.loads(body).get("artifacts", [])
        except ValueError as error:
            # A refusal or a broken answer is not the end. The wait has its limit.
            if str(error) not in self.complained:
                self.complained.add(str(error))
                say(f"The artifacts of the run could not be read: {error}. Asking again.")
            return False
        if any(not artifact.get("expired") for artifact in artifacts):
            return True
        for line in lines[1:]:
            key, _, value = line.partition(":")
            if key.strip().lower() == "etag":
                self.tags[name] = value.strip()
        return False

    def build_job(self) -> str:
        """The state of the build job as GitHub names it, such as queued, in_progress or completed. Empty when GitHub does not tell it."""
        done = subprocess.run(["gh", "api", f"repos/{self.repository}/actions/runs/{self.run}/attempts/{self.attempt}/jobs?per_page=100", "--paginate",
                               "--jq", '.jobs[] | "\\(.status) \\(.name)"'], capture_output=True, text=True)
        states = [line.split(" ", 1)[0] for line in done.stdout.splitlines() if line.lower().endswith(BUILD_JOB)]
        return states[0] if done.returncode == 0 and states else ""

    def download(self) -> bool:
        # What a download that broke off left would be in the way of the next one.
        shutil.rmtree(FOLDER, ignore_errors=True)
        FOLDER.mkdir(parents=True)
        done = subprocess.run(["gh", "run", "download", self.run, "--repo", self.repository, "--name", ARTIFACT, "--dir", str(FOLDER)], capture_output=True, text=True)
        missing = [str(app) for app in APPS if not (FOLDER / app).is_file()]
        if done.returncode != 0 or missing:
            say(f"The download of the apps failed: {(done.stderr or done.stdout).strip() or 'missing ' + ', '.join(missing)}")
            return False
        return True

    def fetch(self) -> int:
        began_at, began = datetime.datetime.now(datetime.timezone.utc), time.monotonic()
        result = self.wait(began)
        waited = time.monotonic() - began
        if waited >= self.notice:
            say(f"::notice title={NOTICE}::Waited {waited:.0f} seconds for the build, from {began_at:%Y-%m-%dT%H:%M:%SZ}.")
        return result

    def wait(self, began: float) -> int:
        """Waits for the apps and takes them, or stops waiting. The result of the script."""
        failed = f"{FAILED}-{self.attempt}"
        downloads = 0
        while True:
            waited = time.monotonic() - began
            if self.artifact(ARTIFACT):
                if self.download():
                    say(f"Took the apps of the build job after {waited:.0f} seconds of waiting.")
                    return TAKEN
                downloads += 1
                if downloads >= 3:
                    say("The apps could not be downloaded, so this job has to build them.")
                    return BUILD_HERE
            elif self.artifact(failed):
                say(f"The build job failed, so it hands over no apps. This job waited {waited:.0f} seconds.")
                return BUILD_FAILED
            if waited >= self.limit + self.more or (waited >= self.limit and self.build_job() != "in_progress"):
                say(f"The build job handed over no apps within {waited:.0f} seconds, so this job has to build them.")
                return BUILD_HERE
            time.sleep(self.poll)


def main(arguments: list[str]) -> int:
    if arguments not in ([], ["asks"]):
        print("Usage: scripts/apps_handoff.py [asks]", file=sys.stderr)
        return 2
    try:
        handoff = Handoff(dict(os.environ))
    except KeyError as error:
        print(f"{error.args[0]} is not set.", file=sys.stderr)
        return 2
    if arguments:
        say("false" if handoff.build_job() in ("in_progress", "completed") else "true")
        return 0
    return handoff.fetch()


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
