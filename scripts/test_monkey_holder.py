import os
import pathlib
import shutil
import stat
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET

import monkey_holder

ROOT = pathlib.Path(__file__).resolve().parent.parent
RUN = ROOT / "scripts" / "monkey_run.sh"
HOLDER = ROOT / "scripts" / "monkey_holder.sh"
TEST = ROOT / "app/src/androidTest/kotlin/io/github/yyan115/opentune/MonkeyHolderTest.kt"
PACKAGE = "io.github.yyan115.opentune.debug"
RUNNER = f"{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner"
FROZEN = ("INSTRUMENTATION_STATUS: monkey.frozen=no answer for 5000 ms\n  at java.lang.Thread.sleep(Native Method)\n"
          "  at io.github.yyan115.opentune.ui.PageScreensKt.PageScreen(PageScreens.kt:90)\n")
CRASHED = "INSTRUMENTATION_RESULT: shortMsg=Process crashed.\nINSTRUMENTATION_CODE: 0\n"


def status(what: str, text: str) -> str:
    return f"INSTRUMENTATION_STATUS: monkey.{what}={text}\nINSTRUMENTATION_STATUS_CODE: 10\n"


ENDED = "INSTRUMENTATION_RESULT: stream=\n\nTime: 9.7\n\nOK (1 test)\n\n\nINSTRUMENTATION_CODE: -1\n"
READY = "INSTRUMENTATION_STATUS: class=io.github.yyan115.opentune.MonkeyHolderTest\nINSTRUMENTATION_STATUS_CODE: 1\n" + status("ready", "true")
PAGES = "".join(status("page", page) for page in ("Home",) * 20 + ("Album", "Not in front", "Other page", "Full player", "Settings: Statistics"))


class HolderReports(unittest.TestCase):
    """The reports of the test that holds the app are read, and each fault that they show fails its check."""

    network = {"iptables": 0, "ip6tables": 0}

    def judge(self, text: str, pages: int = 4, network: dict | None = None, cut_short: bool = False) -> dict:
        found = monkey_holder.read_holder(text)
        return {name: value and value[0] for name, value in monkey_holder.checks(found, self.network if network is None else network, pages, cut_short).items()}

    def test_a_run_that_reached_the_player_and_enough_pages_and_asked_nobody_passes(self):
        self.assertEqual(dict.fromkeys(("theFakeTidalIsThereToTheEnd", "theFullPlayerIsReached", "theAppIsInFront", "enoughPagesAreReached", "onlyTheFakeTidalIsAsked")),
                         self.judge(READY + ENDED + PAGES))

    def test_the_pages_are_counted_and_neither_the_time_outside_the_app_nor_a_page_without_a_name_is_one(self):
        found = monkey_holder.read_holder(READY + PAGES)
        self.assertEqual(["Home", "Album", "Full player", "Settings: Statistics"], found.reached())
        text = "\n".join(monkey_holder.summary(found, 4))
        self.assertIn("The touches reached 4 pages, and a run has to reach 4. The page was read once a second, 25 times.", text)
        self.assertIn("| Home | 20 |", text)
        self.assertIn("| Not in front | 1 |", text)

    def test_a_run_that_never_opened_the_full_player_fails(self):
        failed = self.judge(READY + ENDED + PAGES.replace("Full player", "Library"))
        self.assertEqual("The touches never opened the full player. They reached: Home, Album, Library, Settings: Statistics", failed["theFullPlayerIsReached"])

    def test_a_run_that_sat_on_one_page_fails_however_long_it_was(self):
        failed = self.judge(READY + ENDED + status("page", "Full player") * 1500, pages=20)
        self.assertIsNone(failed["theFullPlayerIsReached"])
        self.assertEqual("The touches reached 1 pages, and a run has to reach 20: Full player", failed["enoughPagesAreReached"])

    def test_a_run_that_was_outside_the_app_for_more_than_a_tenth_of_its_time_fails(self):
        self.assertIsNone(self.judge(READY + ENDED + PAGES + status("page", "Home") * 5 + status("page", "Not in front") * 2)["theAppIsInFront"])
        failed = self.judge(READY + ENDED + PAGES + status("page", "Not in front") * 2)
        self.assertEqual("The app was in front at 24 of 27 readings of the page, and 90% of them are needed", failed["theAppIsInFront"])
        self.assertIn("at 0 of 0 readings", self.judge(READY + ENDED)["theAppIsInFront"])

    def test_a_run_that_a_crash_cut_short_leaves_out_the_checks_of_the_pages_that_it_did_not_come_to(self):
        self.assertEqual({"theFakeTidalIsThereToTheEnd", "theAppIsInFront", "onlyTheFakeTidalIsAsked"}, set(self.judge(READY + status("page", "Home"), cut_short=True)))
        self.assertIn("theFullPlayerIsReached", self.judge(READY + ENDED + PAGES, cut_short=True))

    def test_a_request_to_another_server_fails_and_names_the_host_and_the_class(self):
        failed = self.judge(READY + ENDED + PAGES + status("asked", "api.tidal.com by TidalClient") * 2)
        self.assertEqual("The app asked a server outside the phone: api.tidal.com by TidalClient, 2 times", failed["onlyTheFakeTidalIsAsked"])

    def test_the_two_requests_that_a_touch_can_turn_on_are_named_and_do_not_fail(self):
        text = READY + PAGES + status("asked", "api.github.com by UpdateChecker") + status("asked", "example.org by Scrobbler")
        self.assertIsNone(self.judge(text)["onlyTheFakeTidalIsAsked"])
        lines = "\n".join(monkey_holder.summary(monkey_holder.read_holder(text), 4))
        self.assertIn("A request to api.github.com was refused 1 times. It came from the check for a new release.", lines)
        self.assertIn("A request to example.org was refused 1 times. It came from the scrobbling.", lines)

    def test_a_packet_that_the_firewall_refused_fails_and_so_does_a_firewall_that_cannot_be_read(self):
        network = monkey_holder.read_network("iptables refused 3\nip6tables refused 0\n")
        self.assertEqual({"iptables": 3, "ip6tables": 0}, network)
        self.assertIn("refused 3 packets", self.judge(READY + ENDED + PAGES, network=network)["onlyTheFakeTidalIsAsked"])
        self.assertIn("could not be read: ip6tables", self.judge(READY + ENDED + PAGES, network=monkey_holder.read_network("iptables refused 0\nip6tables refused unknown\n"))["onlyTheFakeTidalIsAsked"])
        self.assertIn("could not be read: no firewall", self.judge(READY + ENDED + PAGES, network={})["onlyTheFakeTidalIsAsked"])

    def test_a_test_that_did_not_run_to_its_end_fails_with_the_reason_of_the_runner(self):
        failed = self.judge(READY + PAGES + CRASHED)
        self.assertEqual("The test that holds the app on the fake TIDAL did not run to its end: Process crashed.", failed["theFakeTidalIsThereToTheEnd"])
        self.assertIn("no reason was given", self.judge("")["theFakeTidalIsThereToTheEnd"])
        failed = self.judge("INSTRUMENTATION_STATUS: stack=java.lang.IllegalStateException: No download arrived within 90 s\n\tat a.b(C.kt:1)\nFAILURES!!!\n")
        self.assertIn("No download arrived within 90 s", failed["theFakeTidalIsThereToTheEnd"])

    def test_a_frozen_app_is_read_with_the_stack_of_its_main_thread(self):
        self.assertEqual(["no answer for 5000 ms", "at java.lang.Thread.sleep(Native Method)", "at io.github.yyan115.opentune.ui.PageScreensKt.PageScreen(PageScreens.kt:90)"],
                         monkey_holder.read_holder(READY + FROZEN + "INSTRUMENTATION_STATUS_CODE: 10\n").frozen)
        # Android ends the test of an app that takes no touch for a minute, and tells the runner only.
        ended = "INSTRUMENTATION_RESULT: longMsg=Input dispatching timed out (waited 60000ms)\nINSTRUMENTATION_RESULT: shortMsg=keyDispatchingTimedOut\nINSTRUMENTATION_CODE: 0\n"
        self.assertEqual(["Input dispatching timed out (waited 60000ms)"], monkey_holder.read_holder(READY + ended).frozen)

    def test_the_reports_have_the_names_that_the_test_writes(self):
        source = TEST.read_text(encoding="utf-8")
        for what in ("ready", "page", "frozen", "slowest", "asked", "restored"):
            self.assertIn(f'tell("{what}"', source.replace("\n", "").replace("  ", ""))
        self.assertIn('getString("monkey") == "true"', source)
        self.assertIn("assumeTrue", source)
        pages = (ROOT / "app/src/sharedTest/kotlin/io/github/yyan115/opentune/ShownPage.kt").read_text(encoding="utf-8")
        self.assertIn(f'const val PLAYER = "{monkey_holder.PLAYER}"', pages)
        self.assertIn(f'const val OUTSIDE = "{monkey_holder.OUTSIDE}"', pages)
        self.assertIn(f'const val UNKNOWN = "{monkey_holder.UNKNOWN}"', pages)


# A stand-in for adb with an app, a test that holds it and a Monkey. The test prints holder.txt and ends well when the script asks it to, or with ending.txt after
# the seconds of the file "holds". The Monkey takes the seconds of the file "duration", and a kill ends it. Every call is written to a file.
ADB = r"""#!/usr/bin/env bash
echo "$*" >> "$FAKE/calls.log"
wait_for() { for ((i = 0; i < $1 * 10; i++)); do [ -f "$FAKE/$2" ] && return; sleep 0.1; done; }
case "$1:${2:-}" in
  install:*) echo Success ;;
  exec-out:*) printf 'picture' ;;
  shell:echo) echo "$3" ;;
  logcat:-d) cat "$FAKE/crash.txt" ;;
  shell:id) cat "$FAKE/user" ;;
  shell:run-as) if [ "$4" = id ]; then echo 10123; else touch "$FAKE/over"; fi ;;
  shell:pm) printf 'instrumentation:%s (target=%s)\r\n' other/Runner other "$RUNNER" "$PACKAGE" ;;
  shell:am) if [ "$3" = instrument ]; then cat "$FAKE/holder.txt"; wait_for "$(cat "$FAKE/holds")" over; if [ -f "$FAKE/over" ]; then cat "$FAKE/ended.txt"; else cat "$FAKE/ending.txt"; fi; fi ;;
  shell:monkey) wait_for "$(cat "$FAKE/duration")" killed; if [ -f "$FAKE/killed" ]; then printf ':Monkey: seed=7 count=5000\n    // Sending event #100\n'; exit 143; fi; cat "$FAKE/monkey.txt" ;;
  shell:monkey=*) touch "$FAKE/killed" ;;
  shell:dumpsys*) echo "mCurrentFocus=Window{1 u0 $PACKAGE/io.github.yyan115.opentune.MainActivity}" ;;
  shell:*tables*-nvxL*) printf '    pkts      bytes target     prot opt in     out\n       %s      720 REJECT     all  --  *      !lo     0.0.0.0/0   0.0.0.0/0   owner UID match 10123 reject-with icmp-port-unreachable\r\n' "$(cat "$FAKE/refused")" ;;
esac
"""


class HolderRun(unittest.TestCase):
    """The run with the test app: the test holds the app from before the first touch to after the last, and the Monkey never goes on without it."""

    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        adb = self.folder / "bin" / "adb"
        adb.parent.mkdir()
        adb.write_text(ADB, encoding="utf-8")
        adb.chmod(adb.stat().st_mode | stat.S_IEXEC)
        files = {"holder.txt": READY + PAGES, "ended.txt": ENDED, "ending.txt": "", "crash.txt": "", "holds": "20", "duration": "0", "refused": "0", "user": "0\n",
                 "monkey.txt": ":Monkey: seed=7 count=5000\nEvents injected: 5000\n"}
        for name, text in files.items():
            self.put(name, text)

    def put(self, name: str, text: str):
        (self.folder / name).write_text(text, encoding="utf-8")

    def run_script(self, **environment: str):
        env = {**os.environ, "PATH": f"{self.folder / 'bin'}{os.pathsep}{os.environ['PATH']}", "FAKE": str(self.folder), "PACKAGE": PACKAGE, "RUNNER": RUNNER,
               "GITHUB_STEP_SUMMARY": "", "MONKEY_TEST_APK": "test.apk", "MONKEY_PAGES": "4", "MONKEY_GRACE_SECONDS": "0", "MONKEY_READY_SECONDS": "10", **environment}
        done = subprocess.run([str(RUN), "app.apk", PACKAGE, "7", "5000", str(self.folder / "out")], cwd=self.folder, capture_output=True, text=True, env=env, timeout=60)
        result = self.folder / "out" / "TEST-monkey.xml"
        cases = {case.get("name"): case for case in ET.parse(result).getroot().iter("testcase")} if result.exists() else {}
        return done, cases

    def failed(self, cases: dict) -> list[str]:
        return sorted(name for name, case in cases.items() if case.find("failure") is not None)

    def calls(self) -> list[str]:
        return (self.folder / "calls.log").read_text(encoding="utf-8").splitlines()

    def test_the_test_starts_before_the_monkey_and_ends_after_it(self):
        done, cases = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertEqual([], self.failed(cases))
        self.assertEqual(10, len(cases))
        self.assertEqual({"io.github.yyan115.opentune.MonkeyWithFakeTidal"}, {case.get("classname") for case in cases.values()})
        calls = self.calls()
        order = ["install -g -r app.apk", "install -g -r test.apk", f"shell am instrument -r -w -e class {monkey_test()} -e monkey true {RUNNER}",
                 next(call for call in calls if call.startswith("shell monkey -p")), f"shell run-as {PACKAGE} touch files/monkey-over"]
        self.assertEqual(sorted(order, key=calls.index), order)
        self.assertNotIn("force-stop", " ".join(calls))
        self.assertIn("### Random touches with the fake TIDAL", done.stdout)
        self.assertIn("| Full player | 1 |", done.stdout)

    def test_the_network_and_the_status_bar_are_closed_before_the_app_starts(self):
        self.run_script()
        calls = self.calls()
        started = next(number for number, call in enumerate(calls) if "am instrument" in call)
        for call in ("shell iptables -w -I OUTPUT ! -o lo -m owner --uid-owner 10123 -j REJECT", "shell ip6tables -w -I OUTPUT ! -o lo -m owner --uid-owner 10123 -j REJECT",
                     "shell cmd statusbar disable-for-setup true"):
            self.assertLess(calls.index(call), started, call)

    def test_a_packet_that_left_the_app_for_another_place_fails_the_run(self):
        self.put("refused", "3")
        done, cases = self.run_script()
        self.assertEqual(1, done.returncode)
        self.assertEqual(["onlyTheFakeTidalIsAsked"], self.failed(cases))
        self.assertIn("The firewall refused 6 packets", done.stdout)

    def test_a_test_that_ends_before_the_monkey_stops_the_monkey_and_fails_the_run(self):
        self.put("holds", "1")
        self.put("duration", "30")
        self.put("ending.txt", CRASHED)
        done, cases = self.run_script()
        self.assertEqual(1, done.returncode)
        self.assertTrue((self.folder / "killed").exists())
        self.assertIn("theFakeTidalIsThereToTheEnd", self.failed(cases))
        self.assertIn("did not run to its end: Process crashed.", done.stdout)
        self.assertIn("100 of 5000 events were sent, and it ended with status 143", done.stdout)

    def test_a_crash_is_reported_with_its_stack_when_the_connection_to_the_emulator_broke_with_it(self):
        # The Monkey printed nothing of the crash and the log ended before it. Android kept the crash.
        self.put("holds", "1")
        self.put("duration", "30")
        self.put("crash.txt", f"12-22 02:51:23.757  3389  3389 E AndroidRuntime: FATAL EXCEPTION: main\n12-22 02:51:23.757  3389  3389 E AndroidRuntime: Process: {PACKAGE}, PID: 3389\n"
                 "12-22 02:51:23.757  3389  3389 E AndroidRuntime: java.lang.IllegalStateException: Planted crash\n"
                 "12-22 02:51:23.757  3389  3389 E AndroidRuntime: \tat io.github.yyan115.opentune.ui.MainViewModel.open(MainViewModel.kt:880)\n")
        done, cases = self.run_script()
        self.assertEqual(1, done.returncode)
        failure = cases["theAppDoesNotCrash"].find("failure")
        self.assertIn("crashed after 100 of 5000 events: java.lang.IllegalStateException: Planted crash", failure.get("message"))
        self.assertIn("MainViewModel.open(MainViewModel.kt:880)", failure.text)
        self.assertIn("shell setprop log.tag.THREAD_STATE S", self.calls())

    def test_a_frozen_app_stops_the_monkey_and_fails_with_the_stack(self):
        self.put("holder.txt", READY + PAGES + FROZEN)
        self.put("duration", "30")
        done, cases = self.run_script()
        self.assertEqual(1, done.returncode)
        self.assertTrue((self.folder / "killed").exists())
        self.assertIn("theAppAnswersEveryTouch", self.failed(cases))
        self.assertIn("at io.github.yyan115.opentune.ui.PageScreensKt.PageScreen(PageScreens.kt:90)", done.stdout)

    def test_an_app_that_is_not_ready_stops_the_script_before_the_monkey(self):
        self.put("holder.txt", "INSTRUMENTATION_STATUS: stack=java.lang.IllegalStateException: No song was loaded\n")
        self.put("holds", "0")
        done, cases = self.run_script()
        self.assertEqual(1, done.returncode)
        self.assertEqual({}, cases)
        self.assertIn("No song was loaded", done.stdout)
        self.assertFalse([call for call in self.calls() if call.startswith("shell monkey -p")])

    def test_a_shell_without_root_is_refused_because_the_firewall_needs_it(self):
        self.put("user", "2000\n")
        done, _ = self.run_script()
        self.assertEqual(1, done.returncode)
        self.assertIn("::error::The firewall of the emulator needs adb as root.", done.stdout)
        self.assertFalse([call for call in self.calls() if "instrument" in call])

    def test_a_run_without_a_test_app_has_no_holder_and_its_five_checks(self):
        done, cases = self.run_script(MONKEY_TEST_APK="")
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertEqual(5, len(cases))
        self.assertFalse([call for call in self.calls() if "instrument" in call or "iptables" in call or "statusbar" in call])

    def test_wrong_arguments_are_refused(self):
        for arguments in ((), ("start", "test.apk"), ("stop",), ("pause", "a", "b")):
            self.assertEqual(2, subprocess.run([str(HOLDER), *arguments], capture_output=True).returncode, arguments)


def monkey_test() -> str:
    """The test that the script starts, as the package and the class of its file."""
    text = TEST.read_text(encoding="utf-8")
    assert "class MonkeyHolderTest" in text
    return text.split("\n", 1)[0].removeprefix("package ") + ".MonkeyHolderTest"


if __name__ == "__main__":
    unittest.main()
