import contextlib
import datetime
import hashlib
import io
import json
import os
import pathlib
import re
import stat
import tempfile
import unittest
from unittest import mock

import check_release_file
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


class CheckedTest(unittest.TestCase):
    """The command "checked" reads the record that check_release_file.py wrote. No test uses the network: gh is a stand-in."""

    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.directory.name)
        self.records = self.root / "records"
        self.records.mkdir()
        self.apk = self.root / APK_NAME
        self.apk.write_bytes(APK_CONTENT)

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
        self.assertEqual(f"{VERSION} is checked: SHA-256 {APK_SHA256[:12]}, checked on 2026-12-20T04:49:10Z on Pixel 7, Android 14 (API 34).\n", out)

    def test_a_file_without_a_record_is_not_checked_and_the_message_names_the_command(self):
        code, out, err = self.run_command("--file", str(self.apk))
        self.assertEqual((1, ""), (code, out))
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


if __name__ == "__main__":
    unittest.main()
