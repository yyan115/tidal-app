import math
import os
import pathlib
import re
import stat
import subprocess
import sys
import tempfile
import time
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
import lost_emulators  # noqa: E402
import night_side  # noqa: E402

LIMIT = ROOT / "scripts" / "limit.sh"
ALIVE = ROOT / "scripts" / "emulator_alive.sh"
WORKFLOWS = ROOT / ".github" / "workflows"
ACTION = ROOT / ".github" / "actions" / "run-on-emulator" / "action.yml"


def fake_adb(folder: pathlib.Path, body: str) -> dict:
    adb = folder / "adb"
    adb.write_text("#!/usr/bin/env bash\n" + body, encoding="utf-8")
    adb.chmod(adb.stat().st_mode | stat.S_IEXEC)
    return {**os.environ, "PATH": f"{folder}{os.pathsep}{os.environ['PATH']}"}


class Limit(unittest.TestCase):
    """A step of a device job that waits for the emulator ends at its limit and says what it waited for. Without it, a job of the checks waited for an hour."""

    def run_limit(self, *arguments: str, adb_body: str = 'echo "List of devices attached"\n'):
        # The script asks adb for its devices when the limit is reached, and the real adb would start its server for that.
        with tempfile.TemporaryDirectory() as name:
            env = {**fake_adb(pathlib.Path(name), adb_body), "LIMIT_KILL_AFTER": "1"}
            began = time.monotonic()
            done = subprocess.run([str(LIMIT), *arguments], capture_output=True, text=True, env=env, timeout=60)
            return done, time.monotonic() - began

    def test_the_result_of_a_command_that_ends_in_time_is_passed_on(self):
        self.assertEqual(0, self.run_limit("5", "A step", "true")[0].returncode)
        done, _ = self.run_limit("5", "A step", "bash", "-c", "echo out; exit 3")
        self.assertEqual(3, done.returncode)
        self.assertIn("out", done.stdout)

    def test_a_command_that_does_not_end_is_stopped_at_the_limit_and_named(self):
        done, took = self.run_limit("1", "The preparation of the emulator", "sleep", "30")
        self.assertEqual(124, done.returncode)
        self.assertLess(took, 10)
        self.assertIn("::error::The preparation of the emulator did not end within 1 seconds", done.stdout)

    def test_a_command_that_ignores_the_request_to_end_is_stopped_by_force(self):
        done, took = self.run_limit("1", "A step", "bash", "-c", "trap '' TERM; sleep 30")
        self.assertEqual(124, done.returncode)
        self.assertLess(took, 15)

    def test_the_whole_process_group_is_stopped(self):
        with tempfile.TemporaryDirectory() as name:
            marker = pathlib.Path(name) / "late"
            self.run_limit("1", "A step", "bash", "-c", f"(sleep 3; touch {marker}) & wait")
            time.sleep(4)
            self.assertFalse(marker.exists())

    def test_a_failed_command_is_ignored_with_the_option_but_a_hang_is_not(self):
        self.assertEqual(0, self.run_limit("-i", "5", "A step", "false")[0].returncode)
        self.assertEqual(124, self.run_limit("-i", "1", "A step", "sleep", "30")[0].returncode)

    def test_the_devices_that_adb_sees_are_listed_when_the_limit_is_reached(self):
        done, _ = self.run_limit("1", "A step", "sleep", "30", adb_body='echo "emulator-5554 offline"\n')
        self.assertIn("emulator-5554 offline", done.stdout)

    def test_wrong_arguments_are_refused(self):
        for arguments in ((), ("5", "A step"), ("soon", "A step", "true")):
            self.assertEqual(2, self.run_limit(*arguments)[0].returncode, arguments)


class EmulatorAlive(unittest.TestCase):
    def run_alive(self, adb_body: str, **env: str):
        with tempfile.TemporaryDirectory() as name:
            folder = pathlib.Path(name)
            marker = folder / "emulator-ready"
            marker.write_text("")
            done = subprocess.run([str(ALIVE)], capture_output=True, text=True, timeout=60,
                                  env={**fake_adb(folder, adb_body), "EMULATOR_READY_FILE": str(marker), **env})
            return done, marker.exists()

    def test_an_emulator_that_answers_keeps_its_marker(self):
        done, kept = self.run_alive('echo alive\n')
        self.assertEqual(0, done.returncode)
        self.assertTrue(kept)

    def test_an_emulator_that_is_offline_loses_its_marker_so_that_the_job_starts_it_again(self):
        done, kept = self.run_alive('echo "error: device offline" >&2; exit 1\n')
        self.assertEqual(1, done.returncode)
        self.assertFalse(kept)
        self.assertIn("device offline", done.stdout)

    def test_an_emulator_that_does_not_answer_is_not_waited_for(self):
        began = time.monotonic()
        done, kept = self.run_alive('sleep 30\n', ALIVE_SECONDS="1")
        self.assertLess(time.monotonic() - began, 10)
        self.assertEqual(1, done.returncode)
        self.assertFalse(kept)
        self.assertIn("nothing within 1 seconds", done.stdout)


def workflow(name: str) -> dict:
    return yaml.safe_load((WORKFLOWS / name).read_text(encoding="utf-8"))


def device_steps():
    """Each step of the checks and of the nightly run that runs on an emulator: the workflow, the job and the step."""
    for name in ("check.yml", "nightly.yml"):
        for key, job in workflow(name)["jobs"].items():
            for step in job.get("steps") or []:
                if step.get("uses") == "./.github/actions/run-on-emulator":
                    yield name, key, job, step


class DeviceJobRules(unittest.TestCase):
    """The rules for the steps of a device job: every wait has a limit, and an emulator that does not come up or is lost is started again once."""

    def test_the_device_jobs_of_the_checks_and_of_the_nightly_run_are_all_covered(self):
        found = sorted(f"{name}:{key}" for name, key, _, _ in device_steps())
        self.assertEqual(["check.yml:device", "nightly.yml:device", "nightly.yml:device-on-its-side", "nightly.yml:large-queues", "nightly.yml:long-play", "nightly.yml:monkey",
                          "nightly.yml:monkey-fake-tidal", "nightly.yml:release-app", "nightly.yml:screens-compared"], found)
        for name in ("check.yml", "nightly.yml"):
            self.assertNotIn("reactivecircus/android-emulator-runner", (WORKFLOWS / name).read_text(encoding="utf-8"))

    def test_every_command_that_waits_for_the_emulator_runs_under_a_limit(self):
        waits = ("adb shell", "prepare_emulator.sh", "ensure_network.sh", "quiet_emulator_log.sh", "close_notices.sh", "run_device_tests.sh",
                 "run_tests_with_adb.py", "gradle_with_retry.sh", "check_outside_events.sh", "check_first_press.sh", "monkey_run.sh", "check_release_app.sh", "getprop")
        for name, key, _, step in device_steps():
            for line in step["with"]["script"].splitlines():
                if any(word in line for word in waits):
                    self.assertIn("scripts/limit.sh", line, f"{name}:{key} has a command without a limit: {line}")
                    self.assertRegex(line, r"scripts/limit\.sh (-i )?\d+ \"[A-Z][^\"]+\" ", f"{name}:{key} gives no name to its limit: {line}")

    def test_the_parts_that_check_the_app_from_outside_build_the_stand_in_while_the_emulator_starts(self):
        steps = workflow("check.yml")["jobs"]["device"]["steps"]
        build = next(step for step in steps if "scripts/build_standin.sh" in str(step.get("run")))
        script = next(step for step in steps if step.get("uses") == "./.github/actions/run-on-emulator")["with"]["script"]
        parts = re.findall(r'if \[ "\$\{\{ matrix\.part \}\}" = (\d+) \]; then scripts/limit\.sh \d+ "[^"]+" scripts/check_', script)
        self.assertEqual(2, len(parts))
        self.assertEqual(" || ".join(f"matrix.part == {part}" for part in parts), build["if"])
        # The build holds no stream of its step, so the step ends at once, and the checks look for the file under this name.
        self.assertRegex(build["run"], r"^nohup nice scripts/build_standin\.sh build-log/standin\.apk > \S+ 2>&1 < /dev/null &$")
        self.assertIn("standin_apk=\"${STANDIN_APK:-build-log/standin.apk}\"", (ROOT / "scripts" / "outside_app.sh").read_text(encoding="utf-8"))
        # A file that is not complete is never found under the name.
        lines = (ROOT / "scripts" / "build_standin.sh").read_text(encoding="utf-8").rstrip().splitlines()
        self.assertEqual('mv "$work/standin.apk" "$target"', lines[-1])
        self.assertIn("set -eu", lines)

    def test_the_wait_for_the_build_has_a_limit_in_the_checks(self):
        script = next(step for name, _, _, step in device_steps() if name == "check.yml")["with"]["script"]
        self.assertRegex(script, r"BUILD_WAIT_SECONDS=\d+ scripts/build_in_background.sh wait")
        self.assertLessEqual(int(re.search(r"BUILD_WAIT_SECONDS=(\d+)", script).group(1)), 600)

    def test_a_failed_pipe_or_swallowed_command_does_not_hide_a_hang(self):
        for name, key, _, step in device_steps():
            self.assertNotIn("|| true", step["with"]["script"], f"{name}:{key} hides a failure. Use the option -i of scripts/limit.sh")

    def test_a_command_in_the_background_holds_no_stream_of_the_step(self):
        # The action that runs the lines waits ten seconds for the streams of a line that has ended, so a command that stays behind with one of them costs each job ten seconds.
        found = 0
        for name, key, _, step in device_steps():
            for line in step["with"]["script"].splitlines():
                if line.rstrip().endswith("&"):
                    found += 1
                    self.assertRegex(line, r" > .+\.txt 2>&1 < /dev/null &$", f"{name}:{key}")
        self.assertEqual(9, found)

    def test_the_marker_of_a_ready_emulator_comes_after_its_preparation_and_before_the_tests(self):
        for name, key, _, step in device_steps():
            script = step["with"]["script"]
            marker = script.index("touch build-log/emulator-ready")
            for before in ("scripts/prepare_emulator.sh", "scripts/ensure_network.sh", "scripts/quiet_emulator_log.sh"):
                self.assertLess(script.index(before), marker, f"{name}:{key} {before}")
            tests = min(script.index(word) for word in ("run_device_tests.sh", "run_tests_with_adb.py", "monkey_run.sh", "check_release_app.sh") if word in script)
            self.assertLess(marker, script.index("scripts/emulator_alive.sh"), f"{name}:{key}")
            self.assertLess(script.index("scripts/emulator_alive.sh"), tests, f"{name}:{key}")
            # The log of each start of the emulator is kept apart.
            self.assertIn("$EMULATOR_ATTEMPT", script, f"{name}:{key}")

    def test_the_emulator_is_started_again_once_and_only_when_its_marker_is_missing(self):
        steps = yaml.safe_load(ACTION.read_text(encoding="utf-8"))["runs"]["steps"]
        runners = [step for step in steps if "scripts/run_on_emulator.sh" in step.get("run", "")]
        self.assertEqual(["first", "second"], [step["id"] for step in runners])
        self.assertEqual(["1", "2"], [step["env"].pop("EMULATOR_ATTEMPT") for step in runners])
        self.assertEqual((runners[0]["run"], runners[0]["env"]), (runners[1]["run"], runners[1]["env"]), "Both starts run the same emulator and the same script")
        # A start that fails does not end the step, because the next steps answer it.
        self.assertEqual([True, True], [step["continue-on-error"] for step in runners])
        stop = next(step for step in steps if step.get("id") == "stop")
        # The condition says: the first start failed, and the emulator had not been marked as ready, or scripts/run_tests_with_adb.py has taken the marker back because the
        # emulator was lost and no test had failed.
        self.assertEqual("steps.first.outcome == 'failure' && hashFiles('build-log/emulator-ready') == ''", stop["if"])
        self.assertIn("is started again", stop["run"])
        # An emulator that stands still would keep the port of the second one.
        self.assertIn("pkill -KILL -f qemu-system", stop["run"])
        self.assertEqual("steps.stop.outcome == 'success'", next(step for step in runners if step["id"] == "second")["if"])
        # A start that failed after the marker, with a failed test or a failed build, is never started again, and the job fails.
        final = steps[-1]
        self.assertEqual("always() && steps.first.outcome != 'success' && steps.second.outcome != 'success'", final["if"])
        self.assertIn("exit 1", final["run"])
        self.assertIn("failed twice", final["run"])

    def test_a_job_that_lost_its_emulator_keeps_the_record_under_a_name_that_the_count_asks_for(self):
        steps = yaml.safe_load(ACTION.read_text(encoding="utf-8"))["runs"]["steps"]
        keep = next(step for step in steps if step.get("uses", "").startswith("actions/upload-artifact@"))
        self.assertEqual(f"always() && hashFiles('{lost_emulators.LOG}') != ''", keep["if"])
        self.assertEqual(("lost-emulator-${{ github.job }}-${{ strategy.job-index }}", str(lost_emulators.LOG), 90),
                         (keep["with"]["name"], keep["with"]["path"], keep["with"]["retention-days"]))
        # The last step can fail the action, and the steps after it would not run.
        self.assertLess(steps.index(keep), len(steps) - 1)
        for name, key, job, _ in device_steps():
            # The devices on their side come from scripts/night_side.py, which gives two at most.
            sizes = [len(night_side.DEVICES if isinstance(values, str) else values) for values in job["strategy"]["matrix"].values()]
            self.assertLessEqual(math.prod(sizes), lost_emulators.JOBS.get(key, 0), f"{name}:{key}")

    def test_the_install_of_the_emulator_is_told_to_the_time_check(self):
        """The time check takes the time of a slow download of the system image off the time of the job. The script says when the install began and when it was done."""
        run = (ROOT / "scripts" / "run_on_emulator.sh").read_text(encoding="utf-8").splitlines()
        told = 'echo "Moment of the job: {} $(date -u +%FT%TZ)"'
        install = next(number for number, line in enumerate(run) if "install_emulator.py" in line)
        self.assertEqual([told.format("emulator_install_began"), told.format("emulator_installed")], [run[install - 1], run[install + 1]])

    def test_the_start_of_the_emulator_has_a_limit(self):
        # The emulators start in 20 to 60 seconds, and in two minutes on a slow day.
        start = (ROOT / "scripts" / "boot_emulator.sh").read_text(encoding="utf-8")
        self.assertLessEqual(int(re.search(r"EMULATOR_BOOT_SECONDS:-(\d+)\}", start).group(1)), 240)
        self.assertNotIn("EMULATOR_BOOT_SECONDS", ACTION.read_text(encoding="utf-8"))

    def test_each_limit_is_below_the_limit_of_its_step_and_each_step_below_the_limit_of_its_job(self):
        for name, key, job, step in device_steps():
            limits = [int(value) for value in re.findall(r"scripts/limit\.sh (?:-i )?(\d+) ", step["with"]["script"])]
            step_seconds = int(step["timeout-minutes"]) * 60
            self.assertLess(max(limits), step_seconds, f"{name}:{key}")
            self.assertLess(step["timeout-minutes"], job["timeout-minutes"], f"{name}:{key}")
        check = workflow("check.yml")["jobs"]["device"]
        # The job of a part took 5.6 to 11.7 minutes. A hung job ended after an hour.
        self.assertLessEqual(check["timeout-minutes"], 45)

    def test_a_failed_test_is_never_run_again_by_the_scripts(self):
        # The tests are started once by the script, and no step of the action starts them again.
        steps = yaml.safe_load(ACTION.read_text(encoding="utf-8"))["runs"]["steps"]
        self.assertNotIn("run_device_tests", str(steps))
        for name in ("run_device_tests.sh", "run_tests_with_adb.py"):
            self.assertNotIn("retry", (ROOT / "scripts" / name).read_text(encoding="utf-8").lower(), name)


if __name__ == "__main__":
    unittest.main()
