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
SCRIPT = ROOT / "scripts" / "apps_handoff.py"
WORKFLOWS = ROOT / ".github" / "workflows"
ACTIONS = ROOT / ".github" / "actions"
sys.path.insert(0, str(SCRIPT.parent))
import apps_handoff  # noqa: E402
import run_tests_with_adb  # noqa: E402

# A stand-in for the gh tool. PLAN gives, for each artifact name, what GitHub answers to the questions in turn: none, found, expired or refused, and
# for the download, the results in turn: ok, failed or half for a download that breaks off after one app. The last answer repeats. A question that carries the entity tag of an earlier answer gets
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

if args[0] == "api" and "/attempts/" in args[1]:
    step = next_step("build-job", "queued")
    if step == "refused":
        sys.exit(1)
    print("completed Decision on the device tests\\n" + ("" if step == "missing" else step + " Build for device tests\\n") + "in_progress Android 36 device tests, part 1 of 8")
elif args[0] == "api":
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
    step = next_step("download", "ok")
    folder = pathlib.Path(args[args.index("--dir") + 1])
    for app in ["debug/app-debug.apk", "androidTest/debug/app-debug-androidTest.apk"][:{"failed": 0, "half": 1, "ok": 2}[step]]:
        # The real tool does not write over a file that is there.
        if (folder / app).exists():
            sys.stderr.write("error extracting zip archive: file exists\\n")
            sys.exit(1)
        (folder / app).parent.mkdir(parents=True, exist_ok=True)
        (folder / app).write_text(app)
    if step != "ok":
        sys.stderr.write("HTTP 500: server error\\n")
        sys.exit(1)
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
        self.apps = self.folder / "app" / "build" / "outputs" / "apk"
        self.env = {**os.environ, "PATH": f"{bin_folder}{os.pathsep}{os.environ['PATH']}", "FAKE_GH_STATE": str(self.state),
                    "GITHUB_REPOSITORY": "owner/repository", "GITHUB_RUN_ID": "123", "GITHUB_RUN_ATTEMPT": "1",
                    "HANDOFF_WAIT_SECONDS": "5", "HANDOFF_POLL_SECONDS": "0.05"}

    def run_script(self, plan: dict, *arguments: str, **env: str):
        (self.state / "plan.json").write_text(json.dumps(plan))
        (self.state / "counts.json").unlink(missing_ok=True)
        return subprocess.run([sys.executable, str(SCRIPT), *arguments], cwd=self.folder, capture_output=True, text=True, env={**self.env, **env}, timeout=60)

    def taken(self) -> set[str]:
        return {str(path.relative_to(self.apps)) for path in self.apps.rglob("*") if path.is_file()}

    def calls(self) -> list[str]:
        return (self.state / "calls.txt").read_text().splitlines() if (self.state / "calls.txt").exists() else []

    def test_the_apps_of_the_build_job_are_taken_at_once_and_put_where_gradle_puts_them(self):
        done = self.run_script({"apps-for-device-tests": ["found"]})
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertEqual({"debug/app-debug.apk", "androidTest/debug/app-debug-androidTest.apk"}, self.taken())
        self.assertEqual([run_tests_with_adb.APP, run_tests_with_adb.TESTS], [apps_handoff.FOLDER / app for app in apps_handoff.APPS])
        self.assertIn("Took the apps of the build job", done.stdout)
        self.assertIn("run download 123 --repo owner/repository --name apps-for-device-tests --dir app/build/outputs/apk", self.calls())

    def test_the_job_waits_until_the_build_job_hands_over(self):
        done = self.run_script({"apps-for-device-tests": ["none", "none", "none", "found"]})
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertEqual(2, len(self.taken()))
        self.assertEqual(4, len([call for call in self.calls() if call.endswith("name=apps-for-device-tests")]))

    def test_an_unchanged_answer_is_asked_for_with_its_entity_tag(self):
        # GitHub does not count an answer "not modified" against the limit of the token, so only the first question of each name counts.
        self.run_script({"apps-for-device-tests": ["none", "none", "found"]})
        questions = [call for call in self.calls() if call.endswith("name=apps-for-device-tests")]
        self.assertNotIn("If-None-Match", questions[0])
        self.assertTrue(all('If-None-Match: W/"tag"' in call for call in questions[1:]), questions)

    def test_a_job_does_not_wait_for_a_build_job_that_failed(self):
        done = self.run_script({"apps-for-device-tests-failed-1": ["found"]}, HANDOFF_WAIT_SECONDS="30")
        # The result says that the same build would fail in this job too (scripts/build_in_background.sh).
        self.assertEqual(4, done.returncode, done.stderr)
        self.assertIn("The build job failed", done.stdout)
        self.assertFalse(self.apps.exists())
        self.assertFalse([call for call in self.calls() if call.startswith("run download")])

    def test_the_notice_of_an_earlier_attempt_is_not_read(self):
        done = self.run_script({"apps-for-device-tests-failed-1": ["found"], "apps-for-device-tests": ["none", "found"]}, GITHUB_RUN_ATTEMPT="2")
        self.assertIn("Took the apps", done.stdout)

    def moments(self, plan: dict, **env: str) -> dict[str, str]:
        """The moments that the time check finds in the output of the script."""
        sys.path.insert(0, str(SCRIPT.parent))
        import check_job_times
        return check_job_times.moments_in(self.run_script(plan, **env).stdout)

    def test_the_start_and_the_end_of_the_wait_are_written_for_the_time_check(self):
        told = self.moments({"apps-for-device-tests": ["none"] * 3 + ["found"]}, HANDOFF_POLL_SECONDS="0.5")
        self.assertEqual({"apps_asked", "apps_came"}, set(told))
        self.assertLess(told["apps_asked"], told["apps_came"])
        # Apps that are there at once are told as well.
        self.assertEqual({"apps_asked", "apps_came"}, set(self.moments({"apps-for-device-tests": ["found"]})))

    def test_a_job_that_builds_the_app_itself_says_when_it_stopped_waiting(self):
        self.assertEqual({"apps_asked", "apps_missed"}, set(self.moments({}, HANDOFF_WAIT_SECONDS="0.3")))
        self.assertEqual({"apps_asked", "apps_missed"}, set(self.moments({"apps-for-device-tests-failed-1": ["found"]})))
        # Apps that are there and cannot be downloaded leave the build to the job.
        self.assertEqual({"apps_asked", "apps_missed"}, set(self.moments({"apps-for-device-tests": ["found"], "download": ["failed"]})))

    def test_the_wait_is_limited(self):
        done = self.run_script({}, HANDOFF_WAIT_SECONDS="0.3")
        self.assertEqual(3, done.returncode, done.stderr)
        self.assertIn("handed over no apps within", done.stdout)
        self.assertIn("this job has to build them", done.stdout)

    def test_a_build_job_that_runs_at_the_limit_gets_more_time(self):
        # The pauses between the questions alone are longer than the first limit. Each question starts a program, which can take seconds on a busy machine, so the time
        # of the running build is far longer than all of them.
        plan = {"apps-for-device-tests": ["none"] * 4 + ["found"], "build-job": ["in_progress"]}
        done = self.run_script(plan, HANDOFF_WAIT_SECONDS="0.3", HANDOFF_POLL_SECONDS="0.1", HANDOFF_BUILD_SECONDS="3000")
        self.assertEqual(0, done.returncode, done.stdout)
        # The time of a running build has its limit too.
        done = self.run_script({"build-job": ["in_progress"]}, HANDOFF_WAIT_SECONDS="0.3", HANDOFF_BUILD_SECONDS="0.3")
        self.assertEqual(3, done.returncode, done.stdout)
        # A build job that waits for a runner, or whose state is not known, gets none.
        for state in ("queued", "waiting", "completed", "refused", "missing"):
            self.assertEqual(3, self.run_script({"build-job": [state]}, HANDOFF_WAIT_SECONDS="0.3", HANDOFF_BUILD_SECONDS="50").returncode, state)

    def test_the_script_says_whether_the_build_job_waits_for_a_runner(self):
        for state, answer in (("queued", "true"), ("waiting", "true"), ("in_progress", "false"), ("completed", "false"), ("refused", "true"), ("missing", "true")):
            self.setUp()
            done = self.run_script({"build-job": [state]}, "asks")
            self.assertEqual((0, answer + "\n"), (done.returncode, done.stdout), state)
            self.assertFalse(self.apps.exists())
        self.assertEqual(2, self.run_script({}, "ask").returncode)

    def test_apps_that_expired_are_not_taken(self):
        done = self.run_script({"apps-for-device-tests": ["expired"]}, HANDOFF_WAIT_SECONDS="0.3")
        self.assertEqual(3, done.returncode)
        self.assertFalse([call for call in self.calls() if call.startswith("run download")])

    def test_a_refused_question_does_not_end_the_wait(self):
        done = self.run_script({"apps-for-device-tests": ["refused", "refused", "found"]})
        self.assertIn("Took the apps", done.stdout)
        self.assertEqual(1, done.stdout.count("could not be read"), "The refusal is told once")

    def test_a_download_that_fails_is_tried_again_and_then_left_to_the_build(self):
        for broken in ("failed", "half"):
            self.setUp()
            again = self.run_script({"apps-for-device-tests": ["found"], "download": [broken, "ok"]})
            self.assertEqual(0, again.returncode, again.stdout)
            self.assertEqual(2, len(self.taken()))
        self.setUp()
        gave_up = self.run_script({"apps-for-device-tests": ["found"], "download": ["failed"]})
        self.assertEqual(3, gave_up.returncode)
        self.assertIn("could not be downloaded, so this job has to build them", gave_up.stdout)
        self.assertEqual(3, len([call for call in self.calls() if call.startswith("run download")]))

    def test_apps_that_do_not_come_are_left_to_the_job(self):
        for plan in ({}, {"apps-for-device-tests": ["refused"]}, {"apps-for-device-tests": ["found"], "download": ["failed"]}, {"apps-for-device-tests": ["found"], "download": ["half"]}):
            self.setUp()
            self.assertEqual(3, self.run_script(plan, HANDOFF_WAIT_SECONDS="0.3").returncode, plan)

    def test_the_run_must_be_named(self):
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
    return {key: job for key, job in workflow(name)["jobs"].items() if re.search(r"run_device_tests\.sh|run_tests_with_adb\.py|MONKEY_TEST_APK|connected\w*AndroidTest", str(job.get("steps")))}


class BuildOnce(unittest.TestCase):
    """The app and the test app are built once for a run, by one job. The device jobs of the checks and of the nightly run take both and need no Gradle. Apps that do not
    come in time are built by the job, so the same tests run in every case."""

    def test_the_build_job_builds_what_the_device_jobs_install_and_hands_over_the_folder_that_they_read(self):
        steps = action("build-for-device-tests")["runs"]["steps"]
        build = next(step for step in steps if step.get("name") == "Build the app and the test app")
        self.assertIn(":app:assembleDebug :app:assembleDebugAndroidTest", build["run"])
        upload = next(step for step in steps if step.get("name") == "Hand the apps to the device jobs")
        self.assertEqual(apps_handoff.ARTIFACT, upload["with"]["name"])
        # The artifact starts at this folder, because the path is one folder.
        self.assertEqual(f"{apps_handoff.FOLDER}/", upload["with"]["path"])
        # An empty upload is an error, so that a build job that built nothing does not hand over nothing.
        self.assertEqual("error", upload["with"]["if-no-files-found"])
        # A job that is started again replaces the apps, and the apps of an earlier attempt stay for the jobs that run alone.
        self.assertIs(True, upload["with"]["overwrite"])

    def test_a_build_job_that_failed_tells_the_jobs_that_wait(self):
        steps = action("build-for-device-tests")["runs"]["steps"]
        notice = steps[-1]
        self.assertEqual("failure()", notice["if"])
        self.assertEqual(f"{apps_handoff.FAILED}-${{{{ github.run_attempt }}}}", notice["with"]["name"])

    def test_the_checks_and_the_nightly_run_have_one_build_job_each(self):
        for name in ("check.yml", "nightly.yml"):
            job = workflow(name)["jobs"]["device-build"]
            # The checks of a pull request require the name of their job, so that the job of the nightly run has another name.
            self.assertEqual("Build for device tests" if name == "check.yml" else "Build for nightly device tests", job["name"])
            self.assertIn("./.github/actions/build-for-device-tests", str(job["steps"]), name)
            # In the checks it waits for the short job that says whether this run leaves the slow jobs to the top of its stack.
            # The night first decides whether it runs at all, and the checks where the pull request stands in its stack.
            self.assertEqual("stack" if name == "check.yml" else "start", job.get("needs"), name)
            # The job sets up Gradle like every other job that runs it, with the libraries from the cache of the build files.
            self.assertIn("./.github/actions/gradle-cache", str(job["steps"]), name)
        self.assertEqual(["stack", "device-decision", "device-build"], list(workflow("check.yml")["jobs"])[:3], "Other jobs wait for these three, so they stand first")

    def test_the_build_job_asks_for_its_runner_before_the_device_jobs_do(self):
        # GitHub creates a job when the last job that it needs has ended, and it does not start the jobs of one moment in the order of the file. The device jobs need the
        # decision, which begins when the build job is created and not before it, so they are created some seconds after the build job in every run.
        jobs = workflow("check.yml")["jobs"]
        self.assertIn("device-decision", jobs["device"]["needs"])
        self.assertEqual(jobs["device-build"]["needs"], jobs["device-decision"]["needs"])

    def test_the_build_job_has_a_time_budget_and_the_time_check_waits_for_it(self):
        budgets = json.loads((ROOT / ".github" / "time-budgets.json").read_text())
        self.assertIn("Build for device tests", budgets["job_minutes"])
        self.assertIn("device-build", workflow("check.yml")["jobs"]["budgets"]["needs"])

    def test_a_job_that_runs_device_tests_takes_the_apps_and_restores_and_starts_no_gradle(self):
        found = []
        for name in ("check.yml", "nightly.yml"):
            for key, job in device_test_jobs(name).items():
                where, text = f"{name}:{key}", str(job["steps"])
                found.append(where)
                self.assertEqual("read", job["permissions"]["actions"], where)
                take = "scripts/apps_handoff.py" if name == "check.yml" else "./.github/actions/apps-for-device-tests"
                self.assertIn(take, text, where)
                self.assertLess(text.index(take), text.index("./.github/actions/run-on-emulator"), where)
                # Each of these costs a device job a minute or more. A job that finds no apps builds them through the script or the action above.
                usual = str([step for step in job["steps"] if step.get("if") != "steps.build-job.outputs.waits != 'false'"])
                for gradle in ("./.github/actions/gradle-cache", "setup-gradle", "gradle_with_retry.sh", "gradlew", "connectedDebugAndroidTest"):
                    self.assertNotIn(gradle, usual, where)
        self.assertEqual(["check.yml:device", "nightly.yml:device", "nightly.yml:device-on-its-side", "nightly.yml:large-queues", "nightly.yml:long-play", "nightly.yml:monkey-fake-tidal", "nightly.yml:screens-compared"], sorted(found))

    def test_the_check_takes_the_apps_while_the_emulator_starts_and_does_not_wait_for_the_build_job_to_start(self):
        device = workflow("check.yml")["jobs"]["device"]
        # A job that needs the build job would start its emulator only after the build, and the check would take that much longer. The two jobs that it needs ask
        # GitHub some questions and take seconds, while the build goes on.
        self.assertEqual(["stack", "device-decision"], device["needs"])
        # While the build job has no runner, the job restores the libraries, because it may have to build the apps itself.
        ask = next(step for step in device["steps"] if step.get("id") == "build-job")
        self.assertIn("waits=$(python3 scripts/apps_handoff.py asks)", ask["run"])
        libraries = [step["uses"] for step in device["steps"] if step.get("if") == "steps.build-job.outputs.waits != 'false'"]
        self.assertEqual(["./.github/actions/gradle-cache", "./.github/actions/maven-mirror"], libraries)
        start = next(step for step in device["steps"] if step.get("name") == "Start to take the app and the test app")
        self.assertEqual({"BUILD_UNLESS": "python3 scripts/apps_handoff.py", "GH_TOKEN": "${{ github.token }}"}, start["env"])
        self.assertIn("scripts/build_in_background.sh start :app:assembleDebug :app:assembleDebugAndroidTest", start["run"])
        self.assertLess(str(device["steps"]).index("build_in_background.sh start"), str(device["steps"]).index("./.github/actions/run-on-emulator"))
        self.assertIn("scripts/build_in_background.sh wait", str(device["steps"]))

    def test_the_nightly_jobs_run_after_the_build_job_even_when_it_failed(self):
        jobs = workflow("nightly.yml")["jobs"]
        for key in ("device", "large-queues", "long-play", "monkey-fake-tidal"):
            self.assertEqual(["start", "device-build"], jobs[key]["needs"], key)
            # Without this, a failed build job would skip the jobs, and the tests of the night would not run.
            self.assertIn("!cancelled()", jobs[key]["if"], key)
        self.assertIn("!inputs.queues_only", jobs["device"]["if"])
        self.assertNotIn("device-build", str(jobs["generated-cases"].get("needs")), "The job of the core module needs no app")
        take, *build = action("apps-for-device-tests")["runs"]["steps"]
        # The build job has ended before these jobs start, so apps that are not there do not come. Whatever the reason is, the job then builds them.
        self.assertLessEqual(int(take["env"]["HANDOFF_WAIT_SECONDS"]), 60)
        self.assertIn("python3 scripts/apps_handoff.py || came=false", take["run"])
        self.assertEqual({"steps.handoff.outputs.came != 'true'"}, {step["if"] for step in build})
        self.assertIn(":app:assembleDebug :app:assembleDebugAndroidTest", build[-1]["run"])

    def test_the_build_job_is_a_required_check_and_no_name_changed(self):
        # The ruleset of main requires every check of a pull request. A device job that finds no apps in time builds them itself, and a build job that fails still fails the
        # pull request, so that a broken handover does not stay unseen.
        required = (ROOT / ".github" / "required-checks.txt").read_text(encoding="utf-8").splitlines()
        self.assertIn("Build for device tests", required)
        names = {job["name"] for job in workflow("check.yml")["jobs"].values()}
        self.assertTrue({"Build for device tests", "Build and lint", "Release scripts", "Android ${{ matrix.api }} device tests"} <= names)

    def test_only_the_build_job_hands_over_apps(self):
        uploads = []
        for path in sorted(WORKFLOWS.glob("*.yml")):
            for key, job in (yaml.safe_load(path.read_text(encoding="utf-8")).get("jobs") or {}).items():
                for step in job.get("steps") or []:
                    if str((step.get("with") or {}).get("name", "")).startswith(apps_handoff.ARTIFACT):
                        uploads.append(f"{path.name}:{key}")
        self.assertEqual([], uploads, "The artifact is uploaded by the action of the build job")
        users = [f"{path.name}:{key}" for path in sorted(WORKFLOWS.glob("*.yml")) for key, job in (yaml.safe_load(path.read_text(encoding="utf-8")).get("jobs") or {}).items()
                 if "./.github/actions/build-for-device-tests" in str(job.get("steps"))]
        self.assertEqual(["check.yml:device-build", "new-tests.yml:build", "nightly.yml:device-build"], users)


if __name__ == "__main__":
    unittest.main()
