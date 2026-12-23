import json
import os
import pathlib
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "scripts" / "build_cache_handoff.py"
WORKFLOWS = ROOT / ".github" / "workflows"
ACTIONS = ROOT / ".github" / "actions"
sys.path.insert(0, str(SCRIPT.parent))
import build_cache_handoff  # noqa: E402

# A stand-in for the gh tool. PLAN gives, for each artifact name, what GitHub answers to the questions in turn: none, found, expired or refused, and
# for the download, the results in turn: ok or failed. The last answer repeats. A question that carries the entity tag of an earlier answer gets
# "not modified" when the artifact is still not there, as GitHub does.
FAKE_GH = """#!/usr/bin/env python3
import json, os, pathlib, sys
state = pathlib.Path(os.environ["FAKE_GH_STATE"])
args = sys.argv[1:]
with (state / "calls.txt").open("a") as calls:
    calls.write(" ".join(args) + "\\n")
plan = json.loads((state / "plan.json").read_text())
counts = json.loads((state / "counts.json").read_text()) if (state / "counts.json").exists() else {}

def next_step(key, default):
    n = counts.get(key, 0)
    counts[key] = n + 1
    (state / "counts.json").write_text(json.dumps(counts))
    steps = plan.get(key, [default])
    return steps[min(n, len(steps) - 1)]

if args[0] == "api":
    name = args[-1].split("name=")[1]
    sent = [args[i + 1] for i, arg in enumerate(args) if arg == "-H"]
    step = next_step(name, "none")
    if step == "none" and 'If-None-Match: W/"tag"' in sent:
        sys.stdout.write('HTTP/2.0 304 Not Modified\\r\\nEtag: "tag"\\r\\n\\r\\n')
        sys.exit(1)
    if step == "refused":
        sys.stdout.write("HTTP/2.0 403 Forbidden\\r\\n\\r\\n" + json.dumps({"message": "API rate limit exceeded"}))
        sys.exit(1)
    artifacts = {"none": [], "found": [{"id": 7, "expired": False}], "expired": [{"id": 7, "expired": True}]}[step]
    sys.stdout.write('HTTP/2.0 200 OK\\r\\nEtag: W/"tag"\\r\\n\\r\\n' + json.dumps({"total_count": len(artifacts), "artifacts": artifacts}))
elif args[:2] == ["run", "download"]:
    if next_step("download", "ok") == "failed":
        sys.stderr.write("HTTP 500: server error\\n")
        sys.exit(1)
    folder = pathlib.Path(args[args.index("--dir") + 1])
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "entry-a").write_text("a")
    (folder / "entry-b").write_text("b")
else:
    sys.exit(3)
"""


class Handoff(unittest.TestCase):
    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        self.state = self.folder / "state"
        self.state.mkdir()
        bin_folder = self.folder / "bin"
        bin_folder.mkdir()
        gh = bin_folder / "gh"
        gh.write_text(FAKE_GH)
        gh.chmod(gh.stat().st_mode | stat.S_IEXEC)
        self.cache = self.folder / "cache"
        self.env = {**os.environ, "PATH": f"{bin_folder}{os.pathsep}{os.environ['PATH']}", "FAKE_GH_STATE": str(self.state),
                    "GITHUB_REPOSITORY": "owner/repository", "GITHUB_RUN_ID": "123", "GITHUB_RUN_ATTEMPT": "1",
                    "OPENTUNE_BUILD_CACHE": str(self.cache), "HANDOFF_WAIT_SECONDS": "5", "HANDOFF_POLL_SECONDS": "0.05"}

    def run_script(self, plan: dict, **env: str):
        (self.state / "plan.json").write_text(json.dumps(plan))
        return subprocess.run([sys.executable, str(SCRIPT)], capture_output=True, text=True, env={**self.env, **env}, timeout=60)

    def calls(self) -> list[str]:
        return (self.state / "calls.txt").read_text().splitlines() if (self.state / "calls.txt").exists() else []

    def test_the_cache_of_the_build_job_is_taken_at_once(self):
        done = self.run_script({"build-cache": ["found"]})
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertEqual({"entry-a", "entry-b"}, {path.name for path in self.cache.iterdir()})
        self.assertIn("Took the build cache of the build job, 2 files", done.stdout)
        self.assertIn("run download 123 --repo owner/repository --name build-cache --dir " + str(self.cache), self.calls())

    def test_the_job_waits_until_the_build_job_hands_over(self):
        done = self.run_script({"build-cache": ["none", "none", "none", "found"]})
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertTrue((self.cache / "entry-a").exists())
        self.assertEqual(4, len([call for call in self.calls() if call.endswith("name=build-cache")]))

    def test_an_unchanged_answer_is_asked_for_with_its_entity_tag(self):
        # GitHub does not count an answer "not modified" against the limit of the token, so only the first question of each name counts.
        self.run_script({"build-cache": ["none", "none", "found"]})
        questions = [call for call in self.calls() if call.endswith("name=build-cache")]
        self.assertNotIn("If-None-Match", questions[0])
        self.assertTrue(all('If-None-Match: W/"tag"' in call for call in questions[1:]), questions)

    def test_a_job_does_not_wait_for_a_build_job_that_failed(self):
        done = self.run_script({"build-cache-failed-1": ["found"]}, HANDOFF_WAIT_SECONDS="30")
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertIn("The build job failed", done.stdout)
        self.assertFalse(self.cache.exists())
        self.assertFalse([call for call in self.calls() if call.startswith("run download")])

    def test_the_notice_of_an_earlier_attempt_is_not_read(self):
        done = self.run_script({"build-cache-failed-1": ["found"], "build-cache": ["none", "found"]}, GITHUB_RUN_ATTEMPT="2")
        self.assertIn("Took the build cache", done.stdout)

    def test_a_long_wait_is_told_as_a_notice_with_its_start(self):
        # The time check reads the notice and does not count the part of the wait in which the build job had no runner.
        done = self.run_script({"build-cache": ["none"] * 6 + ["found"]}, HANDOFF_NOTICE_SECONDS="0.2")
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertRegex(done.stdout, r"(?m)^::notice title=Wait for the build cache::Waited \d+ seconds for the build cache, from \d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ\.$")
        given_up = self.run_script({}, HANDOFF_WAIT_SECONDS="0.3", HANDOFF_NOTICE_SECONDS="0.2")
        self.assertIn("::notice title=Wait for the build cache::Waited", given_up.stdout)

    def test_a_wait_of_the_normal_length_is_no_notice(self):
        done = self.run_script({"build-cache": ["none", "none", "found"]})
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertNotIn("::notice", done.stdout)

    def test_the_time_check_reads_the_notice_that_this_script_writes(self):
        sys.path.insert(0, str(SCRIPT.parent))
        import check_job_times
        done = self.run_script({}, HANDOFF_WAIT_SECONDS="0.3", HANDOFF_NOTICE_SECONDS="0.2")
        notice = next(line for line in done.stdout.splitlines() if line.startswith("::notice"))
        told = check_job_times.wait_in([{"message": notice.split("::", 2)[2]}])
        self.assertIsNotNone(told, notice)
        self.assertRegex(told["from"], r"^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ$")

    def test_the_wait_is_limited(self):
        done = self.run_script({}, HANDOFF_WAIT_SECONDS="0.3")
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertIn("handed over no build cache within", done.stdout)
        self.assertIn("builds the app itself", done.stdout)

    def test_an_expired_cache_is_not_taken(self):
        done = self.run_script({"build-cache": ["expired"]}, HANDOFF_WAIT_SECONDS="0.3")
        self.assertIn("handed over no build cache within", done.stdout)
        self.assertFalse([call for call in self.calls() if call.startswith("run download")])

    def test_a_refused_question_does_not_end_the_wait(self):
        done = self.run_script({"build-cache": ["refused", "refused", "found"]})
        self.assertIn("Took the build cache", done.stdout)
        self.assertEqual(1, done.stdout.count("could not be read"), "The refusal is told once")

    def test_a_download_that_fails_is_tried_again_and_then_left_to_the_build(self):
        again = self.run_script({"build-cache": ["found"], "download": ["failed", "ok"]})
        self.assertIn("Took the build cache", again.stdout)
        self.setUp()
        gave_up = self.run_script({"build-cache": ["found"], "download": ["failed"]})
        self.assertEqual(0, gave_up.returncode)
        self.assertIn("could not be downloaded. This job builds the app itself", gave_up.stdout)
        self.assertEqual(3, len([call for call in self.calls() if call.startswith("run download")]))

    def test_the_script_never_fails_a_job_for_a_missing_cache(self):
        for plan in ({}, {"build-cache": ["refused"]}, {"build-cache-failed-1": ["found"]}, {"build-cache": ["found"], "download": ["failed"]}):
            self.setUp()
            self.assertEqual(0, self.run_script(plan, HANDOFF_WAIT_SECONDS="0.3").returncode, plan)

    def test_the_run_and_the_folder_must_be_named(self):
        (self.state / "plan.json").write_text("{}")
        env = {key: value for key, value in self.env.items() if key != "GITHUB_RUN_ID"}
        done = subprocess.run([sys.executable, str(SCRIPT)], capture_output=True, text=True, env=env, timeout=60)
        self.assertEqual(2, done.returncode)
        self.assertIn("GITHUB_RUN_ID is not set", done.stderr)


def workflow(name: str) -> dict:
    return yaml.safe_load((WORKFLOWS / name).read_text(encoding="utf-8"))


def action(name: str) -> dict:
    return yaml.safe_load((ACTIONS / name / "action.yml").read_text(encoding="utf-8"))


def device_test_jobs(name: str) -> dict:
    """The jobs that run the device tests, which need the app and the test app."""
    return {key: job for key, job in workflow(name)["jobs"].items() if re.search(r"run_device_tests\.sh|run_tests_with_adb\.py|connected\w*AndroidTest", str(job.get("steps")))}


class BuildOnce(unittest.TestCase):
    """The app and the test app are built once for a run, by one job. The device jobs of the checks and of the nightly run take the Gradle build cache of
    that job and build none of the tasks themselves. A cache that is missing leaves the build to the job, so the same tests run in every case."""

    def test_the_build_job_builds_what_the_device_jobs_install_and_hands_over_the_folder_that_they_read(self):
        steps = action("build-for-device-tests")["runs"]["steps"]
        build = next(step for step in steps if step.get("name") == "Build the app and the test app")
        self.assertIn(":app:assembleDebug :app:assembleDebugAndroidTest", build["run"])
        upload = next(step for step in steps if step.get("name") == "Hand the build cache to the device jobs")
        self.assertEqual(build_cache_handoff.ARTIFACT, upload["with"]["name"])
        # The folder that the init script gives Gradle, and the folder that the upload takes.
        cache = action("build-cache")["runs"]["steps"][0]["run"]
        self.assertIn('OPENTUNE_BUILD_CACHE=$RUNNER_TEMP/build-cache"', cache)
        self.assertEqual("${{ runner.temp }}/build-cache/", upload["with"]["path"])
        self.assertIn("System.getenv('OPENTUNE_BUILD_CACHE')", cache)
        # An empty upload is an error, so that a build job that built nothing does not hand over nothing.
        self.assertEqual("error", upload["with"]["if-no-files-found"])
        # A job that is started again replaces the cache, and the cache of an earlier attempt stays for the jobs that run alone.
        self.assertIs(True, upload["with"]["overwrite"])

    def test_a_build_job_that_failed_tells_the_jobs_that_wait(self):
        steps = action("build-for-device-tests")["runs"]["steps"]
        notice = steps[-1]
        self.assertEqual("failure()", notice["if"])
        self.assertEqual(f"{build_cache_handoff.FAILED}-${{{{ github.run_attempt }}}}", notice["with"]["name"])

    def test_the_checks_and_the_nightly_run_have_one_build_job_each(self):
        for name in ("check.yml", "nightly.yml"):
            job = workflow(name)["jobs"]["device-build"]
            # The checks of a pull request require the name of their job, so that the job of the nightly run has another name.
            self.assertEqual("Build for device tests" if name == "check.yml" else "Build for nightly device tests", job["name"])
            self.assertIn("./.github/actions/build-for-device-tests", str(job["steps"]), name)
            self.assertNotIn("needs", job, name)
            # The job sets up Gradle like every other job that runs it, with the libraries from the cache of the build files.
            self.assertIn("./.github/actions/gradle-cache", str(job["steps"]), name)
        # The device jobs wait for the decision, and the build job waits for nothing, so these two are the first jobs and get a runner first.
        self.assertEqual(["device-decision", "device-build"], list(workflow("check.yml")["jobs"])[:2])

    def test_the_build_job_has_a_time_budget_and_the_time_check_waits_for_it(self):
        budgets = json.loads((ROOT / ".github" / "time-budgets.json").read_text())
        self.assertIn("Build for device tests", budgets["job_minutes"])
        self.assertIn("device-build", workflow("check.yml")["jobs"]["budgets"]["needs"])

    def test_every_job_that_runs_device_tests_takes_the_cache_of_the_build_job(self):
        for name in ("check.yml", "nightly.yml"):
            jobs = device_test_jobs(name)
            self.assertTrue(jobs, name)
            for key, job in jobs.items():
                where = f"{name}:{key}"
                steps = job["steps"]
                text = str(steps)
                self.assertIn("./.github/actions/build-cache", text, where)
                self.assertEqual("read", job["permissions"]["actions"], where)
                self.assertIn("scripts/build_cache_handoff.py", text, where)
                self.assertIn("GH_TOKEN", text, where)
                # The cache is taken before the build and before the tests.
                self.assertLess(text.index("scripts/build_cache_handoff.py"), text.index("./.github/actions/run-on-emulator"), where)
                self.assertLess(text.index("./.github/actions/build-cache"), text.index("scripts/build_cache_handoff.py"), where)
                # The tests start two built files, so the job builds both before them.
                self.assertIn(":app:assembleDebug :app:assembleDebugAndroidTest", text, where)

    def test_the_check_takes_the_cache_while_the_emulator_starts_and_does_not_wait_for_the_build_job_to_start(self):
        device = workflow("check.yml")["jobs"]["device"]
        # A job that needs the build job would start its emulator only after the build, and the check would take that much longer. The one job that it needs asks
        # GitHub some questions and takes seconds, while the build goes on.
        self.assertEqual("device-decision", device["needs"])
        start = next(step for step in device["steps"] if step.get("name") == "Start the build of the app and the test app")
        self.assertEqual("python3 scripts/build_cache_handoff.py", start["env"]["BUILD_FIRST"])
        self.assertIn("scripts/build_in_background.sh start :app:assembleDebug :app:assembleDebugAndroidTest", start["run"])
        self.assertLess(str(device["steps"]).index("build_in_background.sh start"), str(device["steps"]).index("./.github/actions/run-on-emulator"))
        self.assertIn("scripts/build_in_background.sh wait", str(device["steps"]))

    def test_the_nightly_jobs_run_after_the_build_job_even_when_it_failed(self):
        jobs = workflow("nightly.yml")["jobs"]
        for key in ("device", "large-queues"):
            self.assertEqual("device-build", jobs[key]["needs"], key)
            # Without this, a failed build job would skip the jobs, and the tests of the night would not run.
            self.assertIn("!cancelled()", jobs[key]["if"], key)
        self.assertIn("!inputs.queues_only", jobs["device"]["if"])
        self.assertNotIn("device-build", str(jobs["generated-cases"].get("needs")), "The job of the core module needs no app")
        for key in ("device", "large-queues"):
            take = next(step for step in jobs[key]["steps"] if step.get("name") == "Take the build cache of the build job")
            # The build job has ended before these jobs start, so a cache that is not there does not come.
            self.assertLessEqual(int(take["env"]["HANDOFF_WAIT_SECONDS"]), 60, key)

    def test_the_build_job_is_a_required_check_and_no_name_changed(self):
        # The ruleset of main requires every check of a pull request. A build job that fails leaves the device jobs to build the app themselves, and it
        # still fails the pull request, so that a broken handover does not stay unseen.
        required = (ROOT / ".github" / "required-checks.txt").read_text(encoding="utf-8").splitlines()
        self.assertIn("Build for device tests", required)
        names = {job["name"] for job in workflow("check.yml")["jobs"].values()}
        self.assertTrue({"Build for device tests", "Build and lint", "Release scripts", "Android ${{ matrix.api }} device tests"} <= names)

    def test_only_the_build_job_hands_over_a_cache(self):
        uploads = []
        for path in sorted(WORKFLOWS.glob("*.yml")):
            for key, job in (yaml.safe_load(path.read_text(encoding="utf-8")).get("jobs") or {}).items():
                for step in job.get("steps") or []:
                    if str((step.get("with") or {}).get("name", "")).startswith(build_cache_handoff.ARTIFACT):
                        uploads.append(f"{path.name}:{key}")
        self.assertEqual([], uploads, "The artifact is uploaded by the action of the build job")
        users = [f"{path.name}:{key}" for path in sorted(WORKFLOWS.glob("*.yml")) for key, job in (yaml.safe_load(path.read_text(encoding="utf-8")).get("jobs") or {}).items()
                 if "./.github/actions/build-for-device-tests" in str(job.get("steps"))]
        self.assertEqual(["check.yml:device-build", "nightly.yml:device-build"], users)

    def test_the_build_cache_is_not_the_cache_that_the_build_job_of_the_checks_saves(self):
        # The folder is under the temporary folder of the runner, so that the cache of the libraries holds no outputs of a build.
        self.assertNotIn("build-cache", str(action("gradle-cache")))
        self.assertTrue(re.search(r"\$RUNNER_TEMP/build-cache", action("build-cache")["runs"]["steps"][0]["run"]))


if __name__ == "__main__":
    unittest.main()
