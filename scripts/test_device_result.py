import json
import os
import pathlib
import stat
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parent / "device_result.sh"

# Stands in for the GitHub command line tool. It answers with the job list of a file and applies the filter of the caller with jq, as the tool
# does. FAIL_FIRST makes that number of calls fail before one answers.
FAKE_GH = """#!/usr/bin/env bash
echo "$*" >> "$GH_CALLS"
count="$(grep -c . "$GH_CALLS")"
if [ "$count" -le "${FAIL_FIRST:-0}" ]; then echo "HTTP 502" >&2; exit 1; fi
filter=""
while [ "$#" -gt 0 ]; do
  if [ "$1" = "--jq" ]; then filter="$2"; shift; fi
  shift
done
jq -r "$filter" "$GH_JOBS"
"""


def job(name: str, conclusion: str | None = "success") -> dict:
    return {"name": name, "conclusion": conclusion}


def parts(api: str, conclusions: list[str | None], prefix: str = "") -> list[dict]:
    return [job(f"{prefix}Android {api} device tests, part {number} of {len(conclusions)}", conclusion)
            for number, conclusion in enumerate(conclusions, start=1)]


OTHER_JOBS = [job("Build and lint"), job("Release scripts"), job("Mutation tests"), job("Android 29 device tests", "failure")]


class DeviceResult(unittest.TestCase):
    def run_script(self, jobs: list[dict], api: str = "29", count: str = "3", fail_first: int = 0, **decision: str):
        with tempfile.TemporaryDirectory() as folder:
            folder = pathlib.Path(folder)
            gh = folder / "gh"
            gh.write_text(FAKE_GH, encoding="utf-8")
            gh.chmod(gh.stat().st_mode | stat.S_IEXEC)
            (folder / "jobs.json").write_text(json.dumps({"jobs": jobs}), encoding="utf-8")
            calls = folder / "calls.txt"
            calls.write_text("", encoding="utf-8")
            env = {**os.environ, "PATH": f"{folder}:{os.environ['PATH']}", "GH_JOBS": str(folder / "jobs.json"), "GH_CALLS": str(calls),
                   "FAIL_FIRST": str(fail_first), "DEVICE_RESULT_WAIT": "0", "GITHUB_REPOSITORY": "owner/app", "GITHUB_RUN_ID": "77",
                   "GITHUB_RUN_ATTEMPT": "2", **decision}
            done = subprocess.run(["bash", str(SCRIPT), api, count], env=env, capture_output=True, text=True, timeout=60)
            return done, calls.read_text(encoding="utf-8").splitlines()

    def test_every_part_passed(self):
        done, calls = self.run_script(OTHER_JOBS + parts("29", ["success"] * 3) + parts("33", ["failure"] * 3))
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertEqual(1, len(calls))
        # The job list of this attempt of this run is asked for.
        self.assertIn("repos/owner/app/actions/runs/77/attempts/2/jobs", calls[0])
        self.assertIn("part 3 of 3", done.stdout)

    def test_a_part_that_failed_fails_the_check(self):
        done, _ = self.run_script(parts("29", ["success", "failure", "success"]))
        self.assertEqual(1, done.returncode)
        self.assertIn("failure Android 29 device tests, part 2 of 3", done.stdout)

    def test_a_part_that_was_cancelled_or_skipped_fails_the_check(self):
        for conclusion in ("cancelled", "skipped", "timed_out"):
            done, _ = self.run_script(parts("29", ["success", "success", conclusion]))
            self.assertEqual(1, done.returncode, conclusion)

    def test_a_missing_part_fails_the_check(self):
        done, calls = self.run_script(parts("29", ["success", "success", "success"])[:2])
        self.assertEqual(1, done.returncode)
        self.assertIn("Expected 3 parts and found 2", done.stderr)
        self.assertEqual(5, len(calls))

    def test_a_part_without_a_result_fails_the_check(self):
        done, calls = self.run_script(parts("29", ["success", "success", None]))
        self.assertEqual(1, done.returncode)
        self.assertEqual(5, len(calls))

    def test_the_parts_of_another_version_do_not_count(self):
        # Android 3 is not Android 33 or Android 36, and the dot of 37.0 stands for a dot only.
        done, _ = self.run_script(parts("33", ["success"] * 3) + parts("36", ["success"] * 3), api="3")
        self.assertEqual(1, done.returncode)
        self.assertIn("found 0", done.stderr)
        done, _ = self.run_script(parts("37.0", ["success"] * 3) + parts("3700", ["failure"] * 3), api="37.0")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        done, _ = self.run_script(parts("37x0", ["success"] * 3), api="37.0")
        self.assertEqual(1, done.returncode)

    def test_the_parts_are_found_when_another_workflow_calls_the_checks(self):
        done, _ = self.run_script(parts("36", ["success"] * 3, prefix="check / "), api="36")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        done, _ = self.run_script(parts("36", ["success", "failure", "success"], prefix="check / "), api="36")
        self.assertEqual(1, done.returncode)

    def test_a_list_with_another_number_of_parts_fails_the_check(self):
        done, _ = self.run_script(parts("29", ["success"] * 2))
        self.assertEqual(1, done.returncode)

    def test_the_list_is_asked_for_again_when_github_does_not_answer(self):
        done, calls = self.run_script(parts("29", ["success"] * 3), fail_first=2)
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertEqual(3, len(calls))

    def test_no_answer_at_all_fails_the_check(self):
        done, calls = self.run_script(parts("29", ["success"] * 3), fail_first=9)
        self.assertEqual(1, done.returncode)
        self.assertEqual(5, len(calls))

    def test_parts_that_were_left_out_with_proof_pass_the_check(self):
        # GitHub lists one skipped job for all parts of all versions, with the name as the workflow writes it.
        left_out = [job("Android ${{ matrix.api }} device tests, part ${{ matrix.part }} of 3", "skipped")]
        done, calls = self.run_script(left_out, DEVICE_TESTS="skip", DEVICE_JOBS="skipped")
        self.assertEqual((0, []), (done.returncode, calls), done.stdout + done.stderr)
        self.assertIn("The device tests of Android 29 passed on the same inputs before", done.stdout)
        self.assertIn("'Decision on the device tests' shows the proof", done.stdout)

    def test_parts_that_did_not_run_without_the_proof_fail_the_check(self):
        # The answer is empty when the job of the decision failed, was stopped or did not run.
        for answer in ("", "run", "Skip", "true"):
            done, _ = self.run_script([], DEVICE_TESTS=answer, DEVICE_JOBS="skipped")
            self.assertEqual(1, done.returncode, repr(answer))

    def test_a_pull_request_below_the_top_of_a_stack_leaves_the_parts_to_the_full_run(self):
        left_out = [job("Android ${{ matrix.api }} device tests, part ${{ matrix.part }} of 3", "skipped")]
        done, calls = self.run_script(left_out, DEVICE_TESTS="run", DEVICE_JOBS="skipped", FULL_RUN="skip")
        self.assertEqual((0, []), (done.returncode, calls), done.stdout + done.stderr)
        self.assertIn("The check 'Full run' waits for that run", done.stdout)
        for answer in ("", "run", "Skip"):
            self.assertEqual(1, self.run_script(left_out, DEVICE_TESTS="run", DEVICE_JOBS="skipped", FULL_RUN=answer)[0].returncode, repr(answer))

    def test_the_parts_are_counted_when_they_started_although_the_answer_was_to_leave_them_out(self):
        for result in ("success", "failure", "cancelled", ""):
            for answers in ({"DEVICE_TESTS": "skip"}, {"FULL_RUN": "skip"}):
                done, _ = self.run_script(parts("29", ["success", "failure", "success"]), DEVICE_JOBS=result, **answers)
                self.assertEqual(1, done.returncode, f"{result!r} {answers}")
        done, _ = self.run_script(parts("29", ["success"] * 3), DEVICE_TESTS="skip", DEVICE_JOBS="success")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)

    def test_a_wrong_argument_stops_before_any_request(self):
        for api, count in (("29; rm", "3"), ("", "3"), ("29", "0"), ("29", "three")):
            done, calls = self.run_script(parts("29", ["success"] * 3), api=api, count=count)
            self.assertNotEqual(0, done.returncode, f"{api!r} {count!r}")
            self.assertEqual([], calls)


if __name__ == "__main__":
    unittest.main()
