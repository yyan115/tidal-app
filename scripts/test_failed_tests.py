import pathlib
import subprocess
import sys
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).with_name("failed_tests.py")


class FailedTests(unittest.TestCase):
    """The log of a device job names each test that failed, whatever the Android plugin prints."""

    def run_script(self, *files: str):
        with tempfile.TemporaryDirectory() as directory:
            for number, text in enumerate(files):
                folder = pathlib.Path(directory) / f"connected/debug {number}"
                folder.mkdir(parents=True)
                (folder / "TEST-test(AVD) - 16.xml").write_text(text, encoding="utf-8")
            return subprocess.run([sys.executable, str(SCRIPT), directory], capture_output=True, text=True)

    def test_a_failed_test_is_named_with_the_start_of_its_failure(self):
        done = self.run_script("""<testsuite><testcase name="passes" classname="io.github.yyan115.opentune.ATest"/>
            <testcase name="breaks" classname="io.github.yyan115.opentune.ATest"><failure>java.lang.AssertionError: 3 rows
\tat one\n\tat two\n\tat three\n\tat four\n\tat five\n\tat six\n\tat seven</failure></testcase></testsuite>""")
        self.assertEqual(0, done.returncode)
        self.assertIn("::error title=Failed device test::ATest#breaks: java.lang.AssertionError: 3 rows", done.stdout)
        self.assertIn("at five", done.stdout)
        self.assertNotIn("at six", done.stdout)
        self.assertNotIn("passes", done.stdout)

    def test_a_crash_without_a_text_is_named(self):
        done = self.run_script('<testsuite><testcase name="dies" classname="io.github.yyan115.opentune.BTest"><failure/></testcase></testsuite>')
        self.assertIn("BTest#dies: no failure text, the app may have crashed", done.stdout)

    def failure(self, *lines: str):
        body = "\n".join(lines)
        return self.run_script(f'<testsuite><testcase name="breaks" classname="io.github.yyan115.opentune.ATest"><failure>{body}</failure></testcase></testsuite>')

    def test_a_violation_of_strict_mode_prints_the_frames_of_the_app_and_the_frame_before_the_first(self):
        done = self.failure(
            "java.lang.AssertionError: StrictMode in io.github.yyan115.opentune.ATest#breaks: DiskReadViolation",
            *[f"\tat android.os.Frame{n}.call(Frame.java:{n})" for n in range(1, 8)],
            "\tat kotlin.io.FilesKt.exists(Files.kt:7)",
            "\tat io.github.yyan115.opentune.data.Store.read(Store.kt:30)",
            "\tat io.github.yyan115.opentune.ATest.song(ATest.kt:44)",
            "\tat androidx.test.Runner.run(Runner.java:9)",
            "\tat io.github.yyan115.opentune.KnownFindings.problem(KnownFindings.kt:85)",
            "\tat io.github.yyan115.opentune.DeviceChecks$apply$1.evaluate(DeviceChecks.kt:44)",
        )
        shown = [line.strip() for line in done.stdout.splitlines()]
        last = shown.index("at android.os.Frame5.call(Frame.java:5)")
        self.assertNotIn("at android.os.Frame6.call(Frame.java:6)", shown)
        self.assertEqual(
            ["...", "at kotlin.io.FilesKt.exists(Files.kt:7)", "at io.github.yyan115.opentune.data.Store.read(Store.kt:30)", "at io.github.yyan115.opentune.ATest.song(ATest.kt:44)"],
            shown[last + 1:],
        )

    def test_each_violation_of_a_failure_prints_its_own_frames_of_the_app(self):
        done = self.failure(
            "java.lang.AssertionError: StrictMode in io.github.yyan115.opentune.ATest#breaks: DiskReadViolation",
            *[f"\tat android.os.Frame{n}.call(Frame.java:{n})" for n in range(1, 7)],
            "\tat io.github.yyan115.opentune.One.read(One.kt:1)",
            "StrictMode in io.github.yyan115.opentune.ATest#breaks: DiskWriteViolation (2 times)",
            *[f"\tat android.os.Frame{n}.call(Frame.java:{n})" for n in range(1, 4)],
            "\tat io.github.yyan115.opentune.Two.write(Two.kt:2)",
        )
        shown = [line.strip() for line in done.stdout.splitlines()]
        self.assertIn("at io.github.yyan115.opentune.One.read(One.kt:1)", shown)
        place = shown.index("at io.github.yyan115.opentune.Two.write(Two.kt:2)")
        self.assertEqual("at android.os.Frame3.call(Frame.java:3)", shown[place - 1])

    def test_a_frame_of_the_app_among_the_first_lines_is_printed_once(self):
        done = self.failure(
            "java.lang.AssertionError: StrictMode in io.github.yyan115.opentune.ATest#breaks: DiskReadViolation",
            "\tat android.os.Frame1.call(Frame.java:1)",
            "\tat io.github.yyan115.opentune.One.read(One.kt:1)",
            "\tat androidx.test.Runner.run(Runner.java:9)",
        )
        self.assertEqual(1, done.stdout.count("One.read(One.kt:1)"))
        self.assertNotIn("...", done.stdout)

    def test_a_leak_prints_the_objects_of_the_app_on_its_path_and_the_line_before_the_first(self):
        done = self.failure(
            "leakcanary.NoLeakAssertionFailedError: Application memory leaks were detected:",
            "====================================",
            "HEAP ANALYSIS RESULT",
            "====================================",
            "1 APPLICATION LEAKS",
            "",
            "┬───",
            "│ GC Root: Thread object",
            "├─ android.app.ActivityThread instance",
            "│    ↓ ActivityThread.mServices",
            "├─ java.lang.Thread instance",
            "│    ↓ Thread.contextClassLoader",
            "├─ io.github.yyan115.opentune.playback.OutputPolicyState instance",
            "│    Leaking: YES",
        )
        shown = [line.strip() for line in done.stdout.splitlines()]
        place = shown.index("├─ io.github.yyan115.opentune.playback.OutputPolicyState instance")
        self.assertEqual("│    ↓ Thread.contextClassLoader", shown[place - 1])
        self.assertIn("│    ↓ ActivityThread.mServices", shown)
        self.assertNotIn("Leaking: YES", done.stdout)

    def test_a_failure_of_another_kind_keeps_its_first_lines_only(self):
        done = self.failure(
            "java.lang.AssertionError: 3 rows",
            *[f"\tat org.junit.Frame{n}.call(Frame.java:{n})" for n in range(1, 7)],
            "\tat io.github.yyan115.opentune.ATest.breaks(ATest.kt:12)",
        )
        self.assertNotIn("ATest.breaks", done.stdout)
        self.assertNotIn("...", done.stdout)

    def test_a_run_without_failures_prints_nothing(self):
        done = self.run_script('<testsuite><testcase name="passes" classname="a.ATest"/></testsuite>', "not xml")
        self.assertEqual((0, ""), (done.returncode, done.stdout))


if __name__ == "__main__":
    unittest.main()
