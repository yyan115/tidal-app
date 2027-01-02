import itertools
import json
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
import zlib

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
NIGHTLY = ROOT / ".github" / "workflows" / "nightly.yml"
PACKAGE = "io.github.yyan115.opentune"
sys.path.insert(0, str(ROOT / "scripts"))
import changed_tests  # noqa: E402
import kotlin_tests  # noqa: E402
import nightly_halves  # noqa: E402


def nightly() -> dict:
    return yaml.safe_load(NIGHTLY.read_text(encoding="utf-8"))


def runs(condition: str | None, **inputs) -> bool:
    """Whether a job with this condition runs. The inputs that a run leaves out are empty, as in a run that the schedule starts. The expressions of the
    nightly workflow use the inputs, !cancelled(), always(), the operators and contains(fromJSON('[...]'), value), which are read here as Python."""
    if condition is None:
        return True
    text = str(condition).strip().removeprefix("${{").removesuffix("}}").strip()
    text = text.replace("!cancelled()", "True").replace("always()", "True").replace("&&", " and ").replace("||", " or ")
    text = re.sub(r"fromJSON\('(\[[^']*\])'\)", lambda found: json.dumps(json.loads(found.group(1))), text)
    # The job that decides whether the night runs has let it run.
    text = text.replace("needs.start.outputs.run", "'true'")
    text = re.sub(r"inputs\.(\w+)", lambda found: f"inputs.get('{found.group(1)}', '')", text)
    text = re.sub(r"!(?!=)", " not ", text)
    text = re.sub(r"contains\((\[[^\]]*\]), (.*)\)\s*$", r"((\2) in \1)", text)
    return bool(eval(text, {"__builtins__": {}}, {"inputs": inputs}))  # noqa: S307 the text is the workflow of this repository


def jobs_that_run(**inputs) -> list[str]:
    """The jobs that start. A job without a status function in its condition is skipped when a job that it needs did not run, and one with always() or !cancelled() is not."""
    jobs, ran = nightly()["jobs"], set()
    for _ in jobs:
        for name, job in jobs.items():
            condition = str(job.get("if", ""))
            needs = job.get("needs") or []
            needs = [needs] if isinstance(needs, str) else needs
            if runs(job.get("if"), **inputs) and ("always()" in condition or "!cancelled()" in condition or all(need in ran for need in needs)):
                ran.add(name)
    return sorted(ran)


def emulator_step(job: dict) -> dict:
    return next(step for step in job["steps"] if step.get("uses") == "./.github/actions/run-on-emulator")


def device_matrix() -> list[dict]:
    """The values of each job of the matrix of the device tests."""
    matrix = nightly()["jobs"]["device"]["strategy"]["matrix"]
    return [dict(zip(matrix, values)) for values in itertools.product(*matrix.values())]


def rendered(text: str, values: dict) -> str:
    """The text of a job of the matrix with the values of its matrix, such as its name."""
    def value(found: re.Match) -> str:
        current = values
        for key in found.group(1).split(".")[1:]:
            current = current[key]
        return str(current)
    return re.sub(r"\$\{\{\s*(matrix\.[\w.]+)\s*\}\}", value, text)


# The name of the job of one part of a pair, such as "Android 29, small phone, part 1 of 2".
HALF = re.compile(r"^Android ([\d.]+), ([^,]+), part (\d+) of (\d+)$")


def parts_of_a_pair() -> int:
    return len(nightly()["jobs"]["device"]["strategy"]["matrix"].get("part", [1]))


def planned_seconds(parts: int) -> list[float]:
    """The seconds of the tests of each part of a pair on the slowest screen and version, from the numbers of the plan of the many runs of a pull request
    (scripts/changed_tests.py). A test goes to its part as DeviceTestParts gives it, by a checksum of its name. The parameters of a parameterized test
    are not in the sources as the runner names them, so its time is divided evenly."""
    group = next(group for group in changed_tests.GROUPS if group.kind == "device")
    declarations = [declaration for folder in group.sources for path in sorted((ROOT / folder).rglob("*.kt"))
                    for declaration in kotlin_tests.parse(path.relative_to(ROOT).as_posix(), path.read_text(encoding="utf-8"))]
    parameterized = {declaration.fqn for declaration in declarations if declaration.parameterized}
    times = changed_tests.times_of(changed_tests.DEVICE_TEST_TIMES)
    totals = [0.0] * parts
    for class_name, tests in changed_tests.test_classes(declarations).items():
        for test in tests:
            name = f"{class_name}#{test}"
            seconds = changed_tests.SHARED_DEVICE_SECONDS.get(name) or times.get(name, changed_tests.DEVICE_SECONDS) / changed_tests.DEVICE_RUNS
            if class_name in parameterized:
                totals = [total + seconds / parts for total in totals]
            else:
                totals[zlib.crc32(name.encode()) % parts] += seconds
    return totals


class ChecksAfterTheDeviceTests(unittest.TestCase):
    """The checks from outside the app run after the device tests of the night, also when a test failed. Two nights had a failed test in every job, and nobody knew
    that neither check had started on any phone."""

    # The commands from the device tests on, and the three that they start.
    TESTS, EVENTS, PRESS = "run_device_tests.sh", "check_outside_events.sh", "check_first_press.sh"

    def run_commands(self, part: str | None = None, gone: bool = False, **codes: int) -> tuple[int, list[str]]:
        """Runs the commands of a job of the given part as scripts/run_on_emulator.sh does, with a stand-in for each script that ends with the code it is
        given. Three is a lost emulator. With gone, the emulator gives no answer once the tests have ended. Without a part the commands run as on a machine that
        runs both at once. The arguments of the tests are kept."""
        script = emulator_step(nightly()["jobs"]["device"])["with"]["script"].replace("${{ matrix.api }}", "36")
        lines = script.splitlines()
        commands = lines[lines.index("scripts/emulator_alive.sh") + 1:]
        with tempfile.TemporaryDirectory() as name:
            folder = pathlib.Path(name)
            for name_of in ("scripts", "build-log"):
                (folder / name_of).mkdir()
            (folder / "build-log" / "emulator-ready").touch()
            for name_of in ("limit.sh", "emulator_alive.sh"):
                shutil.copy(ROOT / "scripts" / name_of, folder / "scripts")
            for script in (self.TESTS, self.EVENTS, self.PRESS):
                code = codes.get(script.split("_")[1].removesuffix(".sh"), 0)
                stand_in = folder / "scripts" / script
                stand_in.write_text(f"#!/usr/bin/env bash\necho {script} >> started\necho \"$*\" >> arguments\necho \"${{EARLIER_FAILURE:-unset}}\" >> earlier\n"
                                    f"[ {code} != 3 ] || rm build-log/emulator-ready\nexit {code}\n", encoding="utf-8")
                stand_in.chmod(0o755)
            (folder / "commands.sh").write_text("\n".join(commands) + "\n", encoding="utf-8")
            # The script of the limits asks adb for its devices when a step ran out of its time.
            adb = folder / "bin" / "adb"
            adb.parent.mkdir()
            answer = "echo 'error: device offline'; exit 1" if gone else "echo alive"
            adb.write_text(f"#!/usr/bin/env bash\nif [ \"$*\" = 'shell echo alive' ]; then {answer}; else echo 'List of devices attached'; fi\n", encoding="utf-8")
            adb.chmod(0o755)
            environment = {**os.environ, "PATH": f"{adb.parent}{os.pathsep}{os.environ['PATH']}"}
            environment.pop("PART", None)
            if part is not None:
                environment["PART"] = part
            done = subprocess.run(["bash", "-exo", "pipefail", "commands.sh"], cwd=folder, capture_output=True, text=True, timeout=60, env=environment)
            self.arguments = (folder / "arguments").read_text(encoding="utf-8").splitlines()
            self.earlier = (folder / "earlier").read_text(encoding="utf-8").split()
            self.marker_left = (folder / "build-log" / "emulator-ready").exists()
            return done.returncode, (folder / "started").read_text(encoding="utf-8").splitlines()

    def test_a_job_where_everything_passes_passes(self):
        self.assertEqual((0, [self.TESTS, self.EVENTS, self.PRESS]), self.run_commands())

    def test_every_check_runs_after_a_failure_and_each_failure_fails_the_job(self):
        for failure in ({"device": 1}, {"outside": 1}, {"first": 1}, {"device": 1, "outside": 1}, {"device": 124}):
            code, started = self.run_commands(**failure)
            self.assertNotEqual(0, code, failure)
            self.assertEqual([self.TESTS, self.EVENTS, self.PRESS], started, failure)

    def test_an_emulator_that_is_lost_after_passed_tests_is_started_again_for_the_checks(self):
        code, started = self.run_commands(gone=True)
        self.assertEqual((1, [self.TESTS], False), (code, started, self.marker_left))
        # The first half of a pair has no check after its tests, so it ends green.
        self.assertEqual((0, [self.TESTS]), self.run_commands(part="1", gone=True))

    def test_a_check_is_told_of_a_failure_before_it(self):
        for codes, told in (({}, ["0", "0"]), ({"device": 1}, ["1", "1"]), ({"outside": 1}, ["0", "1"])):
            self.run_commands(**codes)
            self.assertEqual(told, self.earlier[1:], codes)

    def test_a_lost_emulator_ends_the_job_at_once_with_its_own_code(self):
        self.assertEqual((3, [self.TESTS]), self.run_commands(device=3))

    def test_each_part_of_a_pair_runs_its_half_of_the_tests_and_only_the_second_one_the_checks(self):
        for part, started in (("1", [self.TESTS]), ("2", [self.TESTS, self.EVENTS, self.PRESS])):
            self.assertEqual((0, started), self.run_commands(part=part), part)
            self.assertEqual(f"36 {parts_of_a_pair()} {part}", self.arguments[0])
        # A machine that runs a whole job of a pair gives no part, and it runs every test and both checks.
        self.assertEqual((0, [self.TESTS, self.EVENTS, self.PRESS]), self.run_commands())
        self.assertEqual("36 2", self.arguments[0])

    def test_a_failed_test_fails_either_part_and_a_lost_emulator_ends_it(self):
        for part in ("1", "2"):
            self.assertNotEqual(0, self.run_commands(part=part, device=1)[0], part)
            self.assertEqual((3, [self.TESTS]), self.run_commands(part=part, device=3), part)


class LostEmulators(unittest.TestCase):
    """Every script that a job starts on a ready emulator takes the marker back when the emulator is lost, so that the job starts the emulator again."""

    def test_every_script_of_a_ready_emulator_takes_the_marker_back_after_a_loss(self):
        started = set()
        for name in ("check.yml", "nightly.yml"):
            for job in yaml.safe_load((ROOT / ".github" / "workflows" / name).read_text(encoding="utf-8"))["jobs"].values():
                for step in job.get("steps", []):
                    if step.get("uses") == "./.github/actions/run-on-emulator":
                        lines = step["with"]["script"].splitlines()
                        ready = "\n".join(lines[lines.index("touch build-log/emulator-ready") + 1:])
                        started.update(re.findall(r"scripts/(\w+\.(?:sh|py))", ready))
        # These run on the machine of the job and ask the emulator nothing.
        started -= {"limit.sh", "build_in_background.sh", "check_test_times.py"}
        self.assertLessEqual({"run_tests_with_adb.py", "check_outside_events.sh", "monkey_run.sh"}, started)
        for name in sorted(started - {"emulator_alive.sh"}):
            text = (ROOT / "scripts" / name).read_text(encoding="utf-8")
            text += "".join((ROOT / "scripts" / sourced).read_text(encoding="utf-8") for sourced in re.findall(r"^source scripts/(\w+\.sh)$", text, re.MULTILINE))
            self.assertRegex(text, r"EMULATOR_READY_FILE|emulator_alive\.sh", name)


class Halves(unittest.TestCase):
    """Each pair of an Android version and a size of display runs its tests in several jobs, one for each part. Every part of every pair runs once, under a
    name and artifacts of its own, and the night counts as green only with all of them (scripts/nightly_halves.py)."""

    def test_every_pair_has_every_part_once(self):
        matrix = nightly()["jobs"]["device"]["strategy"]["matrix"]
        self.assertNotIn("include", matrix)
        self.assertNotIn("exclude", matrix)
        self.assertEqual(list(range(1, parts_of_a_pair() + 1)), matrix["part"])
        self.assertEqual(9 * 5 * parts_of_a_pair(), len(device_matrix()))
        script = emulator_step(nightly()["jobs"]["device"])["with"]["script"]
        self.assertIn(f"scripts/run_device_tests.sh ${{{{ matrix.api }}}} {parts_of_a_pair()} $PART ", script)
        self.assertEqual("${{ matrix.part }}", emulator_step(nightly()["jobs"]["device"])["env"]["PART"])

    def test_the_names_of_the_jobs_say_which_half_of_which_pair_ran(self):
        job = nightly()["jobs"]["device"]
        names = [rendered(job["name"], values) for values in device_matrix()]
        self.assertEqual(len(names), len(set(names)))
        for name, values in zip(names, device_matrix()):
            found = HALF.match(name)
            self.assertIsNotNone(found, name)
            self.assertEqual((str(values["api"]), values["screen"]["name"], str(values["part"]), str(parts_of_a_pair())), found.groups())
            self.assertRegex(name, nightly_halves.DEVICE_JOB)
        record = next(step for step in job["steps"] if "record_tests.py" in step.get("run", ""))
        self.assertEqual(job["name"], record["env"]["JOB"])
        for other in (value["name"] for key, value in nightly()["jobs"].items() if key != "device"):
            self.assertIsNone(nightly_halves.DEVICE_JOB.match(other), other)

    def test_the_names_that_a_green_night_needs_are_those_of_the_jobs_of_the_matrix(self):
        job = nightly()["jobs"]["device"]
        self.assertEqual([rendered(job["name"], values) for values in device_matrix()], nightly_halves.expected_jobs(NIGHTLY.read_text(encoding="utf-8")))

    def test_the_pictures_of_a_part_are_kept(self):
        # A job of one part leaves the pictures where the tests put them (scripts/run_device_tests.sh), so the upload takes them there.
        script = (ROOT / "scripts" / "run_device_tests.sh").read_text(encoding="utf-8")
        self.assertIn('[ "$first" = "$last" ] || cp -r app/build/outputs/connected_android_test_additional_output ', script)
        upload = next(step for step in nightly()["jobs"]["device"]["steps"] if str(step.get("with", {}).get("name", "")).startswith("android-"))
        self.assertIn("app/build/outputs/connected_android_test_additional_output/", upload["with"]["path"].split())
        self.assertEqual("always()", upload["if"])

    def test_no_job_of_a_part_may_fail_without_the_night(self):
        job = nightly()["jobs"]["device"]
        self.assertNotIn("continue-on-error", job)
        for step in job["steps"]:
            self.assertNotIn("continue-on-error", step, step.get("name"))

    def test_no_two_jobs_of_the_matrix_keep_an_artifact_under_the_same_name(self):
        uploads = [step["with"]["name"] for step in nightly()["jobs"]["device"]["steps"] if step.get("uses", "").startswith("actions/upload-artifact@")]
        self.assertEqual(2, len(uploads))
        for name in uploads:
            self.assertEqual(len(device_matrix()), len({rendered(name, values) for values in device_matrix()}), name)


class PlannedTimes(unittest.TestCase):
    """No job of the device tests is planned with more than about two thirds of a limit, so that a machine that is slower than usual still ends in time.
    The times are those of the plan of the many runs, and the rest of a job is what the 45 jobs of the night of 2026-12-27 needed at most."""

    # The share of a limit that a job may be planned with. It only goes down (.github/limits.json).
    PLANNED_PERCENT = 66
    # The most seconds from the start of a job to its tests, to the first test of a part, for the two checks from outside the app and after the last step.
    BEFORE, START, CHECKS, AFTER = 130, 60, 100, 10

    def too_long(self, parts: int) -> list[str]:
        job = nightly()["jobs"]["device"]
        step = emulator_step(job)
        limit = int(re.search(r'scripts/limit\.sh (\d+) "The device tests"', step["with"]["script"]).group(1))
        found = []
        for part, tests in enumerate(planned_seconds(parts), start=1):
            run = self.START + tests
            whole = self.BEFORE + run + (self.CHECKS if part == parts else 0) + self.AFTER
            for seconds, most, what in ((run, limit, "the tests"), (whole, step["timeout-minutes"] * 60, "the step"), (whole, job["timeout-minutes"] * 60, "the job")):
                if seconds > most * self.PLANNED_PERCENT / 100:
                    found.append(f"Part {part} of {parts} is planned with {seconds:.0f} s for {what}, over {self.PLANNED_PERCENT} percent of its limit of {most} s.")
        return found

    def test_no_job_is_planned_with_more_than_its_share_of_a_limit(self):
        self.assertEqual([], self.too_long(parts_of_a_pair()), "Give each pair of a version and a size more parts, or make its tests faster.")

    def test_one_job_for_the_whole_pair_would_be_found(self):
        self.assertIn("the tests", self.too_long(1)[0])

    def test_the_parts_of_the_runner_are_those_of_the_plan(self):
        # DeviceTestParts takes the parts from its file when the file has as many of them as the run, and otherwise from a checksum of the name of each test.
        parts = json.loads((ROOT / "app" / "src" / "androidTest" / "assets" / "device-test-parts.json").read_text(encoding="utf-8"))["parts"]
        self.assertNotEqual(parts, parts_of_a_pair(), "The plan has to read the parts from the file")
        source = (ROOT / "app" / "src" / "androidTest" / "kotlin" / "io" / "github" / "yyan115" / "opentune" / "DeviceTestParts.kt").read_text(encoding="utf-8")
        self.assertIn("(CRC32().apply { update(name.toByteArray()) }.value % parts).toInt() + 1", source)

    def test_every_shared_test_has_the_seconds_of_its_one_run(self):
        self.assertEqual(set(changed_tests.SHARED_DEVICE_TESTS), set(changed_tests.SHARED_DEVICE_SECONDS))


class UnitTestsOfTheNight(unittest.TestCase):
    def test_the_night_divides_the_unit_tests_as_the_checks_do(self):
        job = nightly()["jobs"]["unit-tests"]
        checks = yaml.safe_load((ROOT / ".github" / "workflows" / "check.yml").read_text(encoding="utf-8"))["jobs"]["unit-test-parts"]
        self.assertEqual(checks["strategy"]["matrix"], job["strategy"]["matrix"])
        self.assertFalse(job["strategy"]["fail-fast"])
        commands = [(step.get("if"), step["run"]) for step in job["steps"] if "gradle" in step.get("run", "")]
        self.assertEqual(["matrix.part != 4", "matrix.part == 4"], [condition for condition, _ in commands])
        self.assertIn(":app:testDebugUnitTest -PunitTestPart=${{ matrix.part }}", commands[0][1])
        self.assertIn(":core:test :lint-rules:test", commands[1][1])

    def test_every_job_of_the_night_that_runs_all_unit_tests_of_the_app_names_its_part(self):
        # A job that runs all of them takes as long as all of them, and one job no longer holds them within its time.
        without = [name for name, job in nightly()["jobs"].items() for step in job.get("steps", [])
                   if ":app:testDebugUnitTest" in step.get("run", "") and "--tests" not in step["run"] and "-PunitTestPart=" not in step["run"]]
        self.assertEqual([], without)

    def test_each_part_keeps_its_record_and_its_reports_under_a_name_of_its_own(self):
        uploads = [step["with"]["name"] for step in nightly()["jobs"]["unit-tests"]["steps"] if step.get("uses", "").startswith("actions/upload-artifact")]
        self.assertEqual(["test-record-unit-part-${{ matrix.part }}", "unit-test-results-part-${{ matrix.part }}"], uploads)


class StartOfTheNight(unittest.TestCase):
    """Every job of the night waits for the job that decides whether the night runs, and does not run when it is left out (scripts/night_start.py)."""

    def test_no_job_of_a_night_that_is_left_out_runs_except_those_that_judge_the_run_itself(self):
        jobs = nightly()["jobs"]
        # A job runs without start having let it when it neither asks start nor needs a job that does. The check of the workflows that did not start
        # looks at the runs since the night before, the table of failed tests at the last nights, and the budgets judge the jobs that ran.
        asks = {key for key, job in jobs.items() if "needs.start.outputs.run != 'false'" in str(job.get("if", ""))}
        follows = {key for key, job in jobs.items() if "if" not in job and job.get("needs") in asks}
        self.assertEqual({"start", "startups", "flaky-tests", "budgets"}, set(jobs) - asks - follows)
        for key in asks:
            needs = jobs[key]["needs"]
            self.assertIn("start", [needs] if isinstance(needs, str) else needs, key)

    def test_the_device_jobs_run_as_many_at_a_time_as_the_start_says(self):
        self.assertEqual("${{ fromJSON(needs.start.outputs.parallel || '20') }}", nightly()["jobs"]["device"]["strategy"]["max-parallel"])

    def test_the_start_gives_its_answer_and_a_night_that_is_left_out_has_the_step_that_names_it(self):
        job = nightly()["jobs"]["start"]
        self.assertEqual(nightly_halves.START_JOB, job["name"])
        self.assertEqual({"run": "${{ steps.decide.outputs.run }}", "parallel": "${{ steps.decide.outputs.parallel }}",
                          "on_its_side": "${{ steps.side.outputs.devices }}"}, job["outputs"])
        self.assertEqual({"contents": "read", "actions": "read"}, job["permissions"])
        decide = next(step for step in job["steps"] if step.get("id") == "decide")
        self.assertEqual("python3 scripts/night_start.py", decide["run"])
        self.assertEqual("${{ inputs.parallel }}", decide["env"]["PARALLEL"])
        left = next(step for step in job["steps"] if step.get("name") == nightly_halves.LEFT_OUT)
        self.assertEqual("steps.decide.outputs.run == 'false'", left["if"])


class NightlyParts(unittest.TestCase):
    """The nightly run can start one part alone, so that a proof does not need the whole night."""

    def test_a_run_of_the_schedule_and_a_run_that_leaves_the_inputs_out_start_every_job(self):
        everything = sorted(nightly()["jobs"])
        self.assertEqual(everything, sorted(jobs_that_run()))
        self.assertEqual(everything, sorted(jobs_that_run(only="everything")))

    def test_a_run_of_the_monkey_alone_starts_the_build_of_the_release_app_and_the_monkey_and_nothing_else_that_builds_or_tests(self):
        self.assertEqual(["budgets", "flaky-tests", "monkey", "monkey-build", "start"], sorted(jobs_that_run(only="monkey")))

    def test_a_run_of_the_monkey_with_the_fake_tidal_alone_starts_the_build_of_the_test_app_and_nothing_else_that_tests(self):
        self.assertEqual(["budgets", "device-build", "flaky-tests", "monkey-fake-tidal", "start"], sorted(jobs_that_run(only="monkey with the fake TIDAL")))

    def test_a_run_of_the_long_play_alone_starts_the_build_of_the_test_app_and_nothing_else_that_tests(self):
        self.assertEqual(["budgets", "device-build", "flaky-tests", "long-play", "start"], sorted(jobs_that_run(only="long play")))

    def test_a_run_of_the_release_app_alone_starts_the_builds_of_both_apps_and_nothing_else_that_tests(self):
        self.assertEqual(["budgets", "device-build", "flaky-tests", "monkey-build", "release-app", "start"], sorted(jobs_that_run(only="release app")))

    def test_a_run_of_the_download_queues_alone_starts_no_monkey_and_no_long_play(self):
        self.assertEqual(["budgets", "device-build", "flaky-tests", "large-queues", "start"], sorted(jobs_that_run(queues_only=True)))

    def test_the_input_for_one_part_names_the_parts_and_starts_with_everything(self):
        inputs = nightly()[True]["workflow_dispatch"]["inputs"]
        self.assertEqual("choice", inputs["only"]["type"])
        self.assertEqual("everything", inputs["only"]["default"])
        self.assertEqual("everything", inputs["only"]["options"][0])
        self.assertEqual(["everything", "monkey", "monkey with the fake TIDAL", "long play", "release app"], inputs["only"]["options"])
        self.assertEqual("45", inputs["long_play_minutes"]["default"])

    def test_the_seed_of_the_run_is_the_seed_of_the_touches_unless_the_run_is_given_one(self):
        for name in ("monkey", "monkey-fake-tidal"):
            step = emulator_step(nightly()["jobs"][name])
            self.assertEqual("${{ inputs.seed || github.run_id }}", step["env"]["SEED"], name)
            self.assertEqual("${{ inputs.monkey_events || '30000' }}", step["env"]["EVENTS"], name)
            self.assertIn('"$SEED" "$EVENTS"', step["with"]["script"], name)
        self.assertIn("Monkey", nightly()[True]["workflow_dispatch"]["inputs"]["seed"]["description"])
        self.assertIn("monkey_events", nightly()[True]["workflow_dispatch"]["inputs"])

    def test_the_apps_of_the_image_that_stop_the_monkey_are_off_before_it_starts(self):
        for name in ("monkey", "monkey-fake-tidal"):
            script = emulator_step(nightly()["jobs"][name])["with"]["script"]
            for app in ("com.google.android.gms", "com.google.android.googlequicksearchbox"):
                self.assertLess(script.index(f"pm disable-user --user 0 {app}\n"), script.index("scripts/monkey_run.sh"), f"{name}: {app}")

    def test_every_job_of_the_night_has_a_time_limit(self):
        for name, job in nightly()["jobs"].items():
            self.assertIn("timeout-minutes", job, name)


class MonkeyJobs(unittest.TestCase):
    """The Monkey runs on the release app of the build, with the limits of the other device jobs, and its result goes into the record of the night."""

    def jobs(self):
        return nightly()["jobs"]["monkey-build"], nightly()["jobs"]["monkey"]

    def test_the_app_of_the_monkey_is_the_release_app_signed_with_a_key_of_the_checks(self):
        build, monkey = self.jobs()
        text = str(build["steps"])
        self.assertIn(":app:assembleRelease", text)
        self.assertNotIn("assembleDebug", text)
        self.assertNotIn("assemblePreview", text)
        self.assertIn("scripts/sign_for_emulator.sh", text)
        self.assertIn("PREVIEW_KEYSTORE_BASE64", text)
        self.assertIn("mapping.txt", text)
        self.assertEqual(["start", "monkey-build"], monkey["needs"])
        # The Monkey jobs do not build anything.
        self.assertNotIn("gradle", str(monkey["steps"]).lower())

    def test_the_package_of_the_monkey_is_the_application_id_of_the_release_build_without_a_suffix(self):
        gradle = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertEqual(PACKAGE, re.search(r'defaultConfig \{\s+applicationId = "([^"]+)"', gradle).group(1))
        release = re.search(r"release \{(.*?)\n        \}", gradle, re.S).group(1)
        self.assertNotIn("applicationIdSuffix", release)
        self.assertIn(f"monkey-app/app-release.apk {PACKAGE} ", emulator_step(self.jobs()[1])["with"]["script"])

    def test_the_monkey_runs_on_the_oldest_and_the_newest_version_that_the_downloads_use(self):
        matrix = self.jobs()[1]["strategy"]["matrix"]
        self.assertEqual([29, 36], matrix["api"])
        self.assertFalse(self.jobs()[1]["strategy"]["fail-fast"])

    def test_the_monkey_has_a_limit_of_its_own_below_the_limit_of_its_step_and_of_its_job(self):
        _, monkey = self.jobs()
        step = emulator_step(monkey)
        limit = int(re.search(r'scripts/limit\.sh (\d+) "The random touches"', step["with"]["script"]).group(1))
        self.assertLess(limit, step["timeout-minutes"] * 60)
        self.assertLess(step["timeout-minutes"], monkey["timeout-minutes"])

    def test_no_action_is_new_and_every_action_is_pinned_by_its_commit(self):
        known = {step["uses"].split("@")[0] for job in nightly()["jobs"].values() for step in job.get("steps", []) if "uses" in step and not step["uses"].startswith("./")}
        self.assertEqual({"actions/checkout", "actions/setup-java", "gradle/actions/setup-gradle", "actions/upload-artifact",
                          "actions/download-artifact"}, known)
        for line in NIGHTLY.read_text(encoding="utf-8").splitlines():
            if re.match(r"\s+- uses: ", line) and "uses: ./" not in line:
                self.assertRegex(line, r"uses: [\w./-]+@[0-9a-f]{40} # v\d+(\.\d+)*$", line)

    def test_the_result_goes_into_the_record_of_the_night_and_the_last_job_waits_for_it(self):
        _, monkey = self.jobs()
        record = next(step for step in monkey["steps"] if "record_tests.py" in step.get("run", ""))
        self.assertEqual("always()", record["if"])
        self.assertIn("monkey-results", record["run"])
        self.assertIn("--android", record["run"])
        keep = next(step for step in monkey["steps"] if step.get("with", {}).get("name", "").startswith("test-record-"))
        self.assertTrue(keep["with"]["name"].startswith("test-record-monkey-"))
        self.assertEqual(90, keep["with"]["retention-days"])
        self.assertLessEqual({"monkey", "long-play"}, set(nightly()["jobs"]["flaky-tests"]["needs"]))

    def test_the_logs_and_the_pictures_are_kept_also_when_the_monkey_fails(self):
        _, monkey = self.jobs()
        upload = next(step for step in monkey["steps"] if step.get("with", {}).get("name") == "monkey-${{ matrix.api }}-results")
        self.assertEqual("always()", upload["if"])
        self.assertIn("monkey-results/", upload["with"]["path"])
        self.assertIn("logcat/", upload["with"]["path"])

    def test_the_release_app_is_taken_with_the_permission_to_read_the_artifacts_of_the_run(self):
        _, monkey = self.jobs()
        self.assertEqual("read", monkey["permissions"]["actions"])
        self.assertIn("--name monkey-app", str(monkey["steps"]))


class MonkeyWithFakeTidalJobs(unittest.TestCase):
    """The second Monkey runs on the debug app with the test that holds the fake TIDAL, on the Android versions of the first one."""

    def job(self):
        return nightly()["jobs"]["monkey-fake-tidal"]

    def test_the_run_has_the_name_and_the_android_versions_that_the_night_shows(self):
        self.assertEqual("Random touches with the fake TIDAL, Android ${{ matrix.api }}", self.job()["name"])
        self.assertEqual(nightly()["jobs"]["monkey"]["strategy"], self.job()["strategy"])

    def test_the_monkey_touches_the_debug_app_of_the_build_of_the_night_beside_its_test_app(self):
        step = emulator_step(self.job())
        gradle = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        suffix = re.search(r'debug \{\s+applicationIdSuffix = "([^"]+)"', gradle).group(1)
        self.assertIn(f"scripts/monkey_run.sh app/build/outputs/apk/debug/app-debug.apk {PACKAGE}{suffix} ", step["with"]["script"])
        self.assertEqual("app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk", step["env"]["MONKEY_TEST_APK"])
        self.assertEqual(["start", "device-build"], self.job()["needs"])
        steps = str(self.job()["steps"])
        self.assertIn("./.github/actions/apps-for-device-tests", steps)
        self.assertNotIn("MONKEY_TEST_APK", str(nightly()["jobs"]["monkey"]))

    def test_the_run_names_the_pages_that_it_has_to_reach(self):
        self.assertGreaterEqual(int(emulator_step(self.job())["env"]["MONKEY_PAGES"]), 20)

    def test_the_emulator_is_switched_to_root_before_its_log_is_read(self):
        script = emulator_step(self.job())["with"]["script"]
        self.assertLess(script.index("adb root"), script.index("adb wait-for-device"))
        self.assertLess(script.index("adb wait-for-device"), script.index("adb logcat"))

    def test_the_emulator_says_itself_whether_it_is_root_and_the_answer_of_the_switch_does_not_count(self):
        # The switch restarts the connection. Its answer was lost in 2 of 143 switches on Android 10, and adb was root after each of them.
        lines = [line.split('" ', 1)[1] for line in emulator_step(self.job())["with"]["script"].splitlines() if "root" in line]
        self.assertEqual(["adb root", "adb wait-for-device", "adb shell 'test \"$(id -u)\" = 0'"], lines)
        script = emulator_step(self.job())["with"]["script"]
        self.assertIn('scripts/limit.sh -i 30 "The switch to root" adb root', script)
        self.assertLess(script.index("id -u"), script.index("touch build-log/emulator-ready"))

    def test_the_run_has_the_limits_of_the_first_one_and_more_time_for_its_start(self):
        def limit(job: dict) -> int:
            return int(re.search(r'scripts/limit\.sh (\d+) "The random touches"', emulator_step(job)["with"]["script"]).group(1))
        self.assertEqual(limit(nightly()["jobs"]["monkey"]) + 300, limit(self.job()))
        self.assertLess(limit(self.job()), emulator_step(self.job())["timeout-minutes"] * 60)

    def test_the_result_goes_into_the_record_of_the_night_and_the_logs_are_kept(self):
        steps = self.job()["steps"]
        record = next(step for step in steps if "record_tests.py" in step.get("run", ""))
        self.assertEqual("always()", record["if"])
        self.assertEqual(self.job()["name"], record["env"]["JOB"])
        self.assertIn("monkey-results", record["run"])
        keep = next(step for step in steps if step.get("with", {}).get("name") == "test-record-monkey-fake-tidal-${{ matrix.api }}")
        self.assertEqual(90, keep["with"]["retention-days"])
        upload = next(step for step in steps if step.get("with", {}).get("name") == "monkey-fake-tidal-${{ matrix.api }}-results")
        self.assertEqual("always()", upload["if"])
        self.assertIn("logcat/", upload["with"]["path"])
        self.assertIn("monkey-fake-tidal", nightly()["jobs"]["flaky-tests"]["needs"])


class LongPlayJob(unittest.TestCase):
    """The long play run starts the device test of the same name for the minutes of the input, and it has the limits of the other device jobs."""

    def job(self):
        return nightly()["jobs"]["long-play"]

    def test_the_run_starts_the_test_class_with_the_minutes_of_the_input(self):
        script = emulator_step(self.job())["with"]["script"]
        self.assertIn("scripts/run_tests_with_adb.py class=io.github.yyan115.opentune.LongPlayTest longPlayMinutes=$LONG_PLAY_MINUTES ", script)
        self.assertEqual("${{ inputs.long_play_minutes || '45' }}", emulator_step(self.job())["env"]["LONG_PLAY_MINUTES"])
        source = (ROOT / "app/src/androidTest/kotlin/io/github/yyan115/opentune/LongPlayTest.kt").read_text(encoding="utf-8")
        self.assertIn("class LongPlayTest", source)
        # Without the argument the test is skipped, so the checks of a pull request leave it out.
        self.assertIn('getString("longPlayMinutes")', source)
        self.assertIn("assumeTrue", source)

    def test_the_test_has_ten_minutes_more_than_the_run_and_the_step_has_more_than_the_longest_run(self):
        step = emulator_step(self.job())
        self.assertIn("timeout_msec=$(( (LONG_PLAY_MINUTES + 10) * 60000 ))", step["with"]["script"])
        longest = int(re.search(r"at most (\d+)", nightly()[True]["workflow_dispatch"]["inputs"]["long_play_minutes"]["description"]).group(1))
        limit = int(re.search(r'scripts/limit\.sh (\d+) "The long play run"', step["with"]["script"]).group(1))
        self.assertGreaterEqual(limit, (longest + 20) * 60)
        self.assertLess(limit, step["timeout-minutes"] * 60)
        self.assertLess(step["timeout-minutes"], self.job()["timeout-minutes"])

    def test_the_run_uses_the_build_of_the_night_and_the_android_versions_of_the_download_queues(self):
        self.assertEqual(["start", "device-build"], self.job()["needs"])
        self.assertEqual(nightly()["jobs"]["large-queues"]["strategy"]["matrix"]["api"], self.job()["strategy"]["matrix"]["api"])
        self.assertIn("./.github/actions/apps-for-device-tests", str(self.job()["steps"]))

    def test_the_result_goes_into_the_record_and_the_report_is_kept(self):
        steps = self.job()["steps"]
        record = next(step for step in steps if "record_tests.py" in step.get("run", ""))
        self.assertEqual("always()", record["if"])
        self.assertIn("app/build/outputs/androidTest-results long-play-results", record["run"])
        upload = next(step for step in steps if step.get("with", {}).get("name") == "long-play-${{ matrix.api }}-results")
        self.assertIn("app/build/outputs/connected_android_test_additional_output/", upload["with"]["path"])
        keep = next(step for step in steps if step.get("with", {}).get("name") == "test-record-long-play-${{ matrix.api }}")
        self.assertEqual(90, keep["with"]["retention-days"])

    def test_the_run_is_held_to_the_budgets_of_its_version_before_its_result_is_recorded(self):
        steps = self.job()["steps"]
        judged = next(index for index, step in enumerate(steps) if "long_play_result.py" in step.get("run", ""))
        recorded = next(index for index, step in enumerate(steps) if "record_tests.py" in step.get("run", ""))
        self.assertLess(judged, recorded)
        self.assertEqual("always()", steps[judged]["if"])
        self.assertNotIn("continue-on-error", steps[judged])
        self.assertIn("--android ${{ matrix.api }} --junit long-play-results/result.xml", steps[judged]["run"])
        source = (ROOT / "app/src/androidTest/kotlin/io/github/yyan115/opentune/LongPlayTest.kt").read_text(encoding="utf-8")
        self.assertIn('"long-play.json"', source)
        self.assertIn("-name long-play.json", steps[judged]["run"])
        budgets = json.loads((ROOT / ".github" / "time-budgets.json").read_text(encoding="utf-8"))["long_play"]
        for name, versions in budgets.items():
            self.assertEqual({str(api) for api in self.job()["strategy"]["matrix"]["api"]}, set(versions), name)


class AppsOfTheImage(unittest.TestCase):
    """The apps of the image that no test uses and that hold up or come over a test. Maps and the app for mail did not answer the broadcast of the start for a minute,
    and every later broadcast waited behind it."""

    OFF = ("com.google.android.gms", "com.google.android.apps.messaging", "com.google.android.apps.maps", "com.google.android.gm")

    def test_every_job_that_prepares_an_emulator_switches_them_off(self):
        found = []
        for workflow in sorted((ROOT / ".github" / "workflows").glob("*.yml")):
            for name, job in yaml.safe_load(workflow.read_text(encoding="utf-8"))["jobs"].items():
                for step in job.get("steps", []):
                    script = step.get("with", {}).get("script", "")
                    if "scripts/prepare_emulator.sh" in script:
                        found.append(f"{workflow.name}: {name}")
                        for app in self.OFF:
                            self.assertIn(f"adb shell pm disable-user --user 0 {app}\n", script, found[-1])
        self.assertGreaterEqual(len(found), 8, found)

    def test_no_test_uses_maps_or_the_app_for_mail(self):
        names = re.compile(r"com\.google\.android\.(apps\.maps|gm)\b")
        sources = [path for folder in ("androidTest", "sharedTest") for path in (ROOT / "app" / "src" / folder).rglob("*.kt")]
        self.assertGreater(len(sources), 100)
        self.assertEqual([], [path.name for path in sources if names.search(path.read_text(encoding="utf-8"))])


class PopUps(unittest.TestCase):
    """An image without Google Play services holds apps that say so in a notification, at a time of their own. Such a notification can come up over the app that
    a job measures."""

    def test_every_job_that_switches_play_services_off_keeps_pop_ups_off(self):
        off = "adb shell pm disable-user --user 0 com.google.android.gms\n"
        pop_ups_off = "adb shell settings put global heads_up_notifications_enabled 0\n"
        found = []
        for workflow in sorted((ROOT / ".github" / "workflows").glob("*.yml")):
            for name, job in yaml.safe_load(workflow.read_text(encoding="utf-8"))["jobs"].items():
                for step in job.get("steps", []):
                    script = step.get("with", {}).get("script", "")
                    if off in script:
                        found.append(f"{workflow.name}: {name}")
                        self.assertIn(pop_ups_off, script, found[-1])
        self.assertGreaterEqual(len(found), 7, found)


if __name__ == "__main__":
    unittest.main()
