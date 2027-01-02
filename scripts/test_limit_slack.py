import json
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

import yaml

FOLDER = pathlib.Path(__file__).resolve().parent
ROOT = FOLDER.parent
sys.path.insert(0, str(FOLDER))
import limit_slack  # noqa: E402

LINES = "\\n  LongMethod:\\n(?:    .*\\n)*?    threshold: (\\d+)"
REGISTRY = {"limits": [
    {"name": "Whole check", "file": ".github/time-budgets.json", "path": ["check_minutes"], "direction": "down"},
    {"name": "Job", "file": ".github/time-budgets.json", "path": ["job_minutes", "*"], "direction": "down", "subject": "job"},
    {"name": "Device test", "file": ".github/time-budgets.json", "path": ["test_seconds"], "direction": "down"},
    {"name": "Own budget", "file": ".github/time-budgets.json", "path": ["tests", "*", "seconds"], "direction": "down", "subject": "test"},
    {"name": "Score", "file": "core/build.gradle.kts", "pattern": "\"--mutationThreshold\" to \"(\\d+)\"", "direction": "up"},
    {"name": "Coverage of core", "file": "core/build.gradle.kts", "pattern": "minBound\\((\\d+), CoverageUnit\\.LINE", "direction": "up"},
    {"name": "Coverage of app", "file": "app/build.gradle.kts", "pattern": "minBound\\((\\d+), CoverageUnit\\.LINE", "direction": "up"},
    {"name": "Lines", "file": "config/detekt/main.yml", "pattern": LINES, "direction": "down"},
    {"name": "Functions in a file", "file": "config/detekt/main.yml", "pattern": "\\n  TooManyFunctions:\\n(?:    .*\\n)*?    thresholdInFiles: (\\d+)", "direction": "down"},
    {"name": "Functions in a class", "file": "config/detekt/main.yml", "pattern": "\\n  TooManyFunctions:\\n(?:    .*\\n)*?    thresholdInClasses: (\\d+)",
     "direction": "down"},
    {"name": "Parameters of a function", "file": "config/detekt/main.yml", "pattern": "\\n  LongParameterList:\\n(?:    .*\\n)*?    functionThreshold: (\\d+)",
     "direction": "down"},
    {"name": "Parameters of a constructor", "file": "config/detekt/main.yml",
     "pattern": "\\n  LongParameterList:\\n(?:    .*\\n)*?    constructorThreshold: (\\d+)", "direction": "down"},
    {"name": "Returns", "file": "config/detekt/main.yml", "pattern": "\\n  ReturnCount:\\n(?:    .*\\n)*?    max: (\\d+)", "direction": "down"},
    {"name": "Throws", "file": "config/detekt/main.yml", "pattern": "\\n  ThrowsCount:\\n(?:    .*\\n)*?    max: (\\d+)", "direction": "down"},
    {"name": "Gaps", "file": "gaps.md", "pattern": "^Gaps: (\\d+)$", "direction": "down"},
]}
NIGHT = [
    {"name": "Whole night", "file": ".github/time-budgets.json", "path": ["nightly", "check_minutes"], "direction": "down"},
    {"name": "Jobs of the night together", "file": ".github/time-budgets.json", "path": ["nightly", "machine_minutes"], "direction": "down"},
    {"name": "Job of the night", "file": ".github/time-budgets.json", "path": ["nightly", "job_minutes", "*"], "direction": "down", "subject": "job"},
]
BUDGETS = {"check_minutes": 10, "job_minutes": {"Build and lint": 9, "Android * device tests, part * of 2": 10, "Build for device tests": 5},
           "waits_for": {"Android * device tests, part * of 2": "Build for device tests"}, "test_seconds": 40, "tests": {}}
CONFIGURATION = """complexity:
  active: true
  LongMethod:
    active: true
    threshold: 157
  LongParameterList:
    active: true
    functionThreshold: 11
    constructorThreshold: 40
  TooManyFunctions:
    active: true
    thresholdInFiles: 35
    thresholdInClasses: 124
style:
  active: true
  ReturnCount:
    active: true
    max: 6
  ThrowsCount:
    active: true
    max: 9
"""
# The reports of detekt 1.23.8, cut to a few findings.
TEXT = """LongMethod - 120/1 - [connect] at /r/app/A.kt:9:5 - Signature=A.kt$A$fun connect()
LongMethod - 30/1 - [short] at /r/app/A.kt:90:5 - Signature=A.kt$A$fun short()
LongParameterList - 9/1 - [trackList] at /r/app/A.kt:20:13 - Signature=A.kt$fun trackList()
LongParameterList - 39/1 - [State] at /r/app/A.kt:30:16 - Signature=A.kt$State$(a: Int)
TooManyFunctions - 34/1 - [A.kt] at /r/app/A.kt:1:1 - Signature=A.kt$app.A.kt
TooManyFunctions - 123/1 - [A] at /r/app/A.kt:5:7 - Signature=A.kt$A
ReturnCount - [read] at /r/app/A.kt:40:9 - Signature=A.kt$A$fun read()
"""
MESSAGES = [
    (9, 5, "The function connect is too long (120). The maximum length is 1.", "LongMethod"),
    (90, 5, "The function short is too long (30). The maximum length is 1.", "LongMethod"),
    (20, 13, "The function trackList(a: Int) has too many parameters. The current threshold is set to 1.", "LongParameterList"),
    (30, 16, "The constructor(a: Int) has too many parameters. The current threshold is set to 1.", "LongParameterList"),
    (1, 1, "File '/r/app/A.kt' with '34' functions detected. Defined threshold inside files is set to '1'", "TooManyFunctions"),
    (5, 7, "Class 'A' with '123' functions detected. Defined threshold inside classes is set to '1'", "TooManyFunctions"),
    (40, 9, "Function read has 6 return statements which exceeds the limit of 5.", "ReturnCount"),
]
COVERAGE = '<report name="x"><package name="p"><counter type="LINE" missed="9" covered="1"/></package><counter type="LINE" missed="{}" covered="{}"/></report>'


def changes(noticed: int, others: int) -> str:
    return "<mutations>" + "<mutation detected='true' status='KILLED'/>" * noticed + "<mutation detected='false' status='SURVIVED'/>" * others + "</mutations>"


def job(name: str, minutes: float, number: int, conclusion: str = "success") -> dict:
    end = round(minutes * 60)
    return {"id": number, "name": name, "status": "completed", "conclusion": conclusion, "created_at": "2026-12-20T10:00:00Z", "started_at": "2026-12-20T10:00:00Z",
            "completed_at": f"2026-12-20T10:{end // 60:02d}:{end % 60:02d}Z", "steps": []}


class Slack(unittest.TestCase):
    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        self.root = self.folder / "repository"
        self.answers = self.folder / "answers"
        self.answers.mkdir()
        (self.root / "scripts").mkdir(parents=True)
        for script in ("limit_slack.py", "check_job_times.py", "check_limits.py", "ask_again.py"):
            shutil.copy(FOLDER / script, self.root / "scripts" / script)
        self.write(".github/limits.json", json.dumps(REGISTRY))
        self.write(".github/time-budgets.json", json.dumps(BUDGETS, indent=1) + "\n")
        self.write("core/build.gradle.kts", '"--mutationThreshold" to "71"\nminBound(95, CoverageUnit.LINE)\n')
        self.write("app/build.gradle.kts", "minBound(10, CoverageUnit.LINE)\n")
        self.write("config/detekt/main.yml", CONFIGURATION)
        self.write("gaps.md", "Gaps: 5\n")

    def write(self, name: str, text: str) -> pathlib.Path:
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")
        return path

    def values(self) -> dict[str, float]:
        return {limit_slack.check_limits.label(entry, keys): value for entry, keys, value in limit_slack.limits(self.root)}

    def run_script(self, *arguments: str):
        """Runs the script with a gh that answers from files: the last part of an address that names a file is the answer."""
        tool = self.folder / "gh"
        tool.write_text(f'''#!/bin/sh
for word in "$@"; do case "$word" in repos/*) address="$word" ;; esac; done
echo "$address" >> "{self.folder}/asked"
file="{self.answers}/$(echo "$address" | sed 's#repos/o/r/##; s#[?].*event=\\([a-z_]*\\).*#-\\1#; s#[?].*##; s#/#_#g')"
if [ -f "$file" ]; then cat "$file"; else echo "gh: Not Found (HTTP 404)" >&2; exit 1; fi
''')
        tool.chmod(0o755)
        summary = self.folder / "summary.md"
        done = subprocess.run([sys.executable, str(self.root / "scripts" / "limit_slack.py"), *arguments], capture_output=True, text=True,
                              env={"PATH": f"{self.folder}:/usr/bin:/bin", "GITHUB_REPOSITORY": "o/r", "GITHUB_RUN_ID": "1", "GITHUB_RUN_ATTEMPT": "1",
                                   "GITHUB_STEP_SUMMARY": str(summary)})
        return done, summary.read_text(encoding="utf-8") if summary.exists() else ""

    def jobs(self, run: int, jobs: list[dict]) -> None:
        (self.answers / f"actions_runs_{run}_attempts_1_jobs").write_text("\n".join(json.dumps(item) for item in jobs))

    def log(self, number: int, *lines: str) -> None:
        (self.answers / f"actions_jobs_{number}_logs").write_text("".join(f"2026-12-20T10:00:00.1234567Z {line}\n" for line in lines))

    def row(self, text: str, limit: str) -> list[str]:
        found = [line for line in text.splitlines() if line.startswith(f"| {limit} |")]
        self.assertEqual(1, len(found), text)
        return [cell.strip() for cell in found[0].strip("|").split("|")][1:]

    # What the jobs measure

    def test_the_score_is_the_percent_that_pit_prints(self):
        for noticed, others, percent in ((1391, 491, 74), (147, 53, 74), (146, 54, 73), (3, 0, 100), (999, 1, 99)):
            path = self.write("mutations.xml", changes(noticed, others))
            self.assertEqual({"Score": percent}, limit_slack.measure(self.root, "mutation", [path]))

    def test_the_coverage_is_the_line_counter_of_the_whole_report(self):
        core, app = self.write("core.xml", COVERAGE.format(95, 2129)), self.write("app.xml", COVERAGE.format(13634, 1861))
        found = limit_slack.measure(self.root, "coverage", [core, app])
        self.assertEqual({"Coverage of core": 95.73, "Coverage of app": 12.01}, {name: round(value, 2) for name, value in found.items()})

    def detekt(self, text: str = TEXT) -> dict[str, float]:
        errors = "".join(f'<error line="{line}" column="{column}" severity="warning" message="{message.replace(chr(39), "&apos;")}" source="detekt.{rule}" />'
                         for line, column, message, rule in MESSAGES)
        self.write("measured/Main.txt", text)
        self.write("measured/Main.xml", f'<?xml version="1.0" encoding="utf-8"?><checkstyle version="4.3"><file name="/r/app/A.kt">{errors}</file></checkstyle>')
        return limit_slack.measure(self.root, "detekt", [self.root / "measured"])

    def test_the_largest_value_of_each_rule_is_read_from_the_reports_of_detekt(self):
        self.assertEqual({"Lines": 120, "Functions in a file": 34, "Functions in a class": 123, "Parameters of a function": 9, "Parameters of a constructor": 39,
                          "Returns": 6, "Throws": 8}, self.detekt())

    def test_a_rule_that_finds_nothing_has_no_value(self):
        self.assertEqual(0, self.detekt("")["Lines"])

    # The values that are proposed

    def test_the_proposal_is_the_tightest_value_that_holds(self):
        entries = {entry["name"]: entry for entry in REGISTRY["limits"]}
        for name, value, measured, wanted in (
            ("Lines", 157, 120, 121), ("Lines", 157, 156, None), ("Lines", 157, 160, None), ("Returns", 6, 5, 5), ("Returns", 6, 6, None),
            ("Score", 71, 74, 74), ("Score", 74, 74, None), ("Score", 74, 73, None), ("Coverage of app", 10, 12.01, 12), ("Coverage of app", 12, 12.99, None),
            ("Job", 9, 5.83, 7), ("Job", 9, 5, 6), ("Job", 9, 7.6, None), ("Job", 2, 0.1, 1), ("Device test", 40, 33.4, None), ("Device test", 40, 32.4, 39),
        ):
            self.assertEqual(wanted, limit_slack.proposal(entries[name], value, measured), (name, value, measured))

    # The report of a run

    def test_the_report_lists_every_limit_and_puts_those_with_slack_first(self):
        self.jobs(1, [job("Mutation tests", 7, 11), job("Unit tests, part 4 of 4", 4, 12), job("Build and lint", 4, 13), job("Android 36 device tests, part 1 of 2", 6, 14)])
        self.log(11, "Run python3 scripts/limit_slack.py measure mutation x", 'Measured limit: {"name": "Score", "value": 74}')
        self.log(12, 'Measured limit: {"name": "Coverage of core", "value": 95.73}', 'Measured limit: {"name": "Coverage of app", "value": 12.01}', "Measured limit: broken")
        self.log(13, 'Measured limit: {"name": "Lines", "value": 156}', 'Measured limit: {"name": "Throws", "value": 8}')
        done, summary = self.run_script("report")
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertIn("### Slack of the limits\n\n1 of 16 limits can be tighter.", summary)
        loose, tight = summary.split("<details>")
        self.assertEqual(["9", "8", "8"], self.row(loose, "Throws"))
        # The score of the same code moves between runs, so one run gives no floor.
        self.assertEqual(["71", "74", ""], self.row(tight, "Score"))
        self.assertEqual(["10", "12.01", ""], self.row(tight, "Coverage of app"))
        self.assertEqual(["157", "156", ""], self.row(tight, "Lines"))
        self.assertEqual(["5", "counted, no slack", ""], self.row(tight, "Gaps"))
        self.assertEqual(["124", "not measured in this run", ""], self.row(tight, "Functions in a class"))
        # One run says nothing about the spread of a time, so a budget gets no tighter value from it.
        self.assertEqual(["9", "longest 4", ""], self.row(tight, "Job, Build and lint"))
        self.assertEqual(len(self.values()), len(re.findall(r"(?m)^\| (?!Limit|---)", summary)))
        # The log of a device job is not read here.
        self.assertNotIn("jobs/14/logs", (self.folder / "asked").read_text())

    def test_the_report_fails_nothing_when_github_does_not_answer(self):
        done, summary = self.run_script("report")
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertIn("16 limits without a tighter value", summary)
        self.jobs(1, [job("Mutation tests", 7, 11)])
        self.assertEqual(0, self.run_script("report")[0].returncode)

    # The proposal from many runs

    def many_runs(self, count: int, build: float = 5.8, scores: tuple[int, ...] = (74,)) -> None:
        """Runs on main and of pull requests, with the newest one first. The scores are those of the newest runs on main, and the last one repeats."""
        for event, first in (("push", 100), ("pull_request", 200)):
            runs = [{"id": first + number, "event": event, "conclusion": "success" if number else "cancelled"} for number in range(count + 1)]
            (self.answers / f"actions_workflows_check.yml_runs-{event}").write_text(json.dumps({"workflow_runs": runs}))
            for number in range(1, count + 1):
                self.jobs(first + number, [job("Build and lint", build if number == 1 else 4, 1000 + first + number), job("Mutation tests", 7, 3000 + first + number),
                                           job("Android 36 device tests, part 1 of 2", 6, 5000 + number), job("Time budgets", 0.2, 9000 + number),
                                           job("Android 36 device tests, part 2 of 2", 30, 6000 + number, conclusion="failure")])
                # A score of a pull request is no score of main.
                score = scores[min(number, len(scores)) - 1] if event == "push" else 60
                self.log(3000 + first + number, json.dumps({"name": "Score", "value": score}).join(("Measured limit: ", "")))
        for number, seconds in ((5001, 31.0), (5002, 32.4), (5003, 20.0), (5004, 39.9)):
            self.log(number, "| Test | Time | Budget |", "| --- | ---: | ---: |", f"| ATest#slow | {seconds} s | 40 s |", "| ATest#fast | 3.0 s | 40 s |")

    def test_the_budgets_follow_the_longest_time_of_many_runs(self):
        self.many_runs(12)
        done, _ = self.run_script("propose", "12")
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertEqual(["9", "median 4, 90th percentile 4, longest 5.8", "7"], self.row(done.stdout, "Job, Build and lint"))
        # A job that failed has no time, and the runs with it have no time of the whole check.
        self.assertEqual("8", self.row(done.stdout, "Job, Android * device tests, part * of 2")[-1])
        self.assertEqual("not measured in this run", self.row(done.stdout, "Whole check")[1])
        # The slowest test of the newest three runs on main, with too few parts for a tighter value.
        self.assertEqual(["40", "median 31, 90th percentile 32.4, longest 32.4", ""], self.row(done.stdout, "Device test"))
        self.assertEqual(9, self.values()["Job, Build and lint"], "Nothing is written without --write")

    def test_few_runs_give_no_proposal_for_a_time(self):
        self.many_runs(9)
        done, _ = self.run_script("propose", "9")
        self.assertEqual("", self.row(done.stdout, "Job, Build and lint")[-1])
        self.assertEqual(["71", "74, lowest of 9 runs 74", ""], self.row(done.stdout, "Score"))

    def test_a_floor_follows_the_lowest_share_of_the_newest_twenty_runs_on_main(self):
        # The same code reached 77 percent in one of these runs and 78 in the others. A floor of 78 would fail by chance.
        self.many_runs(21, scores=(78, 78, 77, *[78] * 17, 70))
        done, _ = self.run_script("propose", "21")
        self.assertEqual(["71", "78, lowest of 20 runs 77", "77"], self.row(done.stdout, "Score"))
        self.many_runs(20, scores=(78,))
        self.assertEqual("78", self.row(self.run_script("propose", "20")[0].stdout, "Score")[-1])
        self.many_runs(20, scores=(78, 70))
        self.assertEqual("", self.row(self.run_script("propose", "20")[0].stdout, "Score")[-1], "The floor is never loosened")

    def test_the_nights_give_their_own_times_and_a_job_that_failed_counts_there(self):
        self.write(".github/limits.json", json.dumps({"limits": REGISTRY["limits"] + NIGHT}))
        self.write(".github/time-budgets.json", json.dumps({**BUDGETS, "nightly": {"check_minutes": 114, "machine_minutes": 200, "job_minutes": {"Android *, *": 102}}}))
        self.many_runs(2)
        for nights, wanted in ((6, ["", "", ""]), (7, ["59", "97", "59"])):
            runs = [{"id": 300 + number, "event": "schedule", "conclusion": "failure"} for number in range(nights)]
            (self.answers / "actions_workflows_nightly.yml_runs").write_text(json.dumps({"workflow_runs": runs}))
            for number in range(nights):
                self.jobs(300 + number, [job("Android 36, phone", 48.5 if number == 3 else 40, 1, conclusion="failure"), job("Android 29, phone", 32, 2),
                                         job("Time budgets of the night", 1, 3)])
            done, _ = self.run_script("propose", "2")
            self.assertEqual(0, done.returncode, done.stderr)
            self.assertEqual(wanted, [self.row(done.stdout, name)[-1] for name in ("Job of the night, Android *, *", "Jobs of the night together", "Whole night")])

    def test_the_tighter_values_are_written_and_the_check_of_the_limits_takes_them(self):
        def git(*arguments: str) -> str:
            identity = ["-c", "user.name=Test", "-c", "user.email=test@example.org", "-c", "init.defaultBranch=main", "-c", "core.excludesFile=/dev/null"]
            return subprocess.run(["git", *identity, *arguments], cwd=self.root, check=True, capture_output=True, text=True).stdout.strip()
        git("init", "-q")
        git("add", "-A")
        git("commit", "-q", "-m", "before")
        before, values = git("rev-parse", "HEAD"), self.values()
        self.many_runs(20)
        done, _ = self.run_script("propose", "20", "--write")
        self.assertIn("Changed: .github/time-budgets.json, core/build.gradle.kts", done.stdout)
        self.assertEqual({"Job, Build and lint": 7, "Job, Android * device tests, part * of 2": 8, "Score": 74},
                         {name: value for name, value in self.values().items() if value != values[name]})
        # Only the numbers changed.
        changed = [line for line in git("diff", "-U0").splitlines() if re.match(r"[-+][^-+]", line)]
        self.assertEqual(6, len(changed), changed)
        git("commit", "-q", "-a", "-m", "after")
        checked = subprocess.run([sys.executable, "scripts/check_limits.py", before, "HEAD"], cwd=self.root, capture_output=True, text=True)
        self.assertEqual(0, checked.returncode, checked.stdout + checked.stderr)
        self.assertIn("Score went up from 71 to 74.", checked.stdout)

    def test_the_finished_runs_come_from_as_many_pages_as_they_need(self):
        # Every fourth run was cancelled.
        runs = [{"id": number, "conclusion": "cancelled" if number % 4 == 3 else "success"} for number in range(250)]
        asked: list[str] = []

        def ask(address: str, missing: int = 0) -> str | None:
            asked.append(address)
            size, page = (int(re.search(rf"[?&]{name}=(\d+)", address).group(1)) for name in ("per_page", "page"))
            return None if page == missing else json.dumps({"workflow_runs": runs[(page - 1) * size:page * size]})
        for count, found, pages in ((20, 20, 1), (75, 75, 1), (76, 76, 2), (180, 180, 3), (300, 188, 3)):
            asked.clear()
            with mock.patch.object(limit_slack, "ask", ask):
                listed = limit_slack.finished("o/r", "check.yml", "event=pull_request", count)
            self.assertEqual([run for run in runs if run["conclusion"] == "success"][:found], listed)
            self.assertEqual(pages, len(asked), count)
        # A page without an answer leaves no part of the runs, and the caller asks again.
        with mock.patch.object(limit_slack, "ask", lambda address: ask(address, missing=2)):
            self.assertEqual([], limit_slack.finished("o/r", "check.yml", "event=pull_request", 180))

    def test_the_usage_is_printed_for_other_words(self):
        for arguments in ([], ["measure"], ["measure", "size", "x"], ["report", "5"], ["report", "--write"], ["propose", "0"], ["propose", "x"], ["propose", "1", "2"]):
            self.assertEqual(2, self.run_script(*arguments)[0].returncode, arguments)


class Wiring(unittest.TestCase):
    """The jobs of the checks measure the values, and the job Time budgets reports them."""

    def setUp(self):
        self.jobs = yaml.safe_load((ROOT / ".github" / "workflows" / "check.yml").read_text(encoding="utf-8"))["jobs"]

    def runs_of(self, name: str) -> list[str]:
        """The commands of the job with this name, or of the part of a job in parts that has it."""
        return [step["run"] for job in self.jobs.values() for part in job.get("strategy", {}).get("matrix", {}).get("part", [None])
                if job["name"].replace("${{ matrix.part }}", str(part)) == name
                for step in job["steps"] if "run" in step and (part is None or step.get("if") in (None, f"matrix.part == {part}"))]

    def test_each_job_measures_after_its_work(self):
        for name, work, measure in (
            (limit_slack.MUTATION, ":core:pitest", "measure mutation core/build/reports/pitest/mutations.xml"),
            (limit_slack.UNIT, ":app:koverXmlReportDebug", "measure coverage core/build/reports/kover/report.xml app/build/reports/kover/reportDebug.xml"),
            (limit_slack.BUILD, " detektMeasure ", "measure detekt build/detekt-measure"),
        ):
            runs = self.runs_of(name)
            at = [index for index, run in enumerate(runs) if run.strip() == f"python3 scripts/limit_slack.py {measure}"]
            self.assertEqual(1, len(at), name)
            self.assertTrue(any(work in run for run in runs[:at[0]]), name)

    def test_the_job_of_the_budgets_reports_after_the_budgets_were_checked(self):
        steps = [step for step in self.jobs["budgets"]["steps"] if "run" in step]
        self.assertEqual(["python3 scripts/check_job_times.py", "python3 scripts/limit_slack.py report"], [step["run"] for step in steps][:2])
        self.assertEqual("always()", steps[1]["if"])

    def test_the_job_of_the_night_that_reads_the_last_runs_reports_from_them(self):
        steps = yaml.safe_load((ROOT / ".github" / "workflows" / "nightly.yml").read_text(encoding="utf-8"))["jobs"]["last-times"]["steps"]
        self.assertEqual([("python3 scripts/limit_slack.py propose", "always()")], [(step["run"], step["if"]) for step in steps if "limit_slack" in step.get("run", "")])

    def test_the_wait_of_a_job_for_the_end_of_several_jobs_is_no_time_of_that_job(self):
        budgets = {"job_minutes": {"Unit tests, part * of 4": 7}, "waits_for": {"Unit tests, part * of 4": "Unit tests, part [123] of 4"}}
        jobs = [job(f"Unit tests, part {part} of 4", 6, part) for part in (1, 2, 3)] + [job("Unit tests, part 4 of 4", 8, 4)]
        read = []

        def log(repository: str, one: dict) -> str:
            read.append(one["id"])
            return "Moment of the job: coverage_asked 2026-12-20T10:03:00Z\nMoment of the job: coverage_came 2026-12-20T10:06:30Z\n"

        with mock.patch.object(limit_slack.check_job_times, "log_of", log):
            found, _ = limit_slack.times("o/r", jobs, budgets, by_job=True)
        self.assertEqual([4.5], found["Unit tests, part 4 of 4"])
        self.assertEqual([6.0], found["Unit tests, part 1 of 4"])
        # The log of each job would be too much for GitHub, and the other parts wait for nobody.
        self.assertEqual([4], read)

    def test_every_limit_of_detekt_names_a_rule_and_a_setting_that_the_script_reads(self):
        for entry, _, _ in limit_slack.limits(ROOT):
            if entry["file"].startswith("config/detekt/"):
                rule, setting = limit_slack.SETTING.search(entry["pattern"]).groups()
                self.assertRegex(setting, r"^(threshold\w*|functionThreshold|constructorThreshold|max)$", rule)
                self.assertIn(pathlib.PurePath(entry["file"]).name, limit_slack.RUNS_OF_DETEKT)


if __name__ == "__main__":
    unittest.main()
