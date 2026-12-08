import os
import pathlib
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).with_name("fix_avd_target.sh")


class FixAvdTarget(unittest.TestCase):
    """The script replaces the missing Android version of an emulator device and changes nothing else."""

    def run_script(self, content: str, api: str = "37.0"):
        with tempfile.TemporaryDirectory() as directory:
            file = pathlib.Path(directory) / "test.ini"
            file.write_text(content, encoding="utf-8")
            done = subprocess.run(["bash", str(SCRIPT), api], capture_output=True, text=True, env={**os.environ, "ANDROID_AVD_HOME": directory})
            return done.returncode, file.read_text(encoding="utf-8")

    def test_a_missing_version_is_filled_in(self):
        code, content = self.run_script("path=/somewhere\ntarget=android-0\n")
        self.assertEqual(0, code)
        self.assertEqual("path=/somewhere\ntarget=android-37.0\n", content)

    def test_a_real_version_stays(self):
        code, content = self.run_script("target=android-36\n", api="36")
        self.assertEqual(0, code)
        self.assertEqual("target=android-36\n", content)

    def test_a_device_without_the_line_fails_the_run(self):
        code, _ = self.run_script("path=/somewhere\n")
        self.assertNotEqual(0, code)


if __name__ == "__main__":
    unittest.main()
