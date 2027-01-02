import base64
import contextlib
import datetime
import hashlib
import io
import json
import os
import pathlib
import re
import stat
import sys
import tempfile
import unittest
from unittest import mock

import check_release_file
import nightly_halves  # noqa: E402
import release

CHANGELOG = """# Changelog

## [Unreleased]

### Added
- Sleep timer.

## [0.2.0] - 2026-10-31

### Changed
- Redesign.
"""


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.directory.name)
        (self.root / "VERSION").write_text("0.2.0\n")
        (self.root / "CHANGELOG.md").write_text(CHANGELOG)
        (self.root / "scripts").mkdir()
        self.fault_list = self.root / "scripts" / "fixed_faults.txt"
        self.fault_list.write_text("# Repaired faults\n\n## [Unreleased]\n\nCrash of the sleep timer\n")

    def tearDown(self):
        self.directory.cleanup()

    def test_version_code_matches_the_gradle_formula(self):
        self.assertEqual(1_000_000, release.version_code("1.0.0"))
        self.assertEqual(2_003_004, release.version_code("2.3.4"))

    def test_rejects_malformed_versions(self):
        for text in ("1.0", "v1.0.0", "1.0.0-rc1", "01.0.0", "1.0.1000", ""):
            with self.assertRaises(release.ReleaseError, msg=text):
                release.parse_version(text)

    def test_prepare_moves_unreleased_entries_under_the_new_version(self):
        release.prepare(self.root, "1.0.0", datetime.date(2026, 11, 2))
        text = (self.root / "CHANGELOG.md").read_text()
        self.assertIn("## [Unreleased]\n\n## [1.0.0] - 2026-11-02\n\n### Added\n- Sleep timer.\n\n## [0.2.0]", text)
        self.assertEqual("1.0.0\n", (self.root / "VERSION").read_text())
        fastlane = self.root / "fastlane/metadata/android/en-US/changelogs/1000000.txt"
        self.assertEqual("- Sleep timer.\n", fastlane.read_text())
        # The repaired faults come with the version, and the list takes the next ones.
        self.assertEqual("# Repaired faults\n\n## [Unreleased]\n\n## [1.0.0] - 2026-11-02\n\nCrash of the sleep timer\n", self.fault_list.read_text())

    def test_prepare_refuses_an_empty_unreleased_section(self):
        (self.root / "CHANGELOG.md").write_text("# Changelog\n\n## [Unreleased]\n\n## [0.2.0] - 2026-10-31\n\n- Redesign.\n")
        with self.assertRaises(release.ReleaseError):
            release.prepare(self.root, "0.3.0", datetime.date(2026, 11, 2))
        self.assertEqual("0.2.0\n", (self.root / "VERSION").read_text())

    def test_prepare_refuses_versions_that_are_not_newer(self):
        for text in ("0.2.0", "0.1.9"):
            with self.assertRaises(release.ReleaseError, msg=text):
                release.prepare(self.root, text, datetime.date(2026, 11, 2))

    def test_verify_accepts_a_version_that_the_release_pull_request_prepared(self):
        release.prepare(self.root, "0.3.0", datetime.date(2026, 11, 2))
        release.verify(self.root, "0.3.0")

    def test_verify_refuses_a_version_that_was_not_prepared(self):
        release.prepare(self.root, "0.3.0", datetime.date(2026, 11, 2))
        for text in ("0.4.0", "0.2.0"):
            with self.assertRaises(release.ReleaseError, msg=text):
                release.verify(self.root, text)

    def test_verify_refuses_a_version_without_a_changelog_entry_or_f_droid_text(self):
        (self.root / "VERSION").write_text("0.3.0\n")
        with self.assertRaises(release.ReleaseError):
            release.verify(self.root, "0.3.0")
        release.prepare(self.root, "0.4.0", datetime.date(2026, 11, 2))
        (self.root / "fastlane/metadata/android/en-US/changelogs/4000.txt").unlink()
        with self.assertRaises(release.ReleaseError):
            release.verify(self.root, "0.4.0")

    def test_entry_returns_only_the_requested_section(self):
        self.assertEqual("### Changed\n- Redesign.\n", release.entry(CHANGELOG, "0.2.0"))
        with self.assertRaises(release.ReleaseError):
            release.entry(CHANGELOG, "9.9.9")

    def test_the_description_of_the_release_starts_with_the_greeting_that_asks_for_issues_and_a_star(self):
        notes = release.release_notes(CHANGELOG, "0.2.0")
        self.assertTrue(notes.startswith("Please open an issue at https://github.com/yyan115/tidal-app/issues"))
        self.assertIn("please consider starring the repository", notes)
        paragraph = notes.split("\n\n")[0]
        self.assertLess(paragraph.index("open an issue"), paragraph.index("starring"))
        self.assertLess(paragraph.index("starring"), paragraph.index("Thank you all for the support!"))
        self.assertTrue(notes.endswith(release.entry(CHANGELOG, "0.2.0")))

    def test_the_greeting_is_not_in_the_text_that_f_droid_shows(self):
        self.assertNotIn("starring", release.plain_text(release.entry(CHANGELOG, "0.2.0")))

    def test_fastlane_text_stays_within_the_size_limit(self):
        long_entry = "\n".join(f"- Change number {number} with some descriptive text." for number in range(60))
        text = release.plain_text(long_entry)
        self.assertLessEqual(len(text.encode("utf-8")), release.FASTLANE_LIMIT)
        self.assertTrue(text.startswith("- Change number 0"))


VERSION = "4.5.6"
APK_NAME = f"opentune-{VERSION}.apk"
APK_CONTENT = b"the app file of the release"
APK_SHA256 = hashlib.sha256(APK_CONTENT).hexdigest()
# Stands in for the GitHub CLI. It writes the SHA256SUMS that the test put in GH_SUMS into the folder after --dir, and it fails when GH_FAIL is set.
GH_STAND_IN = """#!/bin/sh
echo "$@" >> "$GH_LOG"
if [ -n "$GH_FAIL" ]; then echo "release not found" >&2; exit 1; fi
while [ $# -gt 0 ]; do
  if [ "$1" = "--dir" ]; then cp "$GH_SUMS" "$2/SHA256SUMS"; fi
  shift
done
"""


def good_record(sha256=APK_SHA256, version=VERSION):
    return {
        "file": APK_NAME,
        "sha256": sha256,
        "date": "2026-12-20T04:49:10Z",
        "newVersion": version,
        "previousVersion": "4.5.5",
        "device": {"model": "Pixel 7", "android": "14", "sdk": "34", "serial": "emulator-5554"},
        "checks": list(check_release_file.CHECKS),
    }


COMMIT = "ab12" * 10
NIGHTLY_LINE = "The nightly run is green."
TIDAL_LINE = "The check of the TIDAL service passed."


class CheckedTest(unittest.TestCase):
    """The first step of the command "checked" reads the record that check_release_file.py wrote. No test uses the network: gh is a stand-in, and the
    steps that follow have tests of their own below."""

    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.directory.name)
        self.records = self.root / "records"
        self.records.mkdir()
        self.apk = self.root / APK_NAME
        self.apk.write_bytes(APK_CONTENT)
        self.steps = {"release_commit": COMMIT, "nightly": NIGHTLY_LINE, "tidal": TIDAL_LINE}
        for name, answer in self.steps.items():
            patcher = mock.patch.object(release, name, return_value=answer)
            self.steps[name] = patcher.start()
            self.addCleanup(patcher.stop)

    def tearDown(self):
        self.directory.cleanup()

    def write_record(self, record, name=APK_SHA256):
        (self.records / f"{name}.json").write_text(json.dumps(record), encoding="utf-8")

    def run_command(self, *arguments):
        """Runs release.py checked and returns the exit code, what it printed and what it wrote as an error."""
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = release.main(["checked", VERSION, "--records", str(self.records), *arguments])
        return code, out.getvalue(), err.getvalue()

    def test_a_file_with_a_good_record_is_checked(self):
        self.write_record(good_record())
        code, out, err = self.run_command("--file", str(self.apk))
        self.assertEqual((0, ""), (code, err))
        self.assertEqual([f"{VERSION} is checked: SHA-256 {APK_SHA256[:12]}, checked on 2026-12-20T04:49:10Z on Pixel 7, Android 14 (API 34).",
                          NIGHTLY_LINE, TIDAL_LINE, f"{VERSION} may be published."], out.splitlines())

    def test_a_file_without_a_record_is_not_checked_and_the_message_names_the_command(self):
        code, out, err = self.run_command("--file", str(self.apk))
        self.assertEqual((1, NIGHTLY_LINE + "\n"), (code, out))
        self.assertIn(APK_SHA256[:12], err)
        self.assertIn("scripts/check_release_file.py", err)
        self.assertIn(str(self.apk), err)

    def test_a_record_of_another_file_is_not_accepted(self):
        other = hashlib.sha256(b"a rebuilt file").hexdigest()
        self.write_record(good_record(sha256=other), name=other)
        self.assertEqual(1, self.run_command("--file", str(self.apk))[0])
        # A record that sits under the name of this file but holds the hash of another file.
        self.write_record(good_record(sha256=other))
        code, _, err = self.run_command("--file", str(self.apk))
        self.assertEqual(1, code)
        self.assertIn("another file", err)

    def test_a_record_of_another_version_is_not_accepted(self):
        self.write_record(good_record(version="4.5.5"))
        code, _, err = self.run_command("--file", str(self.apk))
        self.assertEqual(1, code)
        self.assertIn("version 4.5.5", err)

    def test_a_record_with_a_check_missing_is_not_accepted(self):
        for missing in check_release_file.CHECKS:
            record = good_record()
            record["checks"] = [check for check in record["checks"] if check != missing]
            self.write_record(record)
            code, _, err = self.run_command("--file", str(self.apk))
            self.assertEqual(1, code, missing)
            self.assertIn(missing, err)

    def test_a_record_of_an_older_and_shorter_check_is_not_accepted(self):
        record = good_record()
        record["checks"] = list(check_release_file.CHECKS[:3])
        self.write_record(record)
        self.assertEqual(1, self.run_command("--file", str(self.apk))[0])

    def test_a_record_without_a_list_of_checks_is_not_accepted(self):
        for checks in (None, "all", {}):
            record = good_record()
            record["checks"] = checks
            self.write_record(record)
            self.assertEqual(1, self.run_command("--file", str(self.apk))[0], checks)

    def test_a_broken_record_file_is_not_accepted(self):
        for content in ("", "{not json", "[]", "null"):
            (self.records / f"{APK_SHA256}.json").write_text(content, encoding="utf-8")
            code, _, err = self.run_command("--file", str(self.apk))
            self.assertEqual(1, code, content)
            self.assertIn("scripts/check_release_file.py", err)

    def test_a_file_that_cannot_be_read_ends_with_exit_code_2(self):
        self.assertEqual(2, self.run_command("--file", str(self.root / "missing.apk"))[0])

    def test_a_version_that_is_malformed_is_refused(self):
        with contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(1, release.main(["checked", "v1.0", "--records", str(self.records)]))

    def test_the_nightly_run_of_the_commit_of_the_release_is_asked_for(self):
        self.write_record(good_record())
        self.run_command("--file", str(self.apk))
        self.steps["release_commit"].assert_called_once_with(VERSION)
        self.steps["nightly"].assert_called_once_with(COMMIT)
        self.run_command("--file", str(self.apk), "--commit", "cd34" * 10)
        self.steps["release_commit"].assert_called_once_with(VERSION)
        self.steps["nightly"].assert_called_with("cd34" * 10)

    def test_a_release_without_a_green_nightly_run_may_not_be_published(self):
        self.write_record(good_record())
        for refusal, expected in ((release.NotPassed("The nightly run is red."), 1), (release.Unreadable("GitHub gives no answer."), 2)):
            self.steps["nightly"].side_effect = refusal
            code, out, err = self.run_command("--file", str(self.apk))
            self.assertEqual(expected, code)
            self.assertIn(str(refusal), err)
            self.assertNotIn("may be published", out)
        self.steps["tidal"].assert_not_called()

    def test_a_release_whose_check_of_the_service_fails_may_not_be_published(self):
        self.write_record(good_record())
        self.steps["tidal"].side_effect = release.NotPassed("The check of the TIDAL service did not pass.")
        code, out, err = self.run_command("--file", str(self.apk))
        self.assertEqual(1, code)
        self.assertIn("did not pass", err)
        self.assertNotIn("may be published", out)

    def test_every_refusal_of_the_file_and_of_the_nightly_run_is_shown_at_once_and_the_service_is_not_asked(self):
        self.steps["nightly"].side_effect = release.NotPassed("The nightly run is red.")
        code, out, err = self.run_command("--file", str(self.apk))
        self.assertEqual((1, ""), (code, out))
        self.assertIn("no record of a device check", err)
        self.assertIn("The nightly run is red.", err)
        self.steps["tidal"].assert_not_called()

    def test_the_command_writes_nothing(self):
        self.write_record(good_record())
        before = sorted(path.name for path in self.root.rglob("*"))
        self.run_command("--file", str(self.apk))
        self.assertEqual(before, sorted(path.name for path in self.root.rglob("*")))

    def stand_in_for_gh(self, sums, fail=False):
        """Puts a gh on the PATH that serves [sums] as SHA256SUMS. Returns the file with the calls of gh."""
        stubs = self.root / "stubs"
        stubs.mkdir(exist_ok=True)
        gh = stubs / "gh"
        gh.write_text(GH_STAND_IN)
        gh.chmod(gh.stat().st_mode | stat.S_IEXEC)
        (self.root / "sums").write_text(sums, encoding="utf-8")
        log = self.root / "gh.log"
        environment = {"PATH": f"{stubs}{os.pathsep}{os.environ['PATH']}", "GH_LOG": str(log), "GH_SUMS": str(self.root / "sums"), "GH_FAIL": "1" if fail else ""}
        patcher = mock.patch.dict(os.environ, environment)
        patcher.start()
        self.addCleanup(patcher.stop)
        return log

    def test_without_a_file_the_hash_comes_from_sha256sums_of_the_release(self):
        other = hashlib.sha256(b"the mapping").hexdigest()
        log = self.stand_in_for_gh(f"{other}  ./opentune-{VERSION}-mapping.txt.gz\n{APK_SHA256.upper()}  ./{APK_NAME}\n")
        self.write_record(good_record())
        code, out, err = self.run_command()
        self.assertEqual((0, ""), (code, err))
        self.assertIn(f"SHA-256 {APK_SHA256[:12]}", out)
        calls = log.read_text().splitlines()
        self.assertEqual(1, len(calls))
        self.assertTrue(calls[0].startswith(f"release download v{VERSION} "), calls[0])
        self.assertIn("--pattern SHA256SUMS", calls[0])

    def test_a_draft_that_was_rebuilt_is_not_checked(self):
        # The draft now holds another file than the one that has a record.
        rebuilt = hashlib.sha256(b"rebuilt").hexdigest()
        self.stand_in_for_gh(f"{rebuilt}  ./{APK_NAME}\n")
        self.write_record(good_record())
        code, _, err = self.run_command()
        self.assertEqual(1, code)
        self.assertIn(rebuilt[:12], err)

    def test_a_release_that_gh_cannot_read_ends_with_exit_code_2(self):
        self.stand_in_for_gh("", fail=True)
        code, _, err = self.run_command()
        self.assertEqual(2, code)
        self.assertIn(f"v{VERSION}", err)

    def test_sha256sums_without_the_app_file_ends_with_exit_code_2(self):
        self.stand_in_for_gh(f"{hashlib.sha256(b'x').hexdigest()}  ./opentune-{VERSION}-mapping.txt.gz\n")
        code, _, err = self.run_command()
        self.assertEqual(2, code)
        self.assertIn(APK_NAME, err)

    def test_without_gh_the_command_ends_with_exit_code_2(self):
        with mock.patch.dict(os.environ, {"PATH": str(self.root)}):
            code, _, err = self.run_command()
        self.assertEqual(2, code)
        self.assertIn("--file", err)

    def test_sha256sums_lines_are_read_like_sha256sum_writes_them(self):
        digest = "ab" * 32
        self.assertEqual(digest, release.listed_sha256(f"{digest}  ./a.apk\n", "a.apk"))
        self.assertEqual(digest, release.listed_sha256(f"{digest} *a.apk\n", "a.apk"))
        self.assertIsNone(release.listed_sha256(f"{digest}  ./b.apk\n", "a.apk"))
        self.assertIsNone(release.listed_sha256(f"{digest}  ./xa.apk\n", "a.apk"))
        self.assertIsNone(release.listed_sha256("not a line\n", "a.apk"))

    def test_both_scripts_use_the_same_folder_for_the_records(self):
        self.assertEqual(check_release_file.DEFAULT_RECORDS, release.DEFAULT_RECORDS)
        self.assertEqual(pathlib.Path.home() / ".local" / "state" / "opentune" / "release-checks", release.DEFAULT_RECORDS)
        source = (pathlib.Path(check_release_file.__file__)).read_text(encoding="utf-8")
        self.assertRegex(source, r'"--record-folder", default=str\(DEFAULT_RECORDS\)')
        parser_default = re.search(r'"--records", type=pathlib.Path, default=(\w+)', pathlib.Path(release.__file__).read_text(encoding="utf-8"))
        self.assertEqual("DEFAULT_RECORDS", parser_default.group(1))

    def test_every_check_of_the_script_is_listed_once_and_the_run_uses_all_of_them(self):
        self.assertEqual(len(check_release_file.CHECKS), len(set(check_release_file.CHECKS)))
        source = pathlib.Path(check_release_file.__file__).read_text(encoding="utf-8")
        used = re.findall(r"with step\(passed, (CHECK_\w+)\)", source)
        self.assertEqual([getattr(check_release_file, name) for name in used], list(check_release_file.CHECKS))


# Stands in for the GitHub CLI. It answers "gh api ADDRESS" from the file GH_ANSWERS and any other command with GH_TEXT.
API_STAND_IN = """#!{python}
import json, os, sys
with open(os.environ["GH_LOG"], "a") as log:
    log.write(" ".join(sys.argv[1:]) + "\\n")
if sys.argv[1] != "api":
    print(os.environ["GH_TEXT"])
    sys.exit()
answers = json.load(open(os.environ["GH_ANSWERS"]))
if sys.argv[2] not in answers:
    sys.exit("gh: Not Found (HTTP 404)")
print(answers[sys.argv[2]])
sys.exit(int(os.environ.get("GH_EXIT", 0)))
"""


class NightlyTest(unittest.TestCase):
    """The newest nightly run of the commit that has finished decides, and every job of it must have passed. gh is a stand-in."""

    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = pathlib.Path(directory.name)
        gh = self.root / "gh"
        gh.write_text(API_STAND_IN.format(python=sys.executable))
        gh.chmod(0o755)
        self.answers = {}
        self.log = self.root / "gh.log"
        self.log.touch()
        patcher = mock.patch.dict(os.environ, {"PATH": str(self.root), "GH_LOG": str(self.log), "GH_ANSWERS": str(self.root / "answers.json"), "GH_TEXT": COMMIT})
        patcher.start()
        self.addCleanup(patcher.stop)
        self.workflow("Android ${{ matrix.pair }}", pair=["29, phone"])

    def answer(self, address, value):
        self.answers[f"repos/{release.REPOSITORY}/{address}"] = value if isinstance(value, str) else json.dumps(value)

    def workflow(self, name, **matrix):
        """The nightly workflow of the commit, whose device jobs have the name and the matrix. A text of JSON is one of YAML too."""
        text = json.dumps({"jobs": {"device": {"name": name, "strategy": {"matrix": matrix}}}})
        self.answer(f"contents/.github/workflows/nightly.yml?ref={COMMIT}", {"content": base64.b64encode(text.encode()).decode(), "encoding": "base64"})

    def halves(self):
        self.workflow("Android ${{ matrix.api }}, ${{ matrix.screen.name }}, part ${{ matrix.part }} of 2", api=[29, 36], screen=[{"name": "phone"}, {"name": "tablet"}],
                      part=[1, 2])

    def left_out(self) -> dict:
        """The job that a night which the schedule left out ran, with the step that says so."""
        return {"name": nightly_halves.START_JOB, "conclusion": "success", "steps": [{"name": nightly_halves.LEFT_OUT, "conclusion": "success"}]}

    def runs(self, *runs):
        """The runs of the commit. Each is a number with a conclusion, or None for a run that has not finished, and the jobs with their conclusions. A list
        holds the jobs as GitHub gives them."""
        entries = []
        for number, conclusion, jobs in runs:
            entries.append({"id": number * 100, "run_number": number, "status": "completed" if conclusion else "in_progress", "conclusion": conclusion,
                            "head_sha": COMMIT, "run_attempt": 1, "html_url": f"https://github.test/runs/{number}"})
            listed = jobs if isinstance(jobs, list) else [{"name": name, "conclusion": result} for name, result in jobs.items()]
            for page in range(max(1, -(-len(listed) // 50))):
                self.answer(f"actions/runs/{number * 100}/jobs?per_page=50&page={page + 1}", {"total_count": len(listed), "jobs": listed[page * 50:page * 50 + 50]})
        self.answer(f"actions/workflows/nightly.yml/runs?head_sha={COMMIT}&per_page=50&page=1", {"total_count": len(entries), "workflow_runs": entries})
        return entries

    def run_command(self, commit=COMMIT):
        (self.root / "answers.json").write_text(json.dumps(self.answers))
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = release.main(["nightly", commit])
        return code, out.getvalue(), err.getvalue()

    def assert_refused(self, *reasons, code=1):
        found, out, err = self.run_command()
        self.assertEqual((code, ""), (found, out))
        for reason in reasons:
            self.assertIn(reason, err)
        self.assertEqual(1, len(err.splitlines()), "GitHub shows the first line of a message on the page of the run")
        return err

    def test_a_run_whose_jobs_all_passed_is_green(self):
        self.runs((7, "success", {"Android 29, phone": "success", "Damaged answers and files": "success"}))
        self.assertEqual((0, "The nightly run 7 of ab12ab12 is green: 2 jobs passed, https://github.test/runs/7.\n", ""), self.run_command())

    def test_a_commit_without_a_run_is_refused_and_the_message_tells_how_to_start_one(self):
        self.runs()
        self.assert_refused("ab12ab12 has no nightly run", f"gh workflow run nightly.yml --repo {release.REPOSITORY} --ref main", "main must be at ab12ab12")

    def test_a_run_that_has_not_finished_is_no_green_run(self):
        self.runs((7, None, {}))
        self.assertNotIn("gh workflow run", self.assert_refused("The nightly run 7 of ab12ab12 has not finished", "https://github.test/runs/7"))

    def test_a_red_run_is_refused_with_the_jobs_that_failed(self):
        self.runs((7, "failure", {"Android 29, phone": "failure", "Android 30, phone": "timed_out", "Android 31, phone": "success"}))
        err = self.assert_refused("run 7 of ab12ab12 is not green", "Android 29, phone (failure); Android 30, phone (timed_out)", "Find the cause first", "gh workflow run")
        self.assertNotIn("Android 31", err)

    def test_the_newest_run_that_has_finished_decides(self):
        green, red = {"Android 29, phone": "success"}, {"Android 29, phone": "failure"}
        # GitHub gives the newest run first, and the order must not matter.
        self.runs((9, "failure", red), (8, "success", green))
        self.assert_refused("run 9 of ab12ab12 is not green")
        self.runs((8, "failure", red), (9, "success", green))
        self.assertEqual(0, self.run_command()[0])
        self.runs((10, None, {}), (9, "success", green), (8, "failure", red))
        code, out, _ = self.run_command()
        self.assertEqual(0, code)
        self.assertIn("run 9 of ab12ab12 is green", out)
        self.assertIn("The newer run 10 has not finished.", out)

    def test_a_night_that_the_schedule_left_out_does_not_decide_and_the_run_before_it_does(self):
        left = [self.left_out(), {"name": "Android 29, phone", "conclusion": "skipped"}]
        self.runs((8, "success", left), (7, "success", {"Android 29, phone": "success"}))
        self.assertEqual((0, "The nightly run 7 of ab12ab12 is green: 1 jobs passed, https://github.test/runs/7.\n", ""), self.run_command())
        self.runs((8, "success", left), (7, "failure", {"Android 29, phone": "failure"}))
        self.assert_refused("run 7 of ab12ab12 is not green")
        self.runs((8, "success", left))
        self.assert_refused("ab12ab12 has no nightly run that ran its tests")

    def test_a_job_that_did_not_run_has_not_passed(self):
        # A run of only the download queues ends as a success and skips the device tests.
        for conclusion, job in (("success", "skipped"), ("cancelled", "cancelled")):
            self.runs((7, conclusion, {"Android": job, "Download queue of 10,000 songs, Android 29": "success"}))
            self.assert_refused(f"Android ({job})", "ran all of its jobs to their end")

    def test_a_job_that_failed_makes_the_run_red_whatever_the_run_says(self):
        self.runs((7, "success", {"Android 29, phone": "success", "Allowed to fail": "failure"}))
        self.assert_refused("Allowed to fail (failure)")

    def test_a_run_that_is_red_is_refused_when_no_job_names_a_failure(self):
        self.runs((7, "failure", {"Android 29, phone": "success"}))
        self.assert_refused("run 7 of ab12ab12 is not green")

    def test_a_run_needs_every_half_of_every_pair(self):
        self.halves()
        pairs = [f"Android {api}, {screen}, part {part} of 2" for api in (29, 36) for screen in ("phone", "tablet") for part in (1, 2)]
        full = {name: "success" for name in pairs}
        self.runs((7, "success", full))
        self.assertEqual(0, self.run_command()[0])
        version = tuple(name for name in pairs if name.startswith("Android 36, "))
        screen = tuple(name for name in pairs if ", tablet, " in name)
        for gone in (("Android 36, phone, part 2 of 2",), ("Android 36, tablet, part 1 of 2", "Android 36, tablet, part 2 of 2"), tuple(pairs[1::2]), version, screen):
            with self.subTest(gone):
                self.runs((7, "success", {name: result for name, result in full.items() if name not in gone}))
                err = self.assert_refused("run 7 of ab12ab12 is not green, because these device jobs did not run", "gh workflow run")
                for name in gone:
                    self.assertIn(name, err)

    def test_a_long_list_of_missing_halves_is_cut(self):
        self.workflow("Android ${{ matrix.api }}, phone, part ${{ matrix.part }} of 2", api=list(range(29, 41)), part=[1, 2])
        self.runs((7, "success", {f"Android {api}, phone, part 1 of 2": "success" for api in range(29, 41)}))
        self.assertIn("; and 2 more", self.assert_refused("Android 29, phone, part 2 of 2"))

    def test_a_night_from_before_the_parts_needs_every_pair_of_its_own_matrix(self):
        self.workflow("Android ${{ matrix.api }}, ${{ matrix.screen.name }}", api=[29, 36], screen=[{"name": "phone"}, {"name": "tablet"}])
        full = {f"Android {api}, {screen}": "success" for api in (29, 36) for screen in ("phone", "tablet")}
        self.runs((7, "success", full))
        self.assertEqual(0, self.run_command()[0])
        self.runs((7, "success", {name: result for name, result in full.items() if name != "Android 36, tablet"}))
        self.assert_refused("these device jobs did not run: Android 36, tablet")

    def test_a_workflow_that_cannot_be_read_is_never_green(self):
        self.runs((7, "success", {"Android 29, phone": "success"}))
        address = f"contents/.github/workflows/nightly.yml?ref={COMMIT}"
        for answer in ({"content": base64.b64encode(b"jobs: {}").decode()}, {"message": "Not Found"}, {"content": "%"}):
            with self.subTest(answer):
                self.answer(address, answer)
                self.assert_refused("The nightly workflow of ab12ab12 cannot be read", code=2)
        del self.answers[f"repos/{release.REPOSITORY}/{address}"]
        self.assert_refused("GitHub gives no usable answer", code=2)

    def test_a_run_without_a_job_is_refused(self):
        for conclusion in ("startup_failure", "success"):
            self.runs((7, conclusion, {}))
            self.assert_refused("Jobs that did not pass: none is listed")

    def test_every_page_of_the_jobs_is_read(self):
        jobs = {"Android 29, phone": "success", **{f"Job {number:03}": "success" for number in range(1, 230)}}
        self.runs((7, "success", jobs))
        self.assertIn("230 jobs passed", self.run_command()[1])
        self.runs((7, "failure", dict(jobs, **{"Job 229": "failure"})))
        self.assert_refused("Job 229 (failure)")

    def test_a_long_list_of_jobs_is_cut(self):
        self.runs((7, "failure", {f"Job {number:03}": "failure" for number in range(31)}))
        self.assertNotIn("Job 010", self.assert_refused("Job 009 (failure); and 21 more"))

    def test_a_run_of_another_commit_does_not_count(self):
        entries = self.runs((7, "success", {"Android 29, phone": "success"}))
        entries[0]["head_sha"] = "cd34" * 10
        self.answer(f"actions/workflows/nightly.yml/runs?head_sha={COMMIT}&per_page=50&page=1", {"total_count": 1, "workflow_runs": entries})
        self.assert_refused("has no nightly run")

    def test_a_second_attempt_is_named(self):
        entries = self.runs((7, "success", {"Android 29, phone": "success"}))
        entries[0]["run_attempt"] = 2
        self.answer(f"actions/workflows/nightly.yml/runs?head_sha={COMMIT}&per_page=50&page=1", {"total_count": 1, "workflow_runs": entries})
        self.assertIn("1 jobs passed in attempt 2", self.run_command()[1])

    def test_a_state_that_is_not_known_is_never_green(self):
        address = f"actions/workflows/nightly.yml/runs?head_sha={COMMIT}&per_page=50&page=1"
        self.assert_refused("Not Found", code=2)
        for answer in ("", "no JSON", "[]", {"message": "Bad credentials"}, {"total_count": 1, "workflow_runs": None}, {"total_count": 1, "workflow_runs": [None]},
                       {"total_count": 3, "workflow_runs": []}):
            with self.subTest(answer):
                self.answer(address, answer)
                self.assert_refused("GitHub", code=2)

    def test_an_answer_of_a_call_that_failed_does_not_count(self):
        self.runs((7, "success", {"Android 29, phone": "success"}))
        with mock.patch.dict(os.environ, {"GH_EXIT": "1"}):
            self.assert_refused("GitHub gives no usable answer", code=2)

    def test_without_gh_the_state_is_not_known(self):
        (self.root / "gh").unlink()
        self.assert_refused("gh is not installed", code=2)

    def test_a_short_commit_is_refused_because_github_finds_no_run_for_it(self):
        code, _, err = self.run_command("ab12ab12")
        self.assertEqual(1, code)
        self.assertIn("40 digits", err)
        self.assertEqual("", self.log.read_text())

    def test_the_commit_of_a_release_is_read_from_the_release_which_may_be_a_draft(self):
        self.assertEqual(COMMIT, release.release_commit(VERSION))
        self.assertEqual(f"release view v{VERSION} --repo {release.REPOSITORY} --json targetCommitish --jq .targetCommitish\n", self.log.read_text())
        for text in ("main", "", "release not found"):
            with mock.patch.dict(os.environ, {"GH_TEXT": text}), self.assertRaisesRegex(release.Unreadable, "--commit"):
                release.release_commit(VERSION)


class TidalTest(unittest.TestCase):
    """The command "tidal" runs the check of the service as a program of its own. A stand-in takes its place, so no test asks TIDAL."""

    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.script = pathlib.Path(directory.name) / "tidal_service_check.py"
        patcher = mock.patch.object(release, "TIDAL_SCRIPT", self.script)
        patcher.start()
        self.addCleanup(patcher.stop)

    def run_command(self, exit_code, report):
        self.script.write_text(f"import sys\nprint({report!r})\nprint(sys.argv[1:])\nsys.exit({exit_code})\n")
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = release.main(["tidal"])
        return code, out.getvalue(), err.getvalue()

    def test_a_check_that_passes(self):
        code, out, err = self.run_command(0, "Result: PASS\nChecks: 49 in total, 49 passed, 0 failed, 0 skipped")
        self.assertEqual((0, "The check of the TIDAL service passed: 49 in total, 49 passed, 0 failed, 0 skipped.\n", ""), (code, out, err))

    def test_a_check_that_fails_could_not_run_or_needs_a_new_sign_in_is_a_refusal_with_its_report(self):
        for exit_code in (1, 2, 3, 4):
            code, out, err = self.run_command(exit_code, "FAIL  search")
            self.assertEqual((1, ""), (code, out))
            self.assertIn(f"did not pass (exit code {exit_code})", err)
            self.assertIn("FAIL  search", err)
            self.assertIn("release.py tidal", err)

    def test_an_account_without_a_subscription_is_no_pass(self):
        # Without the option the check leaves the playback out and passes.
        self.assertIn("['run', '--require-subscription']", self.run_command(1, "")[2])

    def test_a_check_that_does_not_end_is_a_refusal(self):
        self.script.write_text("import time\ntime.sleep(60)\n")
        err = io.StringIO()
        with mock.patch.object(release, "TIDAL_SECONDS", 0.2), contextlib.redirect_stderr(err):
            self.assertEqual(1, release.main(["tidal"]))
        self.assertIn("did not end", err.getvalue())

    def test_the_script_of_the_check_has_the_command_and_the_option(self):
        source = (pathlib.Path(release.__file__).parent / "tidal_service_check.py").read_text(encoding="utf-8")
        self.assertIn('commands.add_parser("run"', source)
        self.assertIn('run.add_argument("--require-subscription"', source)


if __name__ == "__main__":
    unittest.main()
