import json
import os
import pathlib
import shutil
import stat
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

SCRIPT = pathlib.Path(__file__).with_name("monkey_result.py")
RECORD = pathlib.Path(__file__).with_name("record_tests.py")
PACKAGE = "io.github.yyan115.opentune"

HEAD = """args: [-p, io.github.yyan115.opentune, -s, 4242, --throttle, 150, -v, -v, 2000]
:Monkey: seed=4242 count=2000
:AllowPackage: io.github.yyan115.opentune
:IncludeCategory: android.intent.category.LAUNCHER
:IncludeCategory: android.intent.category.MONKEY
// Event percentages:
//   0: 60.0%
:Switch: #Intent;action=android.intent.action.MAIN;category=android.intent.category.LAUNCHER;component=io.github.yyan115.opentune/.MainActivity;end
    // Allowing start of Intent { act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] cmp=io.github.yyan115.opentune/.MainActivity } in package io.github.yyan115.opentune
:Sending Touch (ACTION_DOWN): 0:(540.0,1200.0)
:Sending Touch (ACTION_UP): 0:(540.0,1200.0)
    // Rejecting start of Intent { act=android.intent.action.MAIN cat=[android.intent.category.HOME] cmp=com.google.android.apps.nexuslauncher/.NexusLauncherActivity } in package com.google.android.apps.nexuslauncher
"""
TAIL = """:Sending rotation degree=0, persist=false
:Dropped: keys=0 pointers=0 trackballs=0 flips=0 rotations=0
## Network stats: elapsed time=190000ms (0ms mobile, 0ms wifi, 190000ms not connected)
"""
CLEAN = HEAD + "Events injected: 2000\n" + TAIL + "// Monkey finished\n"
CRASH = HEAD + """// CRASH: io.github.yyan115.opentune (pid 4321)
// Short Msg: java.lang.IllegalStateException
// Long Msg: java.lang.IllegalStateException: Planted crash
// Build Label: google/sdk_gphone64_x86_64/emu64xa:16/BP22/1234:userdebug/dev-keys
// Build Changelist: 1234
// Build Time: 1700000000000
// java.lang.IllegalStateException: Planted crash
// \tat a.b.c(SourceFile:12)
// \tat io.github.yyan115.opentune.MainActivity.dispatchTouchEvent(SourceFile:30)
//
** Monkey aborted due to error.
Events injected: 187
""" + TAIL + "** System appears to have crashed at event 187 of 2000 using seed 4242\n"
NOT_RESPONDING = HEAD + """// NOT RESPONDING: io.github.yyan115.opentune (pid 4321)
ANR in io.github.yyan115.opentune (io.github.yyan115.opentune/.MainActivity)
PID: 4321
Reason: Input dispatching timed out
Load: 2.1 / 1.5 / 1.2
** Monkey aborted due to error.
Events injected: 305
""" + TAIL


class MonkeyResult(unittest.TestCase):
    """The text of the Monkey is judged, because its exit status says little: when it stops early it returns the number of the event, which can be 0."""

    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)

    def run_script(self, text: str, *options: str, events: int = 2000, files: dict[str, str] | None = None, environment: dict | None = None):
        (self.folder / "monkey.txt").write_text(text, encoding="utf-8")
        for name, content in (files or {}).items():
            (self.folder / name).write_text(content, encoding="utf-8")
        done = subprocess.run([sys.executable, str(SCRIPT), "--log", str(self.folder / "monkey.txt"), "--events", str(events), "--seed", "4242", "--package", PACKAGE,
                               "--junit", str(self.folder / "out" / "TEST-monkey.xml"), "--seconds", "190", *options], capture_output=True, text=True,
                              env={**os.environ, "GITHUB_STEP_SUMMARY": "", **(environment or {})})
        junit = self.folder / "out" / "TEST-monkey.xml"
        cases = {case.get("name"): case for case in ET.parse(junit).getroot().iter("testcase")} if junit.exists() else {}
        return done, cases

    def failed(self, cases: dict) -> list[str]:
        return sorted(name for name, case in cases.items() if case.find("failure") is not None)

    def test_a_run_that_sent_every_event_without_a_crash_passes(self):
        done, cases = self.run_script(CLEAN)
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertEqual(["everyEventIsSent", "theAppAnswersEveryTouch", "theAppDoesNotCrash", "theMonkeyStarts", "theMonkeyStaysInTheApp"], sorted(cases))
        self.assertEqual([], self.failed(cases))
        self.assertIn("Seed 4242, 2000 of 2000 events, 190 seconds", done.stdout)

    def test_the_starts_of_other_apps_that_the_monkey_refused_are_counted_and_do_not_fail_the_run(self):
        done, _ = self.run_script(CLEAN)
        self.assertEqual(0, done.returncode)
        self.assertIn("started activities 1 times in the app and refused 1 starts of other apps: com.google.android.apps.nexuslauncher 1", done.stdout)

    def test_a_crash_of_the_app_fails_with_its_event_its_message_and_its_stack(self):
        done, cases = self.run_script(CRASH)
        self.assertEqual(1, done.returncode)
        self.assertEqual(["everyEventIsSent", "theAppDoesNotCrash"], self.failed(cases))
        failure = cases["theAppDoesNotCrash"].find("failure")
        self.assertEqual(f"{PACKAGE} crashed after 187 of 2000 events: java.lang.IllegalStateException: Planted crash", failure.get("message"))
        self.assertIn("MainActivity.dispatchTouchEvent(SourceFile:30)", failure.text)
        self.assertIn("    at a.b.c(SourceFile:12)", failure.text)
        self.assertNotIn("Build Label", failure.text)
        self.assertIn("::error::theAppDoesNotCrash: " + failure.get("message"), done.stdout)
        self.assertIn("187 of 2000 events were sent, and the Monkey stopped on a crash", cases["everyEventIsSent"].find("failure").get("message"))

    def test_a_crash_of_another_process_stops_the_run_and_says_that_it_is_not_the_app(self):
        other = CRASH.replace("// CRASH: io.github.yyan115.opentune (pid 4321)", "// CRASH: com.google.android.gms (pid 99)")
        done, cases = self.run_script(other)
        self.assertEqual(1, done.returncode)
        self.assertIn("com.google.android.gms, which is not the app, crashed after 187 of 2000 events", cases["theAppDoesNotCrash"].find("failure").get("message"))

    def test_an_app_that_does_not_answer_fails_with_the_lines_that_android_gave(self):
        done, cases = self.run_script(NOT_RESPONDING)
        self.assertEqual(1, done.returncode)
        self.assertEqual(["everyEventIsSent", "theAppAnswersEveryTouch"], self.failed(cases))
        failure = cases["theAppAnswersEveryTouch"].find("failure")
        self.assertEqual(f"{PACKAGE} did not answer after 305 of 2000 events", failure.get("message"))
        self.assertIn("Reason: Input dispatching timed out", failure.text)

    def test_the_watchdog_of_the_system_fails_the_run(self):
        done, cases = self.run_script(HEAD + "// WATCHDOG: Blocked in handler on main thread\n** Monkey aborted due to error.\nEvents injected: 50\n")
        self.assertEqual(1, done.returncode)
        self.assertIn("system, which is not the app, did not answer after 50 of 2000 events", cases["theAppAnswersEveryTouch"].find("failure").get("message"))

    def test_fewer_events_than_asked_fail_the_run_and_the_status_of_the_monkey_is_named(self):
        done, cases = self.run_script(HEAD + "Events injected: 1500\n" + TAIL, "--exit-code", "137")
        self.assertEqual(1, done.returncode)
        self.assertEqual(["everyEventIsSent"], self.failed(cases))
        self.assertEqual("1500 of 2000 events were sent, and it ended with status 137", cases["everyEventIsSent"].find("failure").get("message"))

    def test_a_monkey_that_did_not_start_says_why(self):
        done, cases = self.run_script("args: [-p, x]\n** SYS_KEYS has no physical keys but with factor 2.0%.\n", "--exit-code", "251")
        self.assertEqual(1, done.returncode)
        self.assertEqual("The Monkey did not start: SYS_KEYS has no physical keys but with factor 2.0%.", cases["theMonkeyStarts"].find("failure").get("message"))
        self.assertEqual("No event was sent", cases["everyEventIsSent"].find("failure").get("message"))

    def test_an_empty_output_is_no_run(self):
        done, cases = self.run_script("")
        self.assertEqual(1, done.returncode)
        self.assertEqual("The Monkey did not start: no report of the Monkey", cases["theMonkeyStarts"].find("failure").get("message"))

    def test_another_app_in_front_fails_the_run_but_the_system_and_a_missing_window_do_not(self):
        focus = ("t=60 mCurrentFocus=Window{4f u0 io.github.yyan115.opentune/io.github.yyan115.opentune.MainActivity} mFocusedApp=ActivityRecord{a u0 io.github.yyan115.opentune/.MainActivity t3}\n"
                 "t=120 mCurrentFocus=Window{51 u0 com.android.systemui} mFocusedApp=null\nt=180 mCurrentFocus=null mFocusedApp=null\n")
        done, cases = self.run_script(CLEAN, "--focus", str(self.folder / "focus.txt"), files={"focus.txt": focus})
        self.assertEqual(0, done.returncode, done.stdout)
        other = focus + "t=240 mCurrentFocus=Window{9 u0 com.android.settings/com.android.settings.Settings} mFocusedApp=null\n"
        done, cases = self.run_script(CLEAN, "--focus", str(self.folder / "focus.txt"), files={"focus.txt": other})
        self.assertEqual(1, done.returncode)
        failure = cases["theMonkeyStaysInTheApp"].find("failure")
        self.assertEqual("Another app came to the front: com.android.settings", failure.get("message"))
        self.assertEqual("t=240 com.android.settings", failure.text)
        # The test app holds the app on the fake TIDAL, and none of its screens belongs in front.
        screen = focus + f"t=240 mCurrentFocus=Window{{9 u0 {PACKAGE}.test/{PACKAGE}.companion.BackdropActivity}} mFocusedApp=null\n"
        done, cases = self.run_script(CLEAN, "--focus", str(self.folder / "focus.txt"), files={"focus.txt": screen})
        self.assertEqual(f"Another app came to the front: {PACKAGE}.test", cases["theMonkeyStaysInTheApp"].find("failure").get("message"))

    def test_a_window_of_the_keyboard_over_the_app_is_no_other_app_and_a_screen_of_the_keyboard_is_one(self):
        keyboard = "mCurrentFocus=Window{d7c8e15 u0 com.google.android.inputmethod.latin}"
        app = "ActivityRecord{29ed9e3 u0 io.github.yyan115.opentune/io.github.yyan115.opentune.MainActivity t4}"
        # Android 10 names the token of the app around its activity, and later versions name the activity alone.
        over = f"t=60 {keyboard}   mFocusedApp=AppWindowToken{{dbc0299 token=Token{{c981fe0 {app}}}}}\nt=120 {keyboard} mFocusedApp={app}\n"
        done, cases = self.run_script(CLEAN, "--focus", str(self.folder / "focus.txt"), files={"focus.txt": over})
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("The app was in front at 2 of 2 samples of the screen", done.stdout)
        for line, name in (
                ("mCurrentFocus=Window{9 u0 com.google.android.inputmethod.latin/com.google.android.apps.inputmethod.Settings} mFocusedApp=ActivityRecord{a u0 "
                 "com.google.android.inputmethod.latin/com.google.android.apps.inputmethod.Settings t5}", "com.google.android.inputmethod.latin"),
                (f"{keyboard} mFocusedApp=ActivityRecord{{a u0 com.android.settings/.Settings t5}}", "com.android.settings"),
                (f"{keyboard} mFocusedApp=null", "com.google.android.inputmethod.latin"),
                (f"mCurrentFocus=Window{{9 u0 com.example.other}} mFocusedApp={app}", "com.example.other")):
            with self.subTest(line):
                done, cases = self.run_script(CLEAN, "--focus", str(self.folder / "focus.txt"), files={"focus.txt": f"t=60 {line}\n"})
                self.assertEqual(1, done.returncode)
                self.assertEqual(f"Another app came to the front: {name}", cases["theMonkeyStaysInTheApp"].find("failure").get("message"))

    def test_a_window_that_the_system_owns_is_no_other_app_whatever_its_title(self):
        app = "mFocusedApp=ActivityRecord{a u0 io.github.yyan115.opentune/.MainActivity t3}"
        # The dialog of the quick settings and the menu of the power key are windows of the system interface, and their titles name no package.
        focus = (f"t=60 mCurrentFocus=Window{{a7 u0 SystemUIDialog}} {app} mOwner=com.android.systemui\n"
                 f"t=120 mCurrentFocus=Window{{23 u0 ActionsDialog}} {app} mOwner=com.android.systemui\n"
                 f"t=180 mCurrentFocus=Window{{24 u0 VolumePanel}} {app} mOwner=android\n")
        done, cases = self.run_script(CLEAN, "--focus", str(self.folder / "focus.txt"), files={"focus.txt": focus})
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("The app was in front at 0 of 3 samples of the screen, and the system showed SystemUIDialog 1, ActionsDialog 1, VolumePanel 1.", done.stdout)
        # The same title counts as another app when another package owns the window, or when the run could not tell who does.
        for owner in (" mOwner=com.example.other", " mOwner=com.example.systemui", " mOwner=", ""):
            with self.subTest(owner):
                line = f"t=60 mCurrentFocus=Window{{a7 u0 SystemUIDialog}} {app}{owner}\n"
                done, cases = self.run_script(CLEAN, "--focus", str(self.folder / "focus.txt"), files={"focus.txt": line})
                self.assertEqual(1, done.returncode)
                failure = cases["theMonkeyStaysInTheApp"].find("failure")
                self.assertEqual("Another app came to the front: SystemUIDialog", failure.get("message"))
                self.assertEqual("t=60 SystemUIDialog", failure.text)

    def test_the_starts_after_a_crash_are_not_counted_and_a_start_of_another_app_before_it_is(self):
        other = ("    // Allowing start of Intent { act=android.intent.action.MAIN cmp=com.android.settings/.Settings } in package com.android.settings\n")
        done, cases = self.run_script(CRASH.replace("** Monkey aborted", other + "** Monkey aborted"))
        self.assertEqual(["everyEventIsSent", "theAppDoesNotCrash"], self.failed(cases))
        done, cases = self.run_script(CRASH.replace("// CRASH:", other + "// CRASH:"))
        self.assertEqual(["everyEventIsSent", "theAppDoesNotCrash", "theMonkeyStaysInTheApp"], self.failed(cases))

    def test_the_home_screen_and_the_windows_of_the_system_are_no_other_app_and_the_summary_counts_them(self):
        launcher = ("    // Allowing start of Intent { act=android.intent.action.MAIN cat=[android.intent.category.HOME] "
                    "cmp=com.google.android.apps.nexuslauncher/.NexusLauncherActivity } in package com.google.android.apps.nexuslauncher\n")
        focus = ("t=60 mCurrentFocus=Window{4f u0 io.github.yyan115.opentune/io.github.yyan115.opentune.MainActivity}\n"
                 "t=120 mCurrentFocus=Window{51 u0 StatusBar}\nt=180 mCurrentFocus=Window{52 u0 NotificationShade}\n"
                 "t=240 mCurrentFocus=Window{53 u0 com.google.android.apps.nexuslauncher/com.google.android.apps.nexuslauncher.NexusLauncherActivity}\n"
                 "t=300 mCurrentFocus=Window{4f u0 io.github.yyan115.opentune/io.github.yyan115.opentune.MainActivity}\n")
        done, cases = self.run_script(CLEAN.replace("    // Rejecting", launcher + "    // Rejecting"), "--focus", str(self.folder / "focus.txt"), files={"focus.txt": focus})
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn("The app was in front at 2 of 5 samples of the screen, and the system showed StatusBar 1, NotificationShade 1, "
                      "com.google.android.apps.nexuslauncher 1.", done.stdout)

    def test_an_app_that_the_monkey_let_start_besides_the_app_fails_the_run(self):
        text = CLEAN.replace("in package com.google.android.apps.nexuslauncher", "in package com.android.settings").replace("Rejecting", "Allowing")
        done, cases = self.run_script(text)
        self.assertEqual(1, done.returncode)
        self.assertEqual("Another app came to the front: com.android.settings", cases["theMonkeyStaysInTheApp"].find("failure").get("message"))

    def test_an_app_that_the_app_opened_after_the_last_event_of_the_monkey_does_not_fail_the_run(self):
        app = f"12-29 09:40:55.654   622   678 I am_proc_start: [0,2782,10216,{PACKAGE},next-top-activity,{{{PACKAGE}/{PACKAGE}.MainActivity}}]\n"
        last = "12-29 10:02:39.300  2721  2721 I Monkey  : Events injected: 2000\n"
        picker = "{act=android.intent.action.OPEN_DOCUMENT typ=*/* cmp=com.google.android.documentsui/com.android.documentsui.picker.PickActivity (has extras)}"
        # The start as Android 16 writes it, and as Android 10 writes it.
        newer = f"12-29 10:02:39.315   622  2272 I ActivityTaskManager: START u0 {picker} with LAUNCH_MULTIPLE from uid 10216 (rr=1) (BAL_ALLOW_VISIBLE_WINDOW) result code=0\n"
        older = f"12-29 10:02:39.315   622  2272 I ActivityTaskManager: START u0 {picker} from uid 10216\n"
        focus = (f"t=60 mCurrentFocus=Window{{4f u0 {PACKAGE}/{PACKAGE}.MainActivity}}\n"
                 "t=190 mCurrentFocus=Window{df u0 com.google.android.documentsui/com.android.documentsui.picker.PickActivity}\n")

        def judge(logcat: str, front: str = focus, text: str = CLEAN):
            return self.run_script(text, "--focus", str(self.folder / "focus.txt"), "--logcat", str(self.folder / "logcat.txt"),
                                   files={"focus.txt": front, "logcat.txt": logcat})

        for start in (newer, older):
            with self.subTest(start):
                done, cases = judge(app + last + start)
                self.assertEqual(0, done.returncode, done.stdout)
                self.assertIn("The Monkey had ended when the app opened com.google.android.documentsui in answer to its last touches.", done.stdout)
        # The log is not written in the order of time, so a start after the last event can stand above the count, and the run can go over the end of a year.
        new_year = last.replace("12-29 10:02:39.300", "12-31 23:59:59.990")
        january = newer.replace("12-29 10:02:39.315", "01-01 00:00:00.010")
        for logcat in (app + newer + last, app + older + last, app + new_year + january, app + january + new_year):
            with self.subTest(logcat):
                done, cases = judge(logcat)
                self.assertEqual(0, done.returncode, done.stdout)
        # Each of these leaves the picker in front without the excuse: it opened before the last event, also when its line stands below the count, Android
        # refused the start, another program asked for it, the log does not name the app's user, the log does not show the last event, and the log is missing.
        early = newer.replace("10:02:39.315", "10:02:39.295")
        early_old = older.replace("10:02:39.315", "10:02:39.295")
        refused = newer.replace("result code=0", "result code=102")
        other = newer.replace("from uid 10216", "from uid 2000")
        before_new_year = january.replace("01-01 00:00:00.010", "12-31 23:59:59.980")
        for logcat in (app + last + early, app + early + last, app + last + early_old, app + new_year + before_new_year, app + last + refused, app + last + other,
                       last + newer, app + newer, ""):
            with self.subTest(logcat):
                done, cases = judge(logcat)
                self.assertEqual(["theMonkeyStaysInTheApp"], self.failed(cases), done.stdout)
                self.assertNotIn("The Monkey had ended", done.stdout)
        # A picture of the run that shows the picker fails it, whatever the app opened later.
        done, cases = judge(app + last + newer, focus + focus.splitlines()[0].replace("t=60", "t=191") + "\n")
        self.assertEqual(["theMonkeyStaysInTheApp"], self.failed(cases), done.stdout)
        done, cases = judge(app + last + newer, focus.splitlines()[1].replace("t=190", "t=120") + "\n" + focus)
        self.assertEqual("t=120 com.google.android.documentsui", cases["theMonkeyStaysInTheApp"].find("failure").text)
        # A Monkey that stopped early ended for another reason.
        done, cases = judge(app + last + newer, text=HEAD + "Events injected: 1500\n" + TAIL)
        self.assertEqual(["everyEventIsSent", "theMonkeyStaysInTheApp"], self.failed(cases), done.stdout)

    def test_a_crash_that_only_the_log_of_the_emulator_shows_fails_the_run(self):
        logcat = ("12-22 01:20:00.100  4321  4321 E AndroidRuntime: FATAL EXCEPTION: main\n"
                  f"12-22 01:20:00.100  4321  4321 E AndroidRuntime: Process: {PACKAGE}, PID: 4321\n"
                  "12-22 01:20:00.100  4321  4321 E AndroidRuntime: java.lang.NullPointerException: no song\n"
                  "12-22 01:20:00.100  4321  4321 E AndroidRuntime: \tat a.b.c(SourceFile:1)\n")
        done, cases = self.run_script(CLEAN, "--logcat", str(self.folder / "logcat.txt"), files={"logcat.txt": logcat})
        self.assertEqual(1, done.returncode)
        self.assertIn("java.lang.NullPointerException: no song", cases["theAppDoesNotCrash"].find("failure").get("message"))
        # A crash of another app in the same log is not a crash of this app.
        other = logcat.replace(f"Process: {PACKAGE}", "Process: com.google.android.gms")
        done, _ = self.run_script(CLEAN, "--logcat", str(self.folder / "logcat.txt"), files={"logcat.txt": other})
        self.assertEqual(0, done.returncode)

    def test_a_native_crash_and_an_anr_in_the_log_of_the_emulator_fail_the_run(self):
        native = f"12-22 01:20:00.100  4321  4321 F DEBUG   : pid: 4321, tid: 4321, name: main  >>> {PACKAGE} <<<\n"
        done, cases = self.run_script(CLEAN, "--logcat", str(self.folder / "logcat.txt"), files={"logcat.txt": native})
        self.assertEqual(["theAppDoesNotCrash"], self.failed(cases))
        anr = f"12-22 01:20:00.100  1000  1100 E ActivityManager: ANR in {PACKAGE} (pkg/.MainActivity)\n12-22 01:20:00.100  1000  1100 E ActivityManager: Reason: Input dispatching timed out\n"
        done, cases = self.run_script(CLEAN, "--logcat", str(self.folder / "logcat.txt"), files={"logcat.txt": anr})
        self.assertEqual(["theAppAnswersEveryTouch"], self.failed(cases))

    def test_the_stack_is_read_with_the_mapping_of_the_shrinking_when_a_tool_is_there(self):
        tool = self.folder / "bin" / "retrace"
        tool.parent.mkdir()
        tool.write_text("#!/usr/bin/env bash\necho \"mapping $1\"\nsed 's/a\\.b\\.c/io.github.yyan115.opentune.Player.start/'\n", encoding="utf-8")
        tool.chmod(tool.stat().st_mode | stat.S_IEXEC)
        (self.folder / "mapping.txt").write_text("# mapping\n", encoding="utf-8")
        done, _ = self.run_script(CRASH, "--mapping", str(self.folder / "mapping.txt"), environment={"PATH": f"{tool.parent}{os.pathsep}{os.environ['PATH']}"})
        self.assertIn("io.github.yyan115.opentune.Player.start(SourceFile:12)", done.stdout)
        self.assertIn(f"mapping {self.folder / 'mapping.txt'}", done.stdout)
        # Without the mapping the stack stays as the Monkey printed it.
        done, _ = self.run_script(CRASH, environment={"PATH": f"{tool.parent}{os.pathsep}{os.environ['PATH']}"})
        self.assertIn("at a.b.c(SourceFile:12)", done.stdout)

    def test_the_notice_of_the_tool_that_reads_the_stack_is_left_out(self):
        tool = self.folder / "bin" / "retrace"
        tool.parent.mkdir()
        tool.write_text("#!/usr/bin/env bash\necho 'Waiting for stack-trace input...'\ncat\n", encoding="utf-8")
        tool.chmod(tool.stat().st_mode | stat.S_IEXEC)
        (self.folder / "mapping.txt").write_text("# mapping\n", encoding="utf-8")
        done, _ = self.run_script(CRASH, "--mapping", str(self.folder / "mapping.txt"), environment={"PATH": f"{tool.parent}{os.pathsep}{os.environ['PATH']}"})
        self.assertNotIn("Waiting for stack-trace input", done.stdout)
        self.assertIn("at a.b.c(SourceFile:12)", done.stdout)

    def test_the_last_picture_after_a_crash_does_not_count_because_the_app_is_gone_then(self):
        focus = ("t=60 mCurrentFocus=Window{4f u0 io.github.yyan115.opentune/io.github.yyan115.opentune.MainActivity}\n"
                 "t=75 mCurrentFocus=Window{51 u0 com.android.settings/com.android.settings.Settings}\n")
        done, cases = self.run_script(CRASH, "--focus", str(self.folder / "focus.txt"), files={"focus.txt": focus})
        self.assertEqual(["everyEventIsSent", "theAppDoesNotCrash"], self.failed(cases))
        # The same two samples of a run that ended without a crash show that another app came to the front.
        done, cases = self.run_script(CLEAN, "--focus", str(self.folder / "focus.txt"), files={"focus.txt": focus})
        self.assertEqual(["theMonkeyStaysInTheApp"], self.failed(cases))

    def test_the_stack_of_the_main_thread_comes_from_the_traces_of_android_for_the_app_and_for_no_other_process(self):
        traces = """----- pid 642 at 2026-12-21 18:29:22 -----
Cmd line: system_server
"main" prio=5 tid=1 Native
  at android.os.MessageQueue.nativePollOnce(Native method)

----- pid 4321 at 2026-12-21 18:29:22 -----
Cmd line: io.github.yyan115.opentune

"Signal Catcher" prio=10 tid=2 Runnable
  at not.the.main.Thread(Thread.java:1)

"main" prio=5 tid=1 Sleeping
  | group="main" sCount=1 ucsCount=0
  at java.lang.Thread.sleep(Native method)
  - sleeping on <0x0e2b4f1c> (a java.lang.Object)
  at java.lang.Thread.sleep(Thread.java:450)
  at io.github.yyan115.opentune.MainActivity.dispatchTouchEvent(MainActivity.kt:62)

"other" prio=5 tid=9 Runnable
  at not.the.main.Either(Thread.java:2)

----- end 4321 -----
"""
        done, cases = self.run_script(NOT_RESPONDING, "--anr-traces", str(self.folder / "traces.txt"), files={"traces.txt": traces})
        text = cases["theAppAnswersEveryTouch"].find("failure").text
        self.assertTrue(text.startswith("at java.lang.Thread.sleep(Native method)\nat java.lang.Thread.sleep(Thread.java:450)\nat io.github.yyan115.opentune.MainActivity.dispatchTouchEvent(MainActivity.kt:62)"), text)
        self.assertNotIn("not.the.main", text)
        self.assertNotIn("nativePollOnce", text)
        self.assertIn("Reason: Input dispatching timed out", text)
        # Without the traces the lines that the Monkey printed are all there is.
        done, cases = self.run_script(NOT_RESPONDING)
        self.assertTrue(cases["theAppAnswersEveryTouch"].find("failure").text.startswith("ANR in io.github"))

    def test_the_summary_goes_to_the_summary_of_the_run_and_to_a_file(self):
        summary = self.folder / "step.md"
        done, _ = self.run_script(CRASH, "--summary", str(self.folder / "summary.md"), environment={"GITHUB_STEP_SUMMARY": str(summary)})
        for text in (summary.read_text(encoding="utf-8"), (self.folder / "summary.md").read_text(encoding="utf-8")):
            self.assertIn("### Random touches, io.github.yyan115.opentune", text)
            self.assertIn("| theAppDoesNotCrash | failed: ", text)
            self.assertIn("start the nightly run with this seed and only the Monkey", text)

    def test_a_missing_output_is_an_error_of_the_script(self):
        done = subprocess.run([sys.executable, str(SCRIPT), "--log", str(self.folder / "none.txt"), "--events", "5", "--seed", "1", "--package", PACKAGE],
                              capture_output=True, text=True)
        self.assertEqual(2, done.returncode)
        self.assertIn("is missing", done.stdout)

    def test_the_record_of_the_night_names_each_failed_check_with_its_message(self):
        self.run_script(CRASH)
        done = subprocess.run([sys.executable, str(RECORD), str(self.folder / "record.json"), str(self.folder / "out"), "--android", "36", "--job", "Random touches, Android 36"],
                              capture_output=True, text=True, env={**os.environ, "GITHUB_RUN_ID": "7", "GITHUB_RUN_ATTEMPT": "1", "GITHUB_SHA": "abc", "SEED": "4242"})
        self.assertEqual(0, done.returncode, done.stderr)
        record = json.loads((self.folder / "record.json").read_text(encoding="utf-8"))
        tests = record["tests"]
        self.assertEqual("passed", tests[f"{PACKAGE}.Monkey#theMonkeyStarts"][0])
        self.assertEqual("failed", tests[f"{PACKAGE}.Monkey#theAppDoesNotCrash"][0])
        self.assertTrue(tests[f"{PACKAGE}.Monkey#theAppDoesNotCrash"][2].startswith(f"{PACKAGE} crashed after 187 of 2000 events"))


if __name__ == "__main__":
    unittest.main()
