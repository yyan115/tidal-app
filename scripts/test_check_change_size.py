import json
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

FOLDER = pathlib.Path(__file__).resolve().parent
SCRIPT = FOLDER / "check_change_size.py"
SETTINGS = {
    "limit": 100,
    "ignored_paths": [{"pattern": "generated/*", "reason": "Written by a tool."}],
    "exceptions": [{"branch": "format-code", "reason": "The formatter changes every file once."}],
}
ENVIRONMENT = {
    "PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": "/nonexistent", "GIT_CONFIG_GLOBAL": "/dev/null", "GIT_CONFIG_SYSTEM": "/dev/null",
    "GIT_AUTHOR_NAME": "Test", "GIT_AUTHOR_EMAIL": "test@example.org", "GIT_COMMITTER_NAME": "Test", "GIT_COMMITTER_EMAIL": "test@example.org",
}


def lines(count: int, word: str = "line") -> str:
    return "".join(f"{word} {number}\n" for number in range(count))


class ChangeSize(unittest.TestCase):
    """The check runs against real git repositories that each test makes in a temporary folder."""

    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        self.git("init", "-q", "-b", "main")
        self.write(".github/change-size.json", json.dumps(SETTINGS))
        self.write("kept.txt", lines(50))
        self.commit("start")
        self.base = self.git("rev-parse", "HEAD").strip()

    def git(self, *arguments: str) -> str:
        done = subprocess.run(["git", *arguments], cwd=self.folder, env=ENVIRONMENT, capture_output=True, text=True)
        self.assertEqual(0, done.returncode, done.stderr)
        return done.stdout

    def write(self, name: str, content: str | bytes) -> None:
        path = self.folder / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(content if isinstance(content, bytes) else content.encode())

    def commit(self, message: str) -> str:
        self.git("add", "-A")
        self.git("commit", "-q", "-m", message)
        return self.git("rev-parse", "HEAD").strip()

    def branch(self, name: str = "change") -> None:
        self.git("checkout", "-q", "-b", name)

    def check(self, branch: str = "change", base: str | None = None, head: str | None = None, merged: str | None = None, summary: pathlib.Path | None = None):
        """Runs the check for the last commit as the head. Without a merge of its own, the merge is the head, as for a branch that has the base."""
        head = head or self.git("rev-parse", "HEAD").strip()
        environment = {**ENVIRONMENT, **({"GITHUB_STEP_SUMMARY": str(summary)} if summary else {})}
        return subprocess.run([sys.executable, str(SCRIPT), base or self.base, head, merged or head, branch], cwd=self.folder, env=environment,
                              capture_output=True, text=True)

    def settings(self, **changes) -> None:
        self.write(".github/change-size.json", json.dumps({**SETTINGS, **changes}))

    def test_a_small_change_passes_and_prints_its_count(self):
        self.branch()
        self.write("new.txt", lines(30))
        self.write("kept.txt", lines(40))
        self.commit("change")
        done = self.check()
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("changes 40 lines (30 added, 10 removed), within the limit of 100 lines", done.stdout)

    def test_a_change_of_exactly_the_limit_passes_and_one_line_more_fails(self):
        self.branch()
        self.write("new.txt", lines(100))
        self.commit("change")
        self.assertEqual(0, self.check().returncode)
        self.write("new.txt", lines(101))
        self.commit("one more")
        self.assertEqual(1, self.check().returncode)

    def test_removed_lines_count_as_well_as_added_lines(self):
        self.branch()
        self.git("rm", "-q", "kept.txt")
        self.write("new.txt", lines(60, "other"))
        self.commit("change")
        done = self.check()
        self.assertEqual(1, done.returncode)
        self.assertIn("changes 110 lines (60 added, 50 removed), over the limit of 100 lines", done.stdout)

    def test_a_failure_prints_the_count_the_limit_the_five_largest_files_and_how_to_add_an_exception(self):
        self.settings(limit=50)
        self.base = self.commit("tighter limit")
        self.branch("big-change")
        for size, name in enumerate(["a", "b", "c", "d", "e", "f", "g"], 10):
            self.write(f"{name}.txt", lines(size))
        self.commit("change")
        done = self.check("big-change")
        output = done.stdout.splitlines()
        self.assertEqual("::error::This pull request changes 91 lines (91 added, 0 removed), over the limit of 50 lines in .github/change-size.json.",
                         output[0])
        self.assertEqual("The 5 largest files:", output[1])
        self.assertEqual(["g.txt", "f.txt", "e.txt", "d.txt", "c.txt"], [line.split()[-1] for line in output[2:7]])
        self.assertEqual("      16  g.txt", output[2])
        self.assertNotIn("a.txt", done.stdout)
        self.assertIn("Split the pull request into smaller ones.", done.stdout)
        self.assertIn('{"branch": "big-change", "reason": "The reason"}', done.stdout)
        self.assertIn(".github/change-size.json", output[-2])

    def test_a_pure_rename_counts_nothing_and_a_renamed_file_counts_only_its_changed_lines(self):
        self.write("old.txt", lines(200))
        self.write("moved.txt", lines(200, "other"))
        self.commit("more files")
        base = self.git("rev-parse", "HEAD").strip()
        self.branch()
        self.git("mv", "old.txt", "renamed.txt")
        self.commit("rename")
        done = self.check(base=base)
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("changes 0 lines (0 added, 0 removed)", done.stdout)
        self.write("renamed.txt", lines(200).replace("line 5\n", "changed 5\n"))
        (self.folder / "folder").mkdir()
        self.git("mv", "moved.txt", "folder/moved.txt")
        self.commit("edit")
        done = self.check(base=base)
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("changes 2 lines (1 added, 1 removed)", done.stdout)

    def test_a_file_that_git_reports_as_binary_counts_as_nothing(self):
        self.branch()
        self.write("image.bin", bytes(range(256)) * 400 + b"\0")
        self.write("new.txt", lines(7))
        self.commit("change")
        done = self.check()
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("changes 7 lines (7 added, 0 removed)", done.stdout)

    def test_files_of_the_ignored_paths_count_as_nothing(self):
        self.branch()
        self.write("generated/parts.json", lines(500))
        self.write("generated/deeper/more.json", lines(500))
        self.write("new.txt", lines(20))
        self.commit("change")
        done = self.check()
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("changes 20 lines (20 added, 0 removed)", done.stdout)

    def test_a_file_outside_the_ignored_paths_is_counted(self):
        self.branch()
        self.write("generated.txt", lines(500))
        self.write("other/generated/parts.json", lines(500))
        self.commit("change")
        self.assertEqual(1, self.check().returncode)

    def test_a_large_change_with_an_exception_for_its_branch_passes_and_the_reason_is_named_where_it_is_seen(self):
        self.branch("large-change")
        self.settings(exceptions=[*SETTINGS["exceptions"], {"branch": "large-change", "reason": "One change\nby a tool."}])
        self.write("big.txt", lines(500))
        self.commit("change")
        summary = self.folder / ".git" / "summary.md"
        done = self.check("large-change", summary=summary)
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertRegex(done.stdout, r"(?m)^::warning title=Exception to the size limit::.*for the branch large-change: One change by a tool\.$")
        self.assertIn("It has an exception for the branch large-change: One change\nby a tool.", summary.read_text(encoding="utf-8"))
        again = self.check("large-change")
        self.assertIn("for the branch large-change: One change by a tool.", again.stdout)
        self.assertNotIn("::warning", again.stdout, "The script of the base runs again without a summary, and it gives no second warning")

    def test_an_exception_counts_only_in_the_pull_request_that_adds_it(self):
        # The base got this exception with the change that needed it. A later branch, or the branch of a fork, can have the same name.
        self.branch("format-code")
        self.write("big.txt", lines(500))
        self.commit("change")
        done = self.check("format-code")
        self.assertEqual(1, done.returncode, done.stdout)
        self.assertIn("The base has an exception for the branch format-code. An exception counts once", done.stdout)
        self.settings(exceptions=[{"branch": "format-code", "reason": "Another reason."}])
        self.commit("the same exception with another reason")
        self.assertEqual(1, self.check("format-code").returncode)

    def test_a_pull_request_does_not_raise_the_limit_for_itself(self):
        self.branch()
        self.settings(limit=1000)
        self.write("big.txt", lines(500))
        head = self.commit("change")
        done = self.check()
        self.assertEqual(1, done.returncode, done.stdout)
        self.assertIn("over the limit of 100 lines", done.stdout)
        self.assertIn("The limit of 1000 lines counts from the next pull request on.", done.stdout)
        self.branch("next")
        self.write("other.txt", lines(500))
        self.commit("next change")
        self.assertEqual(0, self.check("next", base=head).returncode)

    def test_a_pull_request_does_not_leave_its_own_files_out_of_the_count(self):
        self.branch()
        self.settings(ignored_paths=[*SETTINGS["ignored_paths"], {"pattern": "*", "reason": "Everything is written by a tool."}])
        self.write("big.txt", lines(500))
        head = self.commit("change")
        done = self.check()
        self.assertEqual(1, done.returncode, done.stdout)
        self.assertIn("The files of * are counted, because this pull request adds the pattern to ignored_paths.", done.stdout)
        self.branch("next")
        self.write("other.txt", lines(500))
        self.commit("next change")
        self.assertEqual(0, self.check("next", base=head).returncode)

    def test_a_text_file_that_an_attribute_calls_binary_is_counted(self):
        for attributes in ("*.txt binary\n", "*.txt -diff\n"):
            self.git("checkout", "-q", "-B", "change", self.base)
            self.write(".gitattributes", attributes)
            self.write("big.txt", lines(500))
            self.commit("change")
            done = self.check()
            self.assertEqual(1, done.returncode, done.stdout)
            self.assertIn("changes 501 lines", done.stdout)

    def test_an_exception_for_another_branch_does_not_count(self):
        self.branch("other-branch")
        self.write("big.txt", lines(500))
        self.commit("change")
        self.assertEqual(1, self.check("other-branch").returncode)

    def test_an_exception_without_a_reason_does_not_count(self):
        for reason in ("", "   ", None):
            entry = {"branch": "format-code"} if reason is None else {"branch": "format-code", "reason": reason}
            self.git("checkout", "-q", "-B", "format-code", self.base)
            self.settings(exceptions=[entry])
            self.write("big.txt", lines(500))
            self.commit("change")
            self.assertEqual(1, self.check("format-code").returncode, entry)

    def test_a_branch_must_match_the_exception_as_a_whole(self):
        for branch in ("format-code-2", "Format-code", "format", ""):
            self.git("checkout", "-q", "-B", "change", self.base)
            self.write("big.txt", lines(500))
            self.commit("change")
            self.assertEqual(1, self.check(branch).returncode, branch)

    def test_the_settings_are_read_from_the_merge_so_a_pull_request_carries_its_own_exception(self):
        self.branch("large-change")
        self.settings(exceptions=[{"branch": "large-change", "reason": "One change by a tool."}])
        self.write("big.txt", lines(500))
        self.commit("change")
        done = self.check("large-change")
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("One change by a tool.", done.stdout)

    def test_an_exception_that_the_base_has_but_the_merge_lost_does_not_count(self):
        self.branch("format-code")
        self.settings(exceptions=[])
        self.write("big.txt", lines(500))
        self.commit("change")
        self.assertEqual(1, self.check("format-code").returncode)

    def test_a_change_that_the_base_branch_got_later_is_not_counted(self):
        self.branch()
        self.write("new.txt", lines(10))
        head = self.commit("change")
        self.git("checkout", "-q", "main")
        self.write("later.txt", lines(900))
        later = self.commit("later change on main")
        done = self.check(base=later, head=head)
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("changes 10 lines", done.stdout)

    def test_a_pull_request_that_changes_nothing_passes(self):
        done = self.check()
        self.assertEqual(0, done.returncode)
        self.assertIn("changes 0 lines", done.stdout)

    def test_a_missing_base_fails_and_says_so(self):
        done = self.check(base="0123456789abcdef0123456789abcdef01234567")
        self.assertEqual(1, done.returncode)
        self.assertIn("The commit 0123456789abcdef0123456789abcdef01234567 is not in this repository", done.stdout)
        self.assertEqual(1, self.check(base="--help").returncode)

    def test_a_merge_without_settings_fails(self):
        self.branch()
        self.git("rm", "-q", ".github/change-size.json")
        self.commit("change")
        done = self.check()
        self.assertEqual(1, done.returncode)
        self.assertIn(".github/change-size.json is not in the merge of the pull request with its base", done.stdout)

    def test_settings_that_cannot_be_used_fail(self):
        for text in ("{", "[]", json.dumps({"limit": "100"}), json.dumps({"limit": 0}), json.dumps({"limit": True}), json.dumps({"exceptions": []}),
                     json.dumps({**SETTINGS, "ignored_paths": [{"pattern": "a"}]}), json.dumps({**SETTINGS, "ignored_paths": [{"pattern": "a", "reason": " "}]}),
                     json.dumps({**SETTINGS, "exceptions": {}})):
            self.git("checkout", "-q", "-B", "change", self.base)
            self.write(".github/change-size.json", text)
            self.commit("change")
            done = self.check()
            self.assertEqual(1, done.returncode, text)
            self.assertIn("::error::.github/change-size.json", done.stdout)

    def test_a_branch_from_before_the_settings_existed_passes_when_its_merge_has_them(self):
        self.git("rm", "-q", ".github/change-size.json")
        self.git("checkout", "-q", "-b", "old", self.commit("settings removed, as before they existed"))
        self.write("new.txt", lines(10))
        head = self.commit("change of the old branch")
        self.git("checkout", "-q", "main")
        self.write(".github/change-size.json", json.dumps(SETTINGS))
        base = self.commit("settings added to main")
        self.git("checkout", "-q", "old")
        self.git("merge", "-q", "--no-edit", base)
        merged = self.git("rev-parse", "HEAD").strip()
        done = self.check("old", base=base, head=head, merged=merged)
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("changes 10 lines", done.stdout)
        # The branch alone has no settings, so the check could not run on it.
        self.assertEqual(1, self.check("old", base=base, head=head, merged=head).returncode)

    def test_a_limit_that_the_base_tightened_after_the_branch_began_counts(self):
        self.git("checkout", "-q", "-b", "old")
        self.write("new.txt", lines(60))
        head = self.commit("change of the old branch")
        self.git("checkout", "-q", "main")
        self.settings(limit=50)
        base = self.commit("limit tightened on main")
        self.git("checkout", "-q", "old")
        self.git("merge", "-q", "--no-edit", base)
        merged = self.git("rev-parse", "HEAD").strip()
        done = self.check("old", base=base, head=head, merged=merged)
        self.assertEqual(1, done.returncode, done.stdout)
        self.assertIn("changes 60 lines (60 added, 0 removed), over the limit of 50 lines", done.stdout)
        # The settings of the branch alone still hold the old limit, and the smaller one counts.
        self.assertEqual(1, self.check("old", base=base, head=head, merged=head).returncode)

    def test_the_lines_are_counted_between_the_base_and_the_head_and_not_from_the_merge(self):
        self.git("checkout", "-q", "-b", "old")
        self.write("new.txt", lines(10))
        head = self.commit("change of the old branch")
        self.git("checkout", "-q", "main")
        self.write("later.txt", lines(900))
        base = self.commit("large change on main")
        self.git("checkout", "-q", "old")
        self.git("merge", "-q", "--no-edit", base)
        merged = self.git("rev-parse", "HEAD").strip()
        done = self.check("old", base=base, head=head, merged=merged)
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("changes 10 lines", done.stdout)

    def test_the_usage_is_printed_for_the_wrong_number_of_arguments(self):
        done = subprocess.run([sys.executable, str(SCRIPT), "one"], cwd=self.folder, capture_output=True, text=True)
        self.assertEqual(2, done.returncode)
        self.assertIn("Usage", done.stderr)


class Settings(unittest.TestCase):
    """The settings of this repository."""

    def setUp(self):
        self.settings = json.loads((FOLDER.parent / ".github" / "change-size.json").read_text(encoding="utf-8"))

    def test_the_limit_is_1000_lines(self):
        self.assertEqual(1000, self.settings["limit"])

    def test_every_ignored_path_has_a_reason(self):
        self.assertIn("app/src/androidTest/assets/device-test-parts.json", [entry["pattern"] for entry in self.settings["ignored_paths"]])
        for entry in self.settings["ignored_paths"]:
            self.assertTrue(entry["reason"].strip(), entry)

    def test_every_exception_has_a_branch_and_a_reason(self):
        for entry in self.settings["exceptions"]:
            self.assertTrue(entry["branch"].strip() and entry["reason"].strip(), entry)


if __name__ == "__main__":
    unittest.main()
