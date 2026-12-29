import json
import os
import pathlib
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

import long_play_result as judge

FOLDER = pathlib.Path(__file__).resolve().parent
SCRIPT = FOLDER / "long_play_result.py"
# What the runs of the length of the night measured on the emulators of the CI: every run of 45 minutes, which are the runs 51055769791, 51079295214, 51103675073,
# 51117167343, 51140860986, 51189156115, 51214183598 and 51228498774 of the workflow Nightly. Ten on each version of Android were clean, and four had a planted leak. A run
# with a leak counts for the numbers that its leak does not change. A leak in the native heap was made of pictures, whose objects are in the Java heap, so it changes the Java heap too.
# The growth of the Java heap and of the process and the size of the files come from the runs 52380599071, 52380599382, 52380599713, 52393262786, 52393262989,
# 52393263424, 52404551405, 52404551488 and 52404552304, nine on each version of Android, of the test that keeps its readings off the Java heap, counts in the process
# what the app holds and writes the log of the library back. The growth of the process of the first three of these runs was computed from the memory maps that they
# saved, as the test computes it. The saved queue still held its songs when the runs counted the files.
CLEAN_RUNS = {
    "java_kb_per_minute": {"29": [9.43, 9.05, 8.55, 8.05, 8.72, 9.0, 8.75, 8.16, 8.94],
                           "36": [7.74, 8.53, 8.17, 8.46, 9.16, 8.0, 8.01, 9.0, 9.33]},
    "native_kb_per_minute": {"29": [-8.85, -1.61, 11.55, 14.52, -3.87, 17.33, 5.76, -11.66, 13.77, -1.85, 9.94, 26.71],
                             "36": [3.55, 3.5, 7.47, 3.72, 3.57, 3.51, 3.67, 3.51, 3.52, 3.73, 3.94, 3.52]},
    "process_kb_per_minute": {"29": [31.13, 34.31, 50.77, 45.0, 41.13, 42.51, 45.82, 35.26, 62.82],
                              "36": [12.28, 15.75, 13.66, 13.33, 17.87, 10.12, 13.35, 14.97, 16.0]},
    "threads_per_minute": {"29": [0] * 14,
                           "36": [0] * 14},
    "processor_seconds_per_minute": {"29": [0.58, 1.5, 1.38, 0.57, 1.23, 1.34, 1.24, 0.67, 1.12, 1.7, 0.77, 0.8, 1.09, 0.71],
                                     "36": [0.93, 0.95, 0.75, 0.95, 0.86, 0.93, 1.05, 1.06, 1.08, 0.9, 0.87, 0.97, 0.87, 0.91]},
    "kb_per_song": {"29": [1850.13] * 14,
                    "36": [1850.13] * 14},
    "cache_percent_of_data": {"29": [99.95] * 14,
                              "36": [99.95] * 14},
    "files_kb": {"29": [530.03, 530.68, 530.1, 530.72, 530.31, 530.16, 529.59, 529.98, 530.47],
                 "36": [522.28, 522.24, 521.68, 522.58, 522.26, 522.08, 521.84, 522.06, 521.47]},
}
BUDGETS = json.loads((FOLDER.parent / ".github" / "time-budgets.json").read_text(encoding="utf-8"))["long_play"]


def run(minutes: int = 45, every: int = 30, **series) -> dict:
    """The report of a clean run. A series is a function of the minute and gives the number at that minute."""
    shape = {"java": lambda minute: 18_000, "native": lambda minute: 24_000, "process": lambda minute: 60_000, "threads": lambda minute: 60,
             "processor": lambda minute: minute * 6_000, "parts": lambda minute: dict.fromkeys(judge.PARTS, 1_000), "swap": lambda minute: 200} | series
    times = [second / 60 for second in range(0, minutes * 60 + 1, every)]
    readings = [{"ms": round(minute * 60_000), "java_kb": shape["java"](minute), "native_kb": shape["native"](minute), "process_kb": shape["process"](minute),
                 "threads": shape["threads"](minute), "processor_ms": shape["processor"](minute), "parts_kb": shape["parts"](minute), "swap_share_kb": shape["swap"](minute)}
                for minute in times]
    served = {str(9_000_000 + song): 2_048_000 for song in range(minutes * 2 + 2)}
    return {"android": 29, "played": minutes * 2 - 1, "broken": [], "longest_silence_ms": 0, "served": served, "served_otherwise": 512,
            "files": {"cache": 2_048_000 * len(served), "databases": 102_400, "files": 51_200}, "readings": readings}


LIMITS = {"java_kb_per_minute": 40, "native_kb_per_minute": 50, "process_kb_per_minute": 200, "threads_per_minute": 0.5, "processor_seconds_per_minute": 8,
          "kb_per_song": 2_000, "cache_percent_of_data": 100, "files_kb": 150}


def failed(report: dict) -> list[str]:
    return [name for name, reason in judge.judge(judge.measure(report), LIMITS).items() if reason]


class Growth(unittest.TestCase):
    """The growth of the memory is the slope of the steady part of the run."""

    def test_a_steady_run_keeps_every_budget(self):
        self.assertEqual([], failed(run()))

    def test_each_series_has_a_budget_of_its_own_for_its_growth(self):
        self.assertEqual(["theJavaHeapStaysSteady"], failed(run(java=lambda minute: 18_000 + 41 * minute)))
        self.assertEqual([], failed(run(java=lambda minute: 18_000 + 40 * minute)))
        self.assertEqual(["theNativeHeapStaysSteady"], failed(run(native=lambda minute: 24_000 + 51 * minute)))
        self.assertEqual(["theMemoryOfTheProcessStaysSteady"], failed(run(process=lambda minute: 60_000 + 201 * minute)))

    def test_a_thread_for_every_song_breaks_the_budget_of_the_threads(self):
        self.assertEqual(["theNumberOfThreadsStaysSteady"], failed(run(threads=lambda minute: 60 + int(minute * 2))))
        # The threads that the app starts and ends again are no growth.
        self.assertEqual([], failed(run(threads=lambda minute: 60 + int(minute * 2) % 7)))

    def test_the_length_of_the_run_does_not_change_the_verdict(self):
        for minutes in (45, 70, 180):
            self.assertEqual([], failed(run(minutes, java=lambda minute: 18_000 + 39 * minute)), minutes)
            self.assertEqual(["theJavaHeapStaysSteady"], failed(run(minutes, java=lambda minute: 18_000 + 41 * minute)), minutes)

    def test_the_growth_of_the_first_fifth_is_the_warm_up(self):
        self.assertEqual([], failed(run(java=lambda minute: 9_000 + 1_000 * min(minute, 9))))
        self.assertEqual(["theJavaHeapStaysSteady"], failed(run(java=lambda minute: 9_000 + 1_000 * max(0, minute - 9))))

    def test_noise_and_single_readings_that_jump_do_not_change_the_slope(self):
        def noisy(minute):
            return 24_000 + 30 * minute + (400 if round(minute * 2) % 2 else -400) + (20_000 if minute in (12, 30.5, 45) else 0)
        self.assertAlmostEqual(30, judge.measure(run(native=noisy))["native_kb_per_minute"], delta=3)

    def test_a_process_that_grew_too_much_names_what_grew_the_most(self):
        def parts(minute):
            grown = {"code": 1_000 + round(10 * minute), "stack": 1_000 + round(300 * minute)}
            # The pages of the native heap and the pages of the system are no part of the number.
            others = {"native-heap": 1_000 + round(900 * minute), "system": 1_000 + round(900 * minute), "total-swap": 1_000 + round(900 * minute)}
            return dict.fromkeys(judge.PARTS, 1_000) | grown | others
        report = run(process=lambda minute: 60_000 + 310 * minute, parts=parts)
        reason = judge.name_the_part(judge.judge(judge.measure(report), LIMITS), report)["theMemoryOfTheProcessStaysSteady"]
        self.assertIn("310.00 kB a minute, and the budget is 200. What grew the most is the stacks, by 10,800 kB", reason)
        report = run(process=lambda minute: 60_000 + 310 * minute, native=lambda minute: 24_000 + 40 * minute, swap=lambda minute: 200 + round(260 * minute))
        reason = judge.name_the_part(judge.judge(judge.measure(report), LIMITS), report)["theMemoryOfTheProcessStaysSteady"]
        self.assertIn("What grew the most is the share of the process in the swapped out pages, by 9,360 kB", reason)
        clean = judge.judge(judge.measure(run()), LIMITS)
        self.assertEqual(clean, judge.name_the_part(clean, run()))

    def test_a_run_that_is_too_short_has_no_verdict(self):
        judge.measure(run(45))
        with self.assertRaisesRegex(judge.Unusable, "The steady part of the run has 24 minutes"):
            judge.measure(run(30))
        with self.assertRaisesRegex(judge.Unusable, "no reading"):
            judge.measure(run() | {"readings": []})


class Costs(unittest.TestCase):
    """The processor time, the data and the files."""

    def test_the_processor_time_is_counted_for_a_minute_of_the_steady_part(self):
        # The start of the app takes a minute of the processor and is no part of it.
        self.assertAlmostEqual(7.5, judge.measure(run(processor=lambda minute: 60_000 + 7_500 * minute))["processor_seconds_per_minute"])
        self.assertEqual(["theProcessorTimeStaysInItsBudget"], failed(run(processor=lambda minute: 8_100 * minute)))

    def test_one_song_that_is_loaded_twice_breaks_the_budget_of_a_song(self):
        report = run()
        report["served"]["9000040"] *= 2
        self.assertEqual(["theDataOfEverySongStaysInItsBudget"], failed(report))

    def test_a_cache_that_holds_more_than_the_songs_breaks_its_budget(self):
        report = run()
        self.assertEqual(100, judge.measure(report)["cache_percent_of_data"])
        report["files"]["cache"] += 2_048_000
        self.assertEqual(["theCacheHoldsEverySongOnce"], failed(report))

    def test_every_other_file_counts_together(self):
        report = run()
        report["files"]["no_backup"] = 1_024
        self.assertEqual(["theOtherFilesStaySmall"], failed(report))
        self.assertEqual(151, judge.measure(report)["files_kb"])

    def test_a_run_that_is_longer_than_the_one_of_the_night_may_keep_more_files_in_proportion(self):
        self.assertEqual(150, judge.measure(run(45))["files_kb"])
        self.assertEqual(75, judge.measure(run(90))["files_kb"])

    def test_a_run_without_songs_has_no_verdict(self):
        with self.assertRaisesRegex(judge.Unusable, "served no song"):
            judge.measure(run() | {"served": {}})


class Budgets(unittest.TestCase):
    """The budgets of the project."""

    def test_a_budget_is_the_highest_clean_run_and_the_distance_of_the_runs_in_two_digits(self):
        self.assertEqual(14, judge.limit_from([10, 12, 11]))
        self.assertEqual(38, judge.limit_from([-8.85, -1.61, 11.55, 14.52]))
        self.assertEqual(2.5, judge.limit_from([0.58, 1.5, 1.38]))
        self.assertEqual(1_900, judge.limit_from([1_850.13] * 3))
        self.assertEqual(100, judge.limit_from([99.95] * 3))
        self.assertEqual(0.1, judge.limit_from([0, 0, 0]))
        with self.assertRaises(judge.Unusable):
            judge.limit_from([10, 12])

    def test_no_budget_is_looser_than_the_clean_runs_give(self):
        self.assertEqual(set(judge.CHECKS), set(CLEAN_RUNS))
        for name, versions in CLEAN_RUNS.items():
            for android, values in versions.items():
                self.assertLessEqual(BUDGETS[name][android], judge.limit_from(values), f"{name} of Android {android}")

    def test_a_leak_of_200_kilobytes_a_minute_is_over_every_budget_of_the_memory(self):
        # The leak adds to the growth of a clean run, and it must show in the run that grew the least.
        for name in ("java_kb_per_minute", "native_kb_per_minute", "process_kb_per_minute"):
            for android, values in CLEAN_RUNS[name].items():
                self.assertGreater(min(values) + 200, BUDGETS[name][android], f"{name} of Android {android}")

    def test_every_number_has_a_budget_for_the_versions_of_the_night(self):
        for android in ("29", "36"):
            self.assertEqual(set(judge.CHECKS), set(judge.budgets_of({"long_play": BUDGETS}, android)))
        with self.assertRaisesRegex(judge.Unusable, "Android 30 has no budget for java_kb_per_minute"):
            judge.budgets_of({"long_play": BUDGETS}, "30")

    def test_every_budget_is_in_the_registry_of_limits_that_only_go_down(self):
        registry = json.loads((FOLDER.parent / ".github" / "limits.json").read_text(encoding="utf-8"))["limits"]
        listed = {entry["path"][1]: entry["direction"] for entry in registry if entry.get("path", [""])[0] == "long_play"}
        self.assertEqual({name: "down" for name in judge.CHECKS}, listed)


class Script(unittest.TestCase):
    """The script as the nightly run starts it."""

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = pathlib.Path(folder.name)
        (self.folder / "budgets.json").write_text(json.dumps({"long_play": {name: {"29": limit} for name, limit in LIMITS.items()}}))

    def start(self, report: dict | None, android: str = "29") -> subprocess.CompletedProcess:
        if report is not None:
            (self.folder / "long-play.json").write_text(json.dumps(report))
        environment = {key: value for key, value in os.environ.items() if key != "GITHUB_STEP_SUMMARY"} | {"GITHUB_STEP_SUMMARY": str(self.folder / "summary.md")}
        return subprocess.run([sys.executable, str(SCRIPT), str(self.folder / "long-play.json"), "--android", android, "--budgets", str(self.folder / "budgets.json"),
                               "--junit", str(self.folder / "results" / "result.xml")], capture_output=True, text=True, env=environment)

    def test_a_clean_run_passes_and_shows_every_number(self):
        done = self.start(run(processor=lambda minute: 6_000 * minute + (3_000 if minute >= 20 else 0)))
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        text = (self.folder / "summary.md").read_text()
        self.assertIn("| Processor time | 6.08 s for a minute of playback | 8 | passed |", text)
        self.assertIn("| 19 | 6.0 s | 18000 kB | 24000 kB | 60000 kB | 60 |", text)
        self.assertIn("| 20 | 9.0 s |", text)
        self.assertIn("| 45 | 6.0 s |", text)
        self.assertIn("| 1 to 92 | 2,048,000 |", text)
        self.assertIn("| databases | 100 kB |", text)
        self.assertIn("| graphics | 1,000 kB | 1,000 kB | 0.0 kB a minute |", text)
        self.assertIn("| allocated native heap | 24,000 kB | 24,000 kB | 0.0 kB a minute |", text)

    def test_a_song_that_took_more_has_a_row_of_its_own(self):
        report = run()
        report["served"]["9000010"] = 1
        self.start(report)
        text = (self.folder / "summary.md").read_text()
        self.assertIn("| 1 to 10 | 2,048,000 |\n| 11 | 1 |\n| 12 to 92 | 2,048,000 |", text)

    def test_a_leak_fails_the_script_and_is_a_failed_test_in_the_result_file(self):
        done = self.start(run(native=lambda minute: 24_000 + 205 * minute))
        self.assertEqual(1, done.returncode)
        self.assertIn("::error::Android 29: Growth of the native heap: 205.00 kB a minute, and the budget is 50.", done.stdout)
        cases = {case.get("name"): case.find("failure") for case in ET.parse(self.folder / "results" / "result.xml").getroot().iter("testcase")}
        self.assertEqual({check for check, _, _ in judge.CHECKS.values()}, set(cases))
        self.assertEqual(["theNativeHeapStaysSteady"], [name for name, failure in cases.items() if failure is not None])

    def test_a_missing_report_a_broken_run_and_a_version_without_a_budget_fail(self):
        for report, android, reason in ((None, "29", "wrote no report"), (run(3) | {"broken": ["Song 3 was left"]}, "29", "ended early, so its numbers are not judged: Song 3 was left"),
                                        (run(), "36", "Android 36 has no budget")):
            done = self.start(report, android)
            self.assertEqual(2, done.returncode, done.stdout)
            self.assertIn(reason, done.stdout)


if __name__ == "__main__":
    unittest.main()
