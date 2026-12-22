import json
import pathlib
import re
import subprocess
import sys
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parent / "split_device_tests.py"
sys.path.insert(0, str(SCRIPT.parent))
import split_device_tests  # noqa: E402


def results(folder: pathlib.Path, job: str, cases: dict[str, float]) -> None:
    """Writes a result file of the form that the Android Gradle plugin writes, in the folder of a job as GitHub names it."""
    path = folder / job / "shard-results" / "0" / "androidTest-results" / "connected" / "debug"
    path.mkdir(parents=True, exist_ok=True)
    rows = "".join(f'<testcase name="{name.split("#")[1]}" classname="{name.split("#")[0]}" time="{seconds}"/>' for name, seconds in cases.items())
    (path / "TEST-emulator-5554 - 16-_app-.xml").write_text(f'<?xml version="1.0"?><testsuite name="x" tests="{len(cases)}">{rows}</testsuite>')


class SplitDeviceTests(unittest.TestCase):
    def run_script(self, folder: pathlib.Path, parts: str = "4"):
        return subprocess.run([sys.executable, str(SCRIPT), parts, str(folder), "Check run 1"], capture_output=True, text=True)

    def test_every_test_is_in_exactly_one_part(self):
        tests = {f"a.Class{n % 7}#test{n}": float(n % 13 + 1) for n in range(60)}
        chosen, _ = split_device_tests.split(tests, 4)
        self.assertEqual(set(chosen), set(tests))
        self.assertTrue(set(chosen.values()) <= {1, 2, 3, 4})

    def test_no_part_is_longer_than_the_mean_by_more_than_the_longest_test(self):
        tests = {f"a.C#t{n}": float((n * 37) % 71 + 1) for n in range(200)}
        _, totals = split_device_tests.split(tests, 4)
        self.assertLessEqual(max(totals) - sum(totals) / 4, max(tests.values()))

    def test_the_other_work_of_a_part_counts(self):
        tests = {f"a.C#t{n}": 1.0 for n in range(100)}
        for busy in (1, 3):
            chosen, totals = split_device_tests.split(tests, 4, {busy: 20.0})
            self.assertEqual(totals, [30.0] * 4)
            self.assertEqual(sum(part == busy for part in chosen.values()), 10)

    def test_the_other_work_is_in_the_part_that_runs_it_in_the_checks(self):
        check = (SCRIPT.parent.parent / ".github" / "workflows" / "check.yml").read_text(encoding="utf-8")
        runs = {int(part): script for part, script in re.findall(r'if \[ "\$\{\{ matrix\.part \}\}" = (\d+) \]; then .* (scripts/\S+\.sh); fi', check)}
        self.assertEqual({part: script for part, (script, _) in split_device_tests.OTHER_WORK.items()}, runs)

    def test_the_same_times_give_the_same_parts(self):
        tests = {f"a.C#t{n}": 5.0 for n in range(20)}
        self.assertEqual(split_device_tests.split(tests, 3), split_device_tests.split(dict(reversed(list(tests.items()))), 3))

    def test_each_version_is_read_from_the_name_of_its_job_folder(self):
        with tempfile.TemporaryDirectory() as name:
            folder = pathlib.Path(name)
            results(folder, "android-29-part-1-results", {"a.A#one": 10.0, "a.A#two": 1.0})
            results(folder, "android-37.0-part-3-results", {"a.A#one[Screen]": 4.0})
            done = self.run_script(folder)
            self.assertEqual(done.returncode, 0, done.stderr)
            written = json.loads(done.stdout)
            self.assertEqual(written["parts"], 4)
            self.assertEqual(written["source"], "Check run 1")
            self.assertEqual(sorted(written["versions"]), ["29", "37.0"])
            self.assertEqual(written["versions"]["37.0"], {"a.A#one[Screen]": 2})
            self.assertEqual(written["versions"]["29"]["a.A#one"], 2)
            self.assertEqual(written["versions"]["29"]["a.A#two"], 3)

    def test_a_test_of_two_runs_takes_the_mean_of_its_times(self):
        with tempfile.TemporaryDirectory() as name:
            folder = pathlib.Path(name)
            results(folder / "run1", "android-33-part-1-results", {"a.A#one": 2.0, "a.A#two": 4.0})
            results(folder / "run2", "android-33-part-3-results", {"a.A#one": 9.0})
            self.assertEqual(split_device_tests.read_times(folder), {"33": {"a.A#one": 5.5, "a.A#two": 4.0}})

    def test_files_outside_a_job_folder_are_left_out(self):
        with tempfile.TemporaryDirectory() as name:
            folder = pathlib.Path(name)
            results(folder, "build-results", {"a.A#one": 2.0})
            done = self.run_script(folder)
            self.assertEqual(done.returncode, 1)
            self.assertIn("No test results", done.stderr)

    def test_a_number_of_parts_below_one_is_refused(self):
        with tempfile.TemporaryDirectory() as name:
            self.assertEqual(self.run_script(pathlib.Path(name), "0").returncode, 2)

    def test_the_file_in_the_repository_names_every_version_of_the_checks(self):
        written = json.loads((SCRIPT.parent.parent / "app" / "src" / "androidTest" / "assets" / "device-test-parts.json").read_text())
        workflow = (SCRIPT.parent.parent / ".github" / "workflows" / "check.yml").read_text()
        parts = f"part: [{', '.join(str(n) for n in range(1, written['parts'] + 1))}]"
        self.assertTrue(parts in workflow, f"The device job of check.yml has no matrix entry '{parts}'")
        self.assertEqual(sorted(written["versions"]), ["29", "33", "36", "37.0"])


if __name__ == "__main__":
    unittest.main()
