import contextlib
import hashlib
import io
import os
import pathlib
import shutil
import subprocess
import tempfile
import unittest
from unittest import mock

import fuzz_findings

PACKAGE = "core/src/test/resources/io/github/yyan115/opentune/core"
CRASH = f"{PACKAGE}/FuzzAudioHeadersInputs/flac/crash-c8fbb837baf2e6cf5f0da02b69852910b96bbe5f"
TIMEOUT = f"{PACKAGE}/FuzzAudioHeadersInputs/wav/timeout-0a1f2cd83629810d780c34cb0db600a4cbd9b27c"
MEMORY = f"{PACKAGE}/FuzzUpdateCheckInputs/releases/oom-da39a3ee5e6b4b0d3255bfef95601890afd80709"
# Every byte, line ends of each kind, the marks of a block and a command of the log of GitHub. None of them may change on the way.
CONTENT = {
    CRASH: bytes(range(256)) * 3 + b"\r\n\n\r\x00",
    TIMEOUT: f"{fuzz_findings.END}\n::error::{fuzz_findings.BEGIN}\n```".encode(),
    MEMORY: b"",
}


class FuzzFindings(unittest.TestCase):
    """The inputs go from a checkout into the log of a job and from the log into another checkout, and arrive with the same bytes."""

    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        self.night, self.desk = self.folder / "night", self.folder / "desk"
        self.desk.mkdir()
        self.save(self.night, f"{PACKAGE}/FuzzAudioHeadersInputs/flac/crash-of-an-earlier-night", b"in git")
        for command in (["init", "--quiet"], ["add", "."],
                        ["-c", "user.name=Test", "-c", "user.email=test@example.test", "-c", "commit.gpgsign=false", "commit", "--quiet", "-m", "Saved inputs"]):
            subprocess.run(["git", "-C", str(self.night), *command], check=True, capture_output=True)
        self.summary = self.folder / "summary.md"
        patcher = mock.patch.dict(os.environ, {"GITHUB_STEP_SUMMARY": str(self.summary)})
        patcher.start()
        self.addCleanup(patcher.stop)

    def save(self, root, path, content):
        (root / path).parent.mkdir(parents=True, exist_ok=True)
        (root / path).write_bytes(content)

    def run_script(self, *arguments):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = fuzz_findings.main([str(argument) for argument in arguments])
        return code, out.getvalue(), err.getvalue()

    def printed(self, content=None):
        for path, data in (CONTENT if content is None else content).items():
            self.save(self.night, path, data)
        code, out, err = self.run_script("--root", self.night, "print")
        self.assertEqual((0, ""), (code, err))
        return out

    def restore(self, text):
        log = self.folder / "job.log"
        log.write_bytes(text.encode("utf-8"))
        return self.run_script("--root", self.desk, "restore", log)

    def files(self):
        return {str(path.relative_to(self.desk)): path.read_bytes() for path in self.desk.rglob("*") if path.is_file()}

    def test_the_inputs_come_back_with_their_names_their_folders_and_their_bytes(self):
        code, out, err = self.restore(self.printed())
        self.assertEqual((0, ""), (code, err))
        self.assertEqual(CONTENT, self.files())
        for path in CONTENT:
            self.assertIn(path, out)

    def test_the_inputs_come_back_from_the_log_of_a_job(self):
        # The log that the API of GitHub gives begins with a byte order mark and has the time before each line.
        lines = ["##[group]Run python3 scripts/fuzz_findings.py print", "##[endgroup]", *self.printed().splitlines(), "Post job cleanup."]
        log = chr(0xFEFF) + "\r\n".join(f"2026-12-21T21:59:51.{number:07}Z {line}" for number, line in enumerate(lines))
        self.assertEqual(0, self.restore(log)[0])
        self.assertEqual(CONTENT, self.files())

    def test_the_inputs_come_back_from_the_log_that_the_command_line_of_github_shows(self):
        step = "Fuzzing of the readers, AudioHeaders\tPrint the inputs that made a reader fail\t2026-12-21T21:59:51.0000000Z "
        self.assertEqual(0, self.restore("\n".join(step + line for line in self.printed().splitlines()))[0])
        self.assertEqual(CONTENT, self.files())

    def test_the_inputs_come_back_from_the_summary_of_the_job(self):
        self.printed()
        self.assertEqual(0, self.restore(self.summary.read_text(encoding="utf-8"))[0])
        self.assertEqual(CONTENT, self.files())

    def test_only_an_input_that_git_does_not_hold_is_printed(self):
        self.save(self.night, f"{PACKAGE}/notes.txt", b"no input")
        out = self.printed()
        self.assertNotIn("crash-of-an-earlier-night", out)
        self.assertIn(f"not printed: '{PACKAGE}/notes.txt'", out)
        self.assertNotIn(f"file: {PACKAGE}/notes.txt", out)
        self.assertEqual(len(CONTENT), out.splitlines().count(fuzz_findings.BEGIN))

    def test_without_a_new_input_the_script_says_so_and_adds_nothing_to_the_summary(self):
        self.assertEqual("The fuzzer saved no new input.\n", self.printed({}))
        self.assertFalse(self.summary.exists())

    def test_inputs_that_are_too_long_for_the_summary_are_named_there_and_come_back_from_the_log(self):
        large = {CRASH: os.urandom(fuzz_findings.SUMMARY_LIMIT // 2)}
        out = self.printed(large)
        self.assertLess(self.summary.stat().st_size, 1000)
        self.assertIn(CRASH, self.summary.read_text(encoding="utf-8"))
        self.assertEqual(0, self.restore(out)[0])
        self.assertEqual(large, self.files())

    def test_a_folder_that_git_cannot_read_is_an_error(self):
        code, out, err = self.run_script("--root", self.desk, "print")
        self.assertEqual((2, ""), (code, out))
        self.assertIn("git", err)

    def assert_refused(self, text, reason):
        code, _, err = self.restore(text)
        self.assertEqual(1, code)
        self.assertIn(reason, err)
        self.assertEqual({}, self.files(), "A damaged text writes no file, also not the ones that are whole")

    def test_a_damaged_text_writes_nothing(self):
        text = self.printed()
        line = CONTENT[CRASH].hex()[:80] + "\n"
        for name, damaged, reason in (
                ("a changed digit", text.replace("000102", "000103", 1), "damaged"),
                ("a lost line", text.replace(line, "", 1), "damaged"),
                ("a masked value", text.replace("000102", "***", 1), "not hexadecimal"),
                ("a lost end", text[:text.rindex(fuzz_findings.END)], "cut"),
                ("a lost end in the middle", text.replace(fuzz_findings.END + "\n", "", 1), "begins before"),
                ("another size", text.replace("bytes: 0\n", "bytes: 1\n"), "damaged"),
                ("no input", "The fuzzer saved no new input.", "no input")):
            with self.subTest(name):
                self.assertNotEqual(text, damaged)
                self.assert_refused(damaged, reason)

    def test_a_path_outside_the_folders_of_the_inputs_is_refused(self):
        for path in ("scripts/release.py", "/etc/passwd", f"{PACKAGE}/FuzzAudioHeadersInputs/flac/../../../crash-1", f"{PACKAGE}/FuzzAudioHeadersInputs/crash-1",
                     f"{CRASH}/../../../../release.py", f"../{CRASH}", f"{PACKAGE}/FUZZ-INPUTS.txt", ""):
            with self.subTest(path):
                self.assert_refused(fuzz_findings.block(path, b"x"), "names no place")

    def test_a_file_with_other_bytes_is_not_overwritten(self):
        self.save(self.desk, CRASH, b"other")
        code, _, err = self.restore(self.printed())
        self.assertEqual(1, code)
        self.assertIn("exists with other bytes", err)
        self.assertEqual({CRASH: b"other"}, self.files())

    def test_the_same_log_can_be_restored_twice(self):
        text = self.printed()
        self.assertEqual([0, 0], [self.restore(text)[0], self.restore(text + text)[0]])
        self.assertEqual(CONTENT, self.files())

    def test_two_different_inputs_with_one_path_are_refused(self):
        self.assert_refused(fuzz_findings.block(CRASH, b"one") + "\n" + fuzz_findings.block(CRASH, b"two"), "two different")

    def test_a_log_that_does_not_exist_is_an_error(self):
        self.assertEqual(2, self.run_script("--root", self.desk, "restore", self.folder / "missing.log")[0])

    def test_every_saved_input_of_the_repository_lies_where_an_input_may_be_written(self):
        saved = [path.relative_to(fuzz_findings.ROOT).as_posix() for path in (fuzz_findings.ROOT / PACKAGE).glob("Fuzz*Inputs/*/*")]
        self.assertGreater(len(saved), 50)
        for path in saved:
            self.assertRegex(path, fuzz_findings.PLACE)
            content = (fuzz_findings.ROOT / path).read_bytes()
            self.assertEqual({path: content}, fuzz_findings.read_inputs(fuzz_findings.block(path, content)))

    def test_the_block_names_the_size_and_the_hash_of_the_input(self):
        lines = fuzz_findings.block(CRASH, b"fLaC").splitlines()
        self.assertEqual([fuzz_findings.BEGIN, f"file: {CRASH}", "bytes: 4", f"sha256: {hashlib.sha256(b'fLaC').hexdigest()}", "664c6143", fuzz_findings.END], lines)


if __name__ == "__main__":
    unittest.main()
