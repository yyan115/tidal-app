import json
import os
import pathlib
import re
import shutil
import stat
import subprocess
import tempfile
import time
import unittest

SCRIPT = pathlib.Path(__file__).with_name("monkey_run.sh")
PACKAGE = "io.github.yyan115.opentune"
CLEAN = f":Monkey: seed=4242 count=50\nEvents injected: 50\n// Monkey finished\n"
CRASH = (":Monkey: seed=4242 count=50\n// CRASH: io.github.yyan115.opentune (pid 7)\n// Short Msg: java.lang.IllegalStateException\n"
         "// java.lang.IllegalStateException: Planted crash\n// \tat a.b.c(SourceFile:1)\n** Monkey aborted due to error.\nEvents injected: 12\n")

# A stand-in for adb. It answers the install, the screenshot, the question for the app in front and the Monkey, and writes every call to a file.
ADB = r"""#!/usr/bin/env bash
echo "$*" >> "$FAKE/calls.log"
case "$1" in
  install) cat "$FAKE/install.txt" ;;
  exec-out) printf 'picture' ;;
  root|wait-for-device) ;;
  shell)
    [ ! -f "$FAKE/lost" ] || exit 1
    case "$2" in
      echo) echo alive ;;
      monkey) sleep "$(cat "$FAKE/duration")"; cat "$FAKE/monkey.txt"; [ ! -f "$FAKE/loses" ] || touch "$FAKE/lost"; exit "$(cat "$FAKE/status")" ;;
      dumpsys*) cat "$FAKE/front.txt" ;;
      ls*) echo anr_2026-12-21-18-29-22-509 ;;
      cat*) cat "$FAKE/traces.txt" ;;
    esac ;;
esac
"""
FRONT = "mCurrentFocus=Window{1 u0 io.github.yyan115.opentune/io.github.yyan115.opentune.MainActivity}\n"


class MonkeyRun(unittest.TestCase):
    """The script installs the app, runs the Monkey held to the app, takes pictures, and fails when the result does."""

    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        adb = self.folder / "bin" / "adb"
        adb.parent.mkdir()
        adb.write_text(ADB, encoding="utf-8")
        adb.chmod(adb.stat().st_mode | stat.S_IEXEC)
        for name, text in {"install.txt": "Performing Streamed Install\nSuccess\n", "monkey.txt": CLEAN, "status": "0", "duration": "0", "front.txt": FRONT}.items():
            (self.folder / name).write_text(text, encoding="utf-8")

    def run_script(self, *arguments: str, environment: dict | None = None):
        arguments = arguments or ("app.apk", PACKAGE, "4242", "50", str(self.folder / "out"))
        env = {**os.environ, "PATH": f"{self.folder / 'bin'}{os.pathsep}{os.environ['PATH']}", "FAKE": str(self.folder), "GITHUB_STEP_SUMMARY": "",
               "EMULATOR_READY_FILE": str(self.folder / "ready"), **(environment or {})}
        (self.folder / "ready").touch()
        return subprocess.run([str(SCRIPT), *arguments], cwd=self.folder, capture_output=True, text=True, env=env, timeout=60)

    def calls(self) -> list[str]:
        return (self.folder / "calls.log").read_text(encoding="utf-8").splitlines() if (self.folder / "calls.log").exists() else []

    def monkey_call(self) -> str:
        return next(call for call in self.calls() if call.startswith("shell monkey"))

    def test_a_clean_run_installs_the_app_with_its_permissions_and_passes(self):
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn("install -g -r app.apk", self.calls())
        out = self.folder / "out"
        for name in ("monkey.txt", "TEST-monkey.xml", "summary.md", "focus.txt", "install.txt", "screens/final.png"):
            self.assertTrue((out / name).exists(), name)
        self.assertIn("Seed 4242, 50 events, 150 ms between events", done.stdout)

    def test_an_emulator_that_is_lost_without_a_fault_of_the_app_takes_the_marker_back_and_writes_no_result(self):
        (self.folder / "loses").touch()
        (self.folder / "monkey.txt").write_text(CLEAN.split("Events injected")[0], encoding="utf-8")
        out = self.folder / "out"
        out.mkdir()
        (out / "holder-over").touch()
        done = self.run_script()
        self.assertEqual(3, done.returncode, done.stdout + done.stderr)
        self.assertFalse((self.folder / "ready").exists())
        self.assertFalse((out / "TEST-monkey.xml").exists())
        self.assertFalse((out / "screens/final.png").exists())
        losses = json.loads((self.folder / "build-log" / "lost-emulators.json").read_text())
        self.assertEqual(["the random touches"], [loss["test"] for loss in losses])

    def test_a_crash_of_the_app_on_an_emulator_that_is_then_lost_fails_the_run(self):
        (self.folder / "loses").touch()
        (self.folder / "monkey.txt").write_text(CRASH, encoding="utf-8")
        done = self.run_script()
        self.assertEqual(1, done.returncode, done.stdout + done.stderr)
        self.assertTrue((self.folder / "ready").exists())
        self.assertFalse((self.folder / "build-log").exists())

    def test_the_monkey_is_held_to_the_app_and_sends_touches_only(self):
        self.run_script()
        call = self.monkey_call()
        self.assertTrue(call.startswith(f"shell monkey -p {PACKAGE} -s 4242 --throttle 150 "), call)
        self.assertTrue(call.endswith(" -v -v 50"), call)
        # The options come before the count, because the Monkey stops reading options at the count.
        percentages = {name: int(value) for name, value in re.findall(r"--pct-([a-z]+) (\d+)", call)}
        self.assertEqual(100, sum(percentages.values()))
        for kind in ("syskeys", "nav", "majornav", "trackball", "anyevent", "flip"):
            self.assertEqual(0, percentages[kind], kind)
        self.assertGreater(percentages["touch"], 50)

    def test_the_throttle_and_the_seed_are_the_ones_that_were_given(self):
        self.run_script("app.apk", PACKAGE, "99", "50", str(self.folder / "out"), environment={"MONKEY_THROTTLE": "20"})
        self.assertIn("-s 99 --throttle 20 ", self.monkey_call())

    def test_a_crash_of_the_app_fails_the_script_and_names_it(self):
        (self.folder / "monkey.txt").write_text(CRASH, encoding="utf-8")
        (self.folder / "status").write_text("12", encoding="utf-8")
        done = self.run_script()
        self.assertEqual(1, done.returncode)
        self.assertIn(f"::error::theAppDoesNotCrash: {PACKAGE} crashed after 12 of 50 events", done.stdout)
        self.assertIn("// CRASH: io.github.yyan115.opentune (pid 7)", done.stdout)

    def test_an_app_that_does_not_answer_gives_the_stack_of_its_main_thread_from_the_traces_of_android(self):
        (self.folder / "monkey.txt").write_text(
            ":Monkey: seed=4242 count=50\n// NOT RESPONDING: io.github.yyan115.opentune (pid 7)\nANR in io.github.yyan115.opentune\n** Monkey aborted due to error.\nEvents injected: 12\n",
            encoding="utf-8")
        (self.folder / "traces.txt").write_text(
            f"----- pid 7 at 2026-12-21 18:29:22 -----\nCmd line: {PACKAGE}\n\"main\" prio=5 tid=1 Sleeping\n  at java.lang.Thread.sleep(Native method)\n"
            f"  at {PACKAGE}.MainActivity.dispatchTouchEvent(MainActivity.kt:62)\n\n", encoding="utf-8")
        done = self.run_script()
        self.assertEqual(1, done.returncode)
        self.assertIn(f"at {PACKAGE}.MainActivity.dispatchTouchEvent(MainActivity.kt:62)", done.stdout)
        calls = self.calls()
        self.assertIn("root", calls)
        self.assertIn("shell cat /data/anr/anr_2026-12-21-18-29-22-509", calls)
        self.assertTrue((self.folder / "out" / "anr-traces.txt").exists())

    def test_a_crash_or_a_clean_run_does_not_ask_for_root(self):
        self.run_script()
        (self.folder / "monkey.txt").write_text(CRASH, encoding="utf-8")
        self.run_script()
        self.assertNotIn("root", self.calls())
        self.assertFalse((self.folder / "out" / "anr-traces.txt").exists())

    def test_an_app_that_cannot_be_installed_stops_the_script_before_the_monkey(self):
        (self.folder / "install.txt").write_text("Failure [INSTALL_FAILED_OLDER_SDK]\n", encoding="utf-8")
        done = self.run_script()
        self.assertEqual(1, done.returncode)
        self.assertIn("::error::The app could not be installed: Failure [INSTALL_FAILED_OLDER_SDK]", done.stdout)
        self.assertFalse([call for call in self.calls() if call.startswith("shell monkey")])

    def test_arguments_that_are_not_numbers_are_refused_before_anything_runs(self):
        for arguments in (("app.apk", PACKAGE, "abc", "50", "out"), ("app.apk", PACKAGE, "4242", "0", "out"), ("app.apk", PACKAGE)):
            done = self.run_script(*arguments)
            self.assertEqual(2, done.returncode, arguments)
        self.assertEqual([], self.calls())

    def test_the_app_in_front_is_noted_with_the_package_that_owns_the_window_with_the_focus(self):
        # The lines of the window service on Android 16, with the dialog of the quick settings over the app.
        (self.folder / "front.txt").write_text(
            "WINDOW MANAGER WINDOWS (dumpsys window windows)\n"
            "  Window #0 Window{95cd78 u0 StatusBar}:\n"
            "    mOwnerUid=10185 showForAllUsers=true package=com.android.systemui appop=NONE\n"
            f"  Window #1 Window{{b4d57d3 u0 {PACKAGE}/{PACKAGE}.MainActivity}}:\n"
            f"    mOwnerUid=10201 showForAllUsers=false package={PACKAGE} appop=NONE\n"
            "  Window #2 Window{a7a238c u0 SystemUIDialog}:\n"
            "    mOwnerUid=10185 showForAllUsers=true package=com.android.systemui appop=NONE\n"
            "  mCurrentFocus=Window{a7a238c u0 SystemUIDialog}\n"
            f"  mFocusedApp=ActivityRecord{{59 u0 {PACKAGE}/.MainActivity t13}}\n", encoding="utf-8")
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        line = (self.folder / "out" / "focus.txt").read_text(encoding="utf-8").strip()
        self.assertTrue(line.endswith(" mOwner=com.android.systemui"), line)
        self.assertIn("mCurrentFocus=Window{a7a238c u0 SystemUIDialog}", line)

    def test_pictures_and_the_app_in_front_are_taken_while_the_monkey_runs(self):
        (self.folder / "duration").write_text("3", encoding="utf-8")
        began = time.monotonic()
        done = self.run_script(environment={"MONKEY_SHOT_SECONDS": "1"})
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertLess(time.monotonic() - began, 15)
        pictures = sorted(path.name for path in (self.folder / "out" / "screens").iterdir())
        self.assertIn("001.png", pictures)
        self.assertIn("final.png", pictures)
        focus = (self.folder / "out" / "focus.txt").read_text(encoding="utf-8").splitlines()
        self.assertGreaterEqual(len(focus), 3)
        self.assertTrue(all(line.startswith("t=") and PACKAGE in line for line in focus), focus)

    def test_another_app_in_front_fails_the_script(self):
        (self.folder / "front.txt").write_text("mCurrentFocus=Window{9 u0 com.android.settings/com.android.settings.Settings}\n", encoding="utf-8")
        done = self.run_script()
        self.assertEqual(1, done.returncode)
        self.assertIn("Another app came to the front: com.android.settings", done.stdout)

    def test_the_log_of_the_emulator_and_the_mapping_reach_the_judge(self):
        logcat = self.folder / "logcat.txt"
        logcat.write_text(f"01-01 00:00:00.000  7  7 E AndroidRuntime: Process: {PACKAGE}, PID: 7\n01-01 00:00:00.000  7  7 E AndroidRuntime: java.lang.Error: late\n", encoding="utf-8")
        done = self.run_script("app.apk", PACKAGE, "4242", "50", str(self.folder / "out"), str(logcat), environment={"MONKEY_MAPPING": str(self.folder / "none.txt")})
        self.assertEqual(1, done.returncode)
        self.assertIn("java.lang.Error: late", done.stdout)


if __name__ == "__main__":
    unittest.main()
