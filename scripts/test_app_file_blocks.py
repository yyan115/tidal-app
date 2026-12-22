import contextlib
import io
import pathlib
import re
import struct
import tempfile
import unittest

import yaml

import app_file_blocks

ROOT = pathlib.Path(__file__).resolve().parent.parent
V2, V3, LIST_FOR_GOOGLE = 0x7109871A, 0xF05368C0, 0x504B4453


def apk(entries: list[tuple[int, bytes]], comment: bytes = b"") -> bytes:
    """A small APK with these entries in the block between its files and their list, as the Android build tools write it."""
    files, listed = b"PK\3\4" + b"\0" * 40, b"PK\1\2" + b"\0" * 42
    pairs = b"".join(struct.pack("<QI", len(value) + 4, number) + value for number, value in entries)
    size = struct.pack("<Q", len(pairs) + 24)
    block = size + pairs + size + b"APK Sig Block 42"
    end = b"PK\5\6" + struct.pack("<HHHHIIH", 0, 0, 1, 1, len(listed), len(files + block), len(comment)) + comment
    return files + block + listed + end


SIGNED = apk([(V2, b"signature"), (V3, b"signature"), (app_file_blocks.PADDING, b"\0" * 100)])


class AppFileBlocks(unittest.TestCase):
    """The app file holds its signatures and nothing beside them that its users cannot read."""

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.file = pathlib.Path(folder.name) / "app.apk"

    def check(self, content: bytes) -> tuple[int, str]:
        self.file.write_bytes(content)
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            return app_file_blocks.main([str(self.file)]), output.getvalue()

    def test_a_file_with_its_signatures_passes(self):
        for content in (SIGNED, apk([(V2, b"signature")]), apk([(V2, b"signature")], comment=b"a comment")):
            code, output = self.check(content)
            self.assertEqual(0, code, output)

    def test_the_list_of_the_libraries_for_google_fails(self):
        # The size is the one of the published file of 0.8.5.
        code, output = self.check(apk([(V2, b"signature"), (LIST_FOR_GOOGLE, b"x" * 8411), (app_file_blocks.PADDING, b"\0" * 9)]))
        self.assertEqual(1, code)
        self.assertIn("the list of the libraries, encrypted for Google (0x504b4453, 8,411 bytes)", output)

    def test_every_other_entry_fails(self):
        for number in (*app_file_blocks.OTHERS, 0x12345678):
            with self.subTest(number=hex(number)):
                code, output = self.check(apk([(number, b"x"), (V3, b"signature")]))
                self.assertEqual(1, code)
                self.assertIn(f"0x{number:08x}", output)

    def test_a_file_without_a_signature_or_with_a_damaged_block_fails(self):
        damaged = bytearray(SIGNED)
        damaged[44 + 8] = 255
        unsigned = b"PK\3\4" + b"\0" * 40 + b"PK\5\6" + struct.pack("<HHHHIIH", 0, 0, 0, 0, 0, 44, 0)
        for content in (b"", b"no app", unsigned, apk([]), apk([(app_file_blocks.PADDING, b"")]), bytes(damaged), SIGNED[:-1]):
            self.assertEqual(1, self.check(content)[0], content[:60])

    def test_a_missing_file_and_a_call_without_a_file_fail(self):
        with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(1, app_file_blocks.main([str(self.file)]))
            self.assertEqual(1, app_file_blocks.main([]))


class AppFileOfTheProject(unittest.TestCase):
    """The build leaves the list out, and every file that is signed for a user is checked."""

    def test_the_build_leaves_the_list_of_the_libraries_out_of_the_app_file_and_the_bundle(self):
        text = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        block = re.search(r"\bdependenciesInfo \{(.*?)\}", text, re.DOTALL)
        self.assertEqual(["includeInApk = false", "includeInBundle = false"], [line.strip() for line in block.group(1).strip().splitlines()])

    def test_the_preview_and_the_release_are_checked_before_they_are_uploaded(self):
        for workflow, job in (("check.yml", "preview"), ("release.yml", "build")):
            steps = yaml.safe_load((ROOT / ".github" / "workflows" / workflow).read_text(encoding="utf-8"))["jobs"][job]["steps"]
            checks = [index for index, step in enumerate(steps) if "scripts/app_file_blocks.py" in step.get("run", "")]
            uploads = [index for index, step in enumerate(steps) if "upload-artifact" in step.get("uses", "")]
            self.assertEqual(1, len(checks), workflow)
            self.assertLess(checks[0], uploads[0], workflow)


if __name__ == "__main__":
    unittest.main()
