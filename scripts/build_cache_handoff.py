#!/usr/bin/env python3
"""Takes the Gradle build cache that the build job of the run hands over, so that a job that needs the app and the test app finds them in the cache.

The build job of a run builds the app and the test app once, with a build cache in the folder that OPENTUNE_BUILD_CACHE names, and uploads that folder
as the artifact build-cache. A device job starts at the same time as the build job, so that its emulator starts while the app is built. This script
waits for the artifact and puts its files into the same folder of the device job. Gradle then takes every task of the build from the cache.

The cache holds results by the content of their inputs, so a cache that does not fit makes Gradle build the task and never gives a wrong result.
So this script never fails the job. When the build job failed, when it does not hand over in time or when the download fails, the job builds the
app itself. A build job that failed uploads the artifact build-cache-failed-ATTEMPT first, so that the other jobs do not wait for it.

The artifacts are asked for with the entity tag of the earlier answer. GitHub does not count an answer "not modified" against the limit of the
requests of the token, which is 1000 an hour for the whole repository, and the waiting jobs ask every few seconds.

Usage: scripts/build_cache_handoff.py
GITHUB_REPOSITORY, GITHUB_RUN_ID, GITHUB_RUN_ATTEMPT and GH_TOKEN say which run to read. OPENTUNE_BUILD_CACHE is the folder of the build cache.
HANDOFF_WAIT_SECONDS limits the wait, 420 when it is not set, and HANDOFF_POLL_SECONDS is the time between two questions, 5 when it is not set.

A wait of HANDOFF_NOTICE_SECONDS or more, 210 when it is not set, is told as a notice of the job, with its start. A build job that got its
runner at once hands over after about two and a half minutes, so a longer wait is the sign of a build job that waited for a runner.
scripts/check_job_times.py reads the notice and does not count the part of the wait in which the build job had no runner against the time
budget of the job.
"""
import datetime
import json
import os
import pathlib
import subprocess
import sys
import time

ARTIFACT = "build-cache"
FAILED = "build-cache-failed"
NOTICE = "Wait for the build cache"


def say(text: str) -> None:
    print(text, flush=True)


class Handoff:
    def __init__(self, environment: dict[str, str]):
        self.repository = environment["GITHUB_REPOSITORY"]
        self.run = environment["GITHUB_RUN_ID"]
        self.attempt = environment.get("GITHUB_RUN_ATTEMPT", "1")
        self.folder = pathlib.Path(environment["OPENTUNE_BUILD_CACHE"])
        self.limit = float(environment.get("HANDOFF_WAIT_SECONDS", "420"))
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

    def download(self) -> bool:
        self.folder.mkdir(parents=True, exist_ok=True)
        done = subprocess.run(["gh", "run", "download", self.run, "--repo", self.repository, "--name", ARTIFACT, "--dir", str(self.folder)],
                              capture_output=True, text=True)
        if done.returncode != 0:
            say(f"The download of the build cache failed: {(done.stderr or done.stdout).strip()}")
        return done.returncode == 0

    def fetch(self) -> None:
        began_at = datetime.datetime.now(datetime.timezone.utc)
        waited = self.wait()
        if waited >= self.notice:
            say(f"::notice title={NOTICE}::Waited {waited:.0f} seconds for the build cache, from {began_at:%Y-%m-%dT%H:%M:%SZ}.")

    def wait(self) -> float:
        """Waits for the build cache and takes it, or stops waiting. The seconds that the wait took."""
        began = time.monotonic()
        failed = f"{FAILED}-{self.attempt}"
        downloads = 0
        while True:
            waited = time.monotonic() - began
            if self.artifact(ARTIFACT):
                if self.download():
                    files = sum(1 for path in self.folder.rglob("*") if path.is_file())
                    say(f"Took the build cache of the build job, {files} files, after {waited:.0f} seconds of waiting.")
                    return waited
                downloads += 1
                if downloads >= 3:
                    say("The build cache could not be downloaded. This job builds the app itself.")
                    return waited
            elif self.artifact(failed):
                say(f"The build job failed after {waited:.0f} seconds. This job builds the app itself.")
                return waited
            if waited >= self.limit:
                say(f"The build job handed over no build cache within {self.limit:.0f} seconds. This job builds the app itself.")
                return waited
            time.sleep(self.poll)


def main() -> int:
    try:
        handoff = Handoff(dict(os.environ))
    except KeyError as error:
        print(f"{error.args[0]} is not set.", file=sys.stderr)
        return 2
    handoff.fetch()
    return 0


if __name__ == "__main__":
    sys.exit(main())
