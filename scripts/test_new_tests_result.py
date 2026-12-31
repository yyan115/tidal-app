import pathlib
import subprocess
import sys
import unittest

SCRIPT = pathlib.Path(__file__).with_name("new_tests_result.py")


def result(listing: str, unit: str = "skipped", device: str = "skipped", unit_count: str = "0", device_count: str = "0", *place: str,
           once: str = "skipped", once_count: str = "0"):
    """The script with the results of the jobs and the counts. The single runs on the other versions have their own two."""
    arguments = [listing, unit, device, once, unit_count, device_count, once_count, *place]
    return subprocess.run([sys.executable, str(SCRIPT), *arguments], capture_output=True, text=True)


class NewTestsResult(unittest.TestCase):
    """The job that the ruleset waits for passes when every part that had to run passed, and it never passes blind."""

    def test_no_listed_test_passes_at_once_and_says_so(self):
        done = result("success", "skipped", "skipped", "0", "0")
        self.assertEqual(0, done.returncode)
        self.assertIn("No test was added or changed", done.stdout)

    def test_parts_that_passed_pass(self):
        done = result("success", "success", "success", "3", "5", once="success", once_count="8")
        self.assertEqual(0, done.returncode)
        self.assertIn("3 unit tests and 5 device tests ran many times", done.stdout)
        self.assertIn("once on each of the other Android versions", done.stdout)

    def test_only_one_kind_listed_passes_when_its_parts_passed_and_the_other_was_skipped(self):
        self.assertEqual(0, result("success", "skipped", "success", "0", "5", once="success", once_count="8").returncode)
        self.assertEqual(0, result("success", "success", "skipped", "2", "0").returncode)

    def test_a_part_that_failed_was_cancelled_or_was_skipped_fails_the_job(self):
        for outcome in ("failure", "cancelled", "skipped", "timed_out"):
            done = result("success", outcome, "success", "3", "5")
            self.assertEqual(1, done.returncode, outcome)
            self.assertIn(f"The runs of 3 unit tests ended with {outcome}", done.stdout)
            self.assertEqual(1, result("success", "success", outcome, "3", "5").returncode, outcome)

    def test_a_run_on_another_android_version_that_did_not_pass_fails_the_job(self):
        for outcome in ("failure", "cancelled", "skipped", "timed_out"):
            done = result("success", "skipped", "success", "0", "5", once=outcome, once_count="8")
            self.assertEqual(1, done.returncode, outcome)
            self.assertIn(f"The runs on the other Android versions, 8 jobs, ended with {outcome}", done.stdout)

    def test_a_run_by_hand_with_one_version_has_no_single_runs(self):
        done = result("success", "skipped", "success", "0", "5")
        self.assertEqual(0, done.returncode)
        self.assertNotIn("other Android versions", done.stdout)

    def test_each_part_that_failed_is_an_error_of_its_own(self):
        done = result("success", "failure", "cancelled", "3", "5", once="failure", once_count="8")
        self.assertEqual(["::error::The runs of 3 unit tests ended with failure, and every part has to pass.",
                          "::error::The runs of 5 device tests ended with cancelled, and every part has to pass.",
                          "::error::The runs on the other Android versions, 8 jobs, ended with failure, and every job has to pass."], done.stdout.splitlines())

    def test_a_list_that_failed_fails_the_job_and_its_counts_are_not_read(self):
        done = result("failure", "skipped", "skipped", "", "", once_count="")
        self.assertEqual(1, done.returncode)
        self.assertIn("could not be listed", done.stdout)

    def test_runs_that_were_left_to_the_top_of_the_stack_pass_and_say_so(self):
        done = result("success", "skipped", "skipped", "0", "0", "skip")
        self.assertEqual(0, done.returncode)
        self.assertIn("No test ran here. The new and changed tests of a pull request run at the top of its stack", done.stdout)
        # The place is read only when the job that found it ended well, and any other word changes nothing.
        self.assertEqual(1, result("failure", "skipped", "skipped", "0", "0", "skip").returncode)
        self.assertEqual(1, result("success", "failure", "skipped", "3", "0", "run").returncode)
        self.assertEqual(0, result("success", "skipped", "skipped", "0", "0", "").returncode)

    def test_a_count_that_is_no_number_fails_the_job(self):
        self.assertEqual(1, result("success", "skipped", "skipped", "", "0").returncode)
        self.assertEqual(1, result("success", "skipped", "skipped", "0", "x").returncode)
        self.assertEqual(1, result("success", "skipped", "skipped", "0", "0", once_count="").returncode)

    def test_a_wrong_number_of_arguments_is_refused(self):
        done = subprocess.run([sys.executable, str(SCRIPT), "success"], capture_output=True, text=True)
        self.assertEqual(2, done.returncode)


if __name__ == "__main__":
    unittest.main()
