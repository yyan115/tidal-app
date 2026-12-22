import pathlib
import subprocess
import sys
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).with_name("failed_tests.py")


class FailedTests(unittest.TestCase):
    """The log of a device job names each test that failed, whatever the Android plugin prints."""

    def run_script(self, *files: str, title: str | None = None):
        with tempfile.TemporaryDirectory() as directory:
            for number, text in enumerate(files):
                folder = pathlib.Path(directory) / f"connected/debug {number}"
                folder.mkdir(parents=True)
                (folder / "TEST-test(AVD) - 16.xml").write_text(text, encoding="utf-8")
            return subprocess.run([sys.executable, str(SCRIPT), directory, *([title] if title else [])], capture_output=True, text=True)

    def test_a_failed_test_is_named_with_the_start_of_its_failure(self):
        done = self.run_script("""<testsuite><testcase name="passes" classname="io.github.yyan115.opentune.ATest"/>
            <testcase name="breaks" classname="io.github.yyan115.opentune.ATest"><failure>java.lang.AssertionError: 3 rows
\tat one\n\tat two\n\tat three\n\tat four\n\tat five\n\tat six\n\tat seven</failure></testcase></testsuite>""")
        self.assertEqual(0, done.returncode)
        self.assertIn("::error title=Failed device test::ATest#breaks: java.lang.AssertionError: 3 rows", done.stdout)
        self.assertIn("at five", done.stdout)
        self.assertNotIn("at six", done.stdout)
        self.assertNotIn("passes", done.stdout)

    def test_the_title_of_the_error_can_be_given(self):
        done = self.run_script('<testsuite><testcase name="breaks" classname="a.ATest"><failure>Run 3 of 50 failed</failure></testcase></testsuite>',
                               title="Failed unit test")
        self.assertIn("::error title=Failed unit test::a.ATest#breaks: Run 3 of 50 failed", done.stdout)

    def test_a_crash_without_a_text_is_named(self):
        done = self.run_script('<testsuite><testcase name="dies" classname="io.github.yyan115.opentune.BTest"><failure/></testcase></testsuite>')
        self.assertIn("BTest#dies: no failure text, the app may have crashed", done.stdout)

    def failed_with(self, message: str) -> list[str]:
        done = self.run_script(f"""<testsuite><testcase name="breaks" classname="io.github.yyan115.opentune.ATest"><failure>{message}
\tat org.junit.Assert.fail(Assert.java:89)\n\tat io.github.yyan115.opentune.ATest.breaks(ATest.kt:76)</failure></testcase></testsuite>""")
        self.assertEqual(0, done.returncode)
        return done.stdout.splitlines()

    def test_the_end_of_a_long_message_is_printed_with_its_start(self):
        log = ", ".join(f"line {number}" for number in range(400))
        for message in (f"The song played: [{log}] and the output was refused", f"The song played:\n{log.replace(', ', chr(10))}\nand the output was refused"):
            printed = self.failed_with(message)
            self.assertIn("ATest#breaks: The song played:", printed[0])
            self.assertIn("characters left out", printed[1])
            self.assertTrue(printed[4].endswith("and the output was refused"), printed)
            self.assertIn("line 399", printed[4])
            self.assertIn("ATest.kt:76", printed[5])
            self.assertEqual(6, len(printed))

    def test_a_message_that_is_a_little_too_long_is_printed_whole(self):
        for length in (300, 301, 600, 1200):
            message = "".join(chr(ord("a") + index % 26) for index in range(length))
            printed = self.failed_with(message)
            whole = printed[0].split("ATest#breaks: ")[1] + "".join(line.strip() for line in printed[1:] if " at " not in f" {line.strip()}")
            self.assertEqual(message, whole)
            self.assertIn("ATest.kt:76", "\n".join(printed))

    def test_a_run_without_failures_prints_nothing(self):
        done = self.run_script('<testsuite><testcase name="passes" classname="a.ATest"/></testsuite>', "not xml")
        self.assertEqual((0, ""), (done.returncode, done.stdout))


if __name__ == "__main__":
    unittest.main()
