import pathlib
import subprocess
import sys
import unittest

import device_crashes

SCRIPT = pathlib.Path(__file__).with_name("device_crashes.py")
# A crash of the app, as Android 12 wrote it down, with a part of its stack.
KOTLIN = """--------- beginning of crash
12-22 03:42:06.436  6461  6461 E AndroidRuntime: FATAL EXCEPTION: main
12-22 03:42:06.436  6461  6461 E AndroidRuntime: Process: io.github.yyan115.opentune.debug, PID: 6461
12-22 03:42:06.436  6461  6461 E AndroidRuntime: java.lang.RuntimeException: Unable to destroy activity
12-22 03:42:06.436  6461  6461 E AndroidRuntime: \tat android.app.ActivityThread.performDestroyActivity(ActivityThread.java:5387)
12-22 03:42:06.436  6461  6461 E AndroidRuntime: Caused by: java.lang.ArrayIndexOutOfBoundsException: length=640; index=-56
12-22 03:42:06.436  6461  6461 E AndroidRuntime: \tat androidx.compose.runtime.composer.gapbuffer.SlotWriter.moveSlotGapTo(SlotTable.kt:4483)
"""
OTHER = """12-22 03:41:00.100  1387  1400 E AndroidRuntime: FATAL EXCEPTION: background
12-22 03:41:00.100  1387  1400 E AndroidRuntime: Process: com.google.android.apps.nexuslauncher, PID: 1387
12-22 03:41:00.100  1387  1400 E AndroidRuntime: java.lang.IllegalStateException: no service
"""
NATIVE = """12-22 03:43:10.001  7001  7001 F DEBUG   : *** *** *** *** *** *** *** *** *** *** *** *** *** *** *** ***
12-22 03:43:10.001  7001  7001 F DEBUG   : pid: 6900, tid: 6931, name: AudioTrack  >>> io.github.yyan115.opentune.debug <<<
12-22 03:43:10.001  7001  7001 F DEBUG   : signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x0
12-22 03:43:10.001  7001  7001 F DEBUG   :       #00 pc 0000000000043210  /system/lib64/libaudioclient.so
"""


class DeviceCrashes(unittest.TestCase):
    """The log of a job shows the crashes of the app with their stacks, and no crash of another app."""

    def test_a_crash_of_the_app_is_found_with_its_cause(self):
        found = device_crashes.crashes(KOTLIN)
        self.assertEqual(1, len(found))
        self.assertIn("Caused by: java.lang.ArrayIndexOutOfBoundsException: length=640; index=-56", "\n".join(found[0]))
        self.assertTrue(found[0][0].startswith("12-22 03:42:06 AndroidRuntime: FATAL EXCEPTION: main"), found[0][0])

    def test_a_crash_of_another_app_is_left_out(self):
        self.assertEqual([], device_crashes.crashes(OTHER))
        self.assertEqual(1, len(device_crashes.crashes(OTHER + KOTLIN)))

    def test_a_crash_of_native_code_is_found_by_the_name_of_the_crashed_process(self):
        found = device_crashes.crashes(NATIVE)
        self.assertEqual(1, len(found))
        self.assertIn("libaudioclient.so", found[0][-1])

    def test_lines_of_two_processes_that_alternate_stay_apart(self):
        mixed = "\n".join(line for pair in zip(OTHER.splitlines(), KOTLIN.splitlines()[1:]) for line in pair)
        found = device_crashes.crashes(mixed)
        self.assertEqual(1, len(found))
        self.assertNotIn("nexuslauncher", "\n".join(found[0]))

    def test_two_crashes_of_one_process_are_two(self):
        self.assertEqual(2, len(device_crashes.crashes(KOTLIN + KOTLIN.replace("03:42:06", "03:42:09"))))

    def test_nothing_is_printed_without_a_crash_and_the_script_passes(self):
        for text in ("", "--------- beginning of crash\n", OTHER):
            done = subprocess.run([sys.executable, str(SCRIPT)], input=text, capture_output=True, text=True)
            self.assertEqual((0, ""), (done.returncode, done.stdout))

    def test_a_long_stack_is_cut_and_says_so(self):
        text = KOTLIN + "".join(f"12-22 03:42:06.436  6461  6461 E AndroidRuntime: \tat a.B.c(D.kt:{n})\n" for n in range(300))
        done = subprocess.run([sys.executable, str(SCRIPT)], input=text, capture_output=True, text=True)
        self.assertEqual(0, done.returncode)
        self.assertEqual(device_crashes.LINES + 3, len(done.stdout.splitlines()))
        self.assertIn("more lines)", done.stdout)


if __name__ == "__main__":
    unittest.main()
