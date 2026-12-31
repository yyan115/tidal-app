import json
import pathlib
import re
import sys
import unittest

import yaml

FOLDER = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(FOLDER))
import changed_tests  # noqa: E402
import check_job_times  # noqa: E402
import stack_run  # noqa: E402
import tests_by_version  # noqa: E402

ROOT = FOLDER.parent
WORKFLOW = ROOT / ".github" / "workflows" / "new-tests.yml"
REQUIRED = ROOT / ".github" / "required-checks.txt"


def workflow() -> dict:
    return yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))


class NewTestsWorkflow(unittest.TestCase):
    """The workflow that runs the tests of a pull request many times is wired to the scripts that list them and judge the result."""

    def test_the_list_gives_every_output_that_the_other_jobs_read_and_no_other(self):
        jobs = workflow()["jobs"]
        plan = changed_tests.plan(changed_tests.Found({"core": {}, "app": {}, "lint-rules": {}, "device": {}}, [], [], []), 0)
        written = {"new_tests", *changed_tests.outputs(plan)}
        self.assertEqual(written, set(jobs["list"]["outputs"]))
        # The step that lists the tests does not run below the top of a stack, and no part may start then. A list that ran and gave no number is a fault, and the empty
        # text has to reach the result.
        for kind in ("unit", "device", "once"):
            self.assertEqual(f"${{{{ steps.place.outputs.new_tests == 'skip' && '0' || steps.list.outputs.{kind}_count }}}}", jobs["list"]["outputs"][f"{kind}_count"])
        read = set(re.findall(r"needs\.list\.outputs\.(\w+)", WORKFLOW.read_text(encoding="utf-8")))
        self.assertEqual(set(), read - written)

    def test_a_part_job_runs_only_for_its_kind_and_takes_its_parts_from_the_list(self):
        jobs = workflow()["jobs"]
        for kind in ("unit", "device", "once"):
            self.assertEqual("list", jobs[kind]["needs"])
            self.assertEqual(f"needs.list.outputs.{kind}_count != '0'", jobs[kind]["if"])
        self.assertEqual({"part": "${{ fromJSON(needs.list.outputs.unit_parts) }}"}, jobs["unit"]["strategy"]["matrix"])
        for kind in ("device", "once"):
            self.assertEqual({"include": f"${{{{ fromJSON(needs.list.outputs.{kind}_jobs) }}}}"}, jobs[kind]["strategy"]["matrix"])
        self.assertEqual("needs.list.outputs.device_count != '0'", jobs["build"]["if"])

    def test_a_long_list_runs_some_parts_at_a_time(self):
        """A change of a helper that every test uses lists every test. Its parts are more than the account has runners, so they take turns."""
        jobs = workflow()["jobs"]
        self.assertEqual(changed_tests.PARTS_AT_A_TIME["unit"], jobs["unit"]["strategy"]["max-parallel"])
        for kind in ("device", "once"):
            self.assertEqual(f"${{{{ fromJSON(needs.list.outputs.{kind}_at_a_time) }}}}", jobs[kind]["strategy"]["max-parallel"])
        for key in ("unit", "device"):
            # The account runs 40 jobs at a time, and the short checks of the same pull request need runners too.
            self.assertLessEqual(changed_tests.PARTS_AT_A_TIME[key], 36)
            self.assertLessEqual(changed_tests.PARTS_AT_A_TIME[key], changed_tests.MAX_PARTS)
        for key in ("unit", "device", "once"):
            # One run shows every test that fails now and then.
            self.assertIs(False, jobs[key]["strategy"]["fail-fast"])
        # GitHub starts at most 256 jobs for one job of a workflow.
        self.assertLessEqual(changed_tests.MAX_PARTS, 256)

    def test_the_job_that_the_ruleset_waits_for_runs_always_and_waits_for_every_other_job(self):
        jobs = workflow()["jobs"]
        left, name = jobs["result"]["name"].split(" }}")
        self.assertEqual(stack_run.TESTS_CHECK, name)
        # Every run of a pull request has the name, except one whose list was left to the top of its stack.
        outside = "${{ github.event_name != 'pull_request' && 'Outside a pull request, ' || "
        self.assertEqual(outside + "needs.list.outputs.new_tests == 'skip' && 'Left to the top of the stack, ' || ''", left)
        self.assertEqual("always()", jobs["result"]["if"])
        self.assertEqual(sorted(key for key in jobs if key != "result"), sorted(jobs["result"]["needs"]))
        steps = jobs["result"]["steps"]
        judge = next(step for step in steps if "new_tests_result.py" in step.get("run", ""))
        self.assertEqual('python3 scripts/new_tests_result.py "$LIST" "$UNIT" "$DEVICE" "$ONCE" "$UNIT_COUNT" "$DEVICE_COUNT" "$ONCE_COUNT" "$NEW_TESTS"',
                         judge["run"])
        self.assertEqual({"LIST": "${{ needs.list.result }}", "UNIT": "${{ needs.unit.result }}", "DEVICE": "${{ needs.device.result }}",
                          "ONCE": "${{ needs.once.result }}",
                          **{key.upper(): f"${{{{ needs.list.outputs.{key} }}}}" for key in ("unit_count", "device_count", "once_count", "new_tests")}}, judge["env"])
        # The versions are named after the parts were judged, and only when they passed: a step without a condition of its own on the state does not run
        # after a failed one.
        named = next(step for step in steps if "tests_by_version.py judge" in step.get("run", ""))
        self.assertGreater(steps.index(named), steps.index(judge))
        self.assertEqual("needs.list.outputs.device_count != '0'", named["if"])
        self.assertIn("--pattern new-tests-plan --pattern 'new-tests-ran-*' --dir ran", named["run"])
        self.assertIn("tests_by_version.py judge ran", named["run"])
        # The times are checked also when the parts failed.
        times = [step for step in steps if "check_job_times.py" in step.get("run", "")]
        self.assertEqual(["always() && needs.list.outputs.new_tests != 'skip'"], [step["if"] for step in times])
        # The job looks for itself by its name.
        self.assertEqual(outside + "'' }}New tests, many runs", times[0]["env"]["TIMES_JOB"])
        self.assertEqual("actions: read", ", ".join(f"{key}: {value}" for key, value in jobs["result"]["permissions"].items() if key != "contents"))

    def test_every_job_has_a_time_budget_and_the_workflow_has_one_for_its_whole_run(self):
        budgets = json.loads((ROOT / ".github" / "time-budgets.json").read_text(encoding="utf-8"))
        for job in workflow()["jobs"].values():
            for left in ("", "Left to the top of the stack, ", "Outside a pull request, "):
                name = re.sub(r"\$\{\{[^}]*\}\}", "7", re.sub(r"\$\{\{ github\.event_name [^}]*\}\}", left, job["name"]))
                self.assertIsNotNone(check_job_times.budget_of(name, budgets), f"The job '{name}' has no time budget")
        self.assertIn(workflow()["name"], budgets["workflows"])
        # A device part waits for the build job as the parts of the checks do, and the budgets say which job that is.
        for pattern in ("New tests, many runs, Android * part * of *", "New tests, many runs, once on Android * part *"):
            self.assertEqual("New tests, build for device tests", budgets["waits_for"][pattern])
            self.assertEqual(workflow()["jobs"]["build"]["name"], budgets["waits_for"][pattern])
            self.assertIn(pattern, budgets["job_minutes"])

    def test_the_jobs_only_read_and_every_action_is_pinned_by_its_commit(self):
        text = WORKFLOW.read_text(encoding="utf-8")
        loaded = workflow()
        asked = dict(loaded.get("permissions") or {})
        for job in loaded["jobs"].values():
            asked.update(job.get("permissions") or {})
        self.assertEqual({"contents": "read", "actions": "read", "pull-requests": "read"}, asked)
        # The list reads the pull requests, and after a push to main also their runs. A question that is refused would run every test again.
        self.assertEqual({"contents": "read", "actions": "read", "pull-requests": "read"}, loaded["jobs"]["list"]["permissions"])
        for used in re.findall(r"uses: (\S+)", text):
            self.assertTrue(used.startswith("./") or re.fullmatch(r".+@[0-9a-f]{40}", used), used)

    def test_no_text_of_the_event_reaches_a_shell_line(self):
        for job in workflow()["jobs"].values():
            for step in job["steps"]:
                self.assertNotIn("${{", step.get("run", ""), step.get("name"))

    def test_the_device_parts_run_the_tests_of_their_part_on_one_shard_and_the_unit_parts_run_the_script(self):
        jobs = workflow()["jobs"]
        run = [step for step in jobs["device"]["steps"] if step.get("name", "").startswith("Run each new or changed device test")][0]
        self.assertEqual("${{ fromJSON(needs.list.outputs.device_tests)[format('{0}', matrix.part)] }}", run["env"]["REPEAT_TESTS"])
        self.assertEqual("${{ matrix.runs }}", run["env"]["REPEAT_RUNS"])
        self.assertIn("scripts/run_device_tests.sh ${{ matrix.api }} 1", run["with"]["script"])
        self.assertEqual("${{ matrix.api }}", run["with"]["api-level"])
        # Every row of the screen matrix and every test that a version of Android enables runs on each version.
        self.assertEqual("1", run["env"]["FULL_MATRIX"])
        # The screen of the job, on the device that can take the screens of the nightly run.
        self.assertEqual("${{ matrix.screen }}", run["env"]["SCREEN"])
        nightly = yaml.safe_load((ROOT / ".github" / "workflows" / "nightly.yml").read_text(encoding="utf-8"))["jobs"]["device"]["steps"]
        self.assertEqual([step["with"]["profile"] for step in nightly if "profile" in step.get("with", {})], [run["with"]["profile"]])
        unit = [step for step in jobs["unit"]["steps"] if "repeat_unit_tests.sh" in step.get("run", "")][0]
        self.assertEqual("${{ fromJSON(needs.list.outputs.unit_tests)[format('{0}', matrix.part)] }}", unit["env"]["TESTS"])
        self.assertEqual("${{ needs.list.outputs.unit_runs }}", unit["env"]["REPEAT_RUNS"])

    def test_the_single_runs_on_the_other_versions_take_the_steps_of_the_ten_runs(self):
        jobs = workflow()["jobs"]
        self.assertEqual(jobs["device"]["steps"], jobs["once"]["steps"])
        for key in ("runs-on", "timeout-minutes", "permissions", "needs"):
            self.assertEqual(jobs["device"][key], jobs["once"][key], key)
        # Each job uploads its files under a name of its own, although two versions can run the same part.
        for step in jobs["once"]["steps"]:
            if "upload-artifact" in step.get("uses", ""):
                self.assertIn("${{ matrix.api }}-${{ matrix.part }}", step["with"]["name"])
        # A test that did not run on a version is noted where it ran, and the plan goes to the job that reads the notes.
        noted = next(step for step in jobs["once"]["steps"] if "tests_by_version.py note" in step.get("run", ""))
        self.assertEqual("${{ matrix.api }}", noted["env"]["API"])
        self.assertEqual("steps.runs.outcome == 'success'", noted["if"])
        listed = [step for step in jobs["list"]["steps"] if "--plan new-tests-plan.json" in step.get("run", "")]
        self.assertEqual(["list"], [step["id"] for step in listed])
        handed = next(step for step in jobs["list"]["steps"] if step.get("with", {}).get("name") == "new-tests-plan")
        self.assertEqual("new-tests-plan.json", handed["with"]["path"])
        self.assertEqual(tests_by_version.PLAN, handed["with"]["path"])
        # The times of the plan are those of ten runs, so a single run is not compared with them.
        times = next(step for step in jobs["once"]["steps"] if "check_repeat_times.py" in step.get("run", ""))
        self.assertIn("matrix.runs != 1", times["if"])

    def test_the_pull_request_runs_the_list_with_its_base_and_its_number_and_a_run_by_hand_takes_a_base(self):
        loaded = workflow()
        self.assertIn("pull_request", loaded[True])
        self.assertEqual(["api", "base", "screen"], sorted(loaded[True]["workflow_dispatch"]["inputs"]))
        step = [step for step in loaded["jobs"]["list"]["steps"] if step.get("id") == "list"][0]
        self.assertEqual("${{ steps.place.outputs.base || github.event.pull_request.base.sha || github.event.before }}", step["env"]["BASE_SHA"])
        self.assertIn("${{ github.event.pull_request.number || github.run_number }}", step["env"]["NUMBER"])
        self.assertIn("scripts/changed_tests.py", step["run"])
        self.assertIn('"$GITHUB_SHA"', step["run"])

    def test_the_place_in_the_stack_is_decided_by_the_script_of_main_and_a_run_without_an_answer_lists_its_tests(self):
        own, main, place, listing = workflow()["jobs"]["list"]["steps"][:4]
        self.assertNotIn("ref", own["with"])
        self.assertEqual({"persist-credentials": False, "ref": "main", "path": "code-of-main", "sparse-checkout": "scripts"}, main["with"])
        for step in (main, place):
            self.assertEqual("github.event_name != 'workflow_dispatch'", step["if"])
        self.assertEqual({"GH_TOKEN": "${{ github.token }}", "NUMBER": "${{ github.event.pull_request.number }}", "HEAD_SHA": "${{ github.event.pull_request.head.sha }}"}, place["env"])
        # A script that does not know the question, as before this one was on main, fails, and the outputs stay empty.
        self.assertIn('  python3 code-of-main/scripts/stack_run.py tests "$NUMBER" "$HEAD_SHA"\nelse\n', place["run"])
        self.assertIn("\nfi || echo ", place["run"])
        self.assertEqual("steps.place.outputs.new_tests != 'skip'", listing["if"])
        # Stack results reads the commit from the name of the step.
        self.assertEqual(stack_run.TESTS_STEP + "${{ steps.place.outputs.base || github.event.pull_request.base.sha || github.event.before || inputs.base }}", listing["name"])
        self.assertEqual(stack_run.TESTS_LIST, workflow()["jobs"]["list"]["name"])

    def test_every_push_to_main_asks_for_the_tests_that_no_run_had_in_their_last_form(self):
        loaded = workflow()
        self.assertEqual({"branches": ["main"]}, loaded[True]["push"])
        # A push that comes after it does not run these tests, so it must not end the run.
        self.assertEqual("new-tests-${{ github.event.pull_request.number || github.event_name == 'push' && github.sha || github.ref }}", loaded["concurrency"]["group"])
        place = next(step for step in loaded["jobs"]["list"]["steps"] if step.get("id") == "place")
        self.assertTrue(place["run"].startswith('if [ -n "$NUMBER" ]; then\n'))
        self.assertIn('\nelse\n  python3 code-of-main/scripts/stack_run.py merged "$GITHUB_SHA"\nfi', place["run"])

    def test_the_job_that_the_ruleset_waits_for_is_a_required_check(self):
        self.assertIn("New tests, many runs", REQUIRED.read_text(encoding="utf-8").splitlines())


if __name__ == "__main__":
    unittest.main()
