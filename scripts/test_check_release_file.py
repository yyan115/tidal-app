import contextlib
import importlib.util
import io
import json
import os
import pathlib
import stat
import tempfile
import unittest
from unittest import mock

import test_app_file_blocks

SCRIPT = pathlib.Path(__file__).with_name("check_release_file.py")
spec = importlib.util.spec_from_file_location("check_release_file", SCRIPT)
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)

DIGEST = "4c75c01505b6f2a3cf88576ed4a6da93afbd13d117cf7a3ac3410cabb966b624"
OTHER = "0" * 64
PACKAGE = "io.github.yyan115.opentune"

APKSIGNER = f"""Signer #1 certificate DN: CN=OpenTune
Signer #1 certificate SHA-256 digest: {DIGEST}
Signer #1 certificate SHA-1 digest: 2b18224ac78bd543769ca8dc23f0951f5764229f
"""

MEDIA_SESSION = """MEDIA SESSION SERVICE (dumpsys media_session)
  Sessions Stack - have 2 sessions:
    other.session (userId=0)
      ownerPid=1, ownerUid=1, userId=0
      package=com.example.other
      state=PlaybackState {state=PLAYING(3), position=999, buffered position=999, speed=1.0, updated=100, actions=0, custom actions=[], active item id=1, error=null}
      metadata: size=1, description=Other song, Someone, Album
    androidx.media3.session.id. io.github.yyan115.opentune/androidx.media3.session.id./15 (userId=0)
      ownerPid=4942, ownerUid=10222, userId=0
      package=io.github.yyan115.opentune
      active=true
      state=PlaybackState {state=PLAYING(3), position=20802, buffered position=107833, speed=1.0, updated=359201, actions=7340027, custom actions=[], active item id=1, error=null}
      metadata: size=11, description=Get Lucky (Radio Edit), Daft Punk, Pharrell Williams, Get Lucky (Radio Edit)
      queueTitle=null, size=50
Audio playback (lastly played comes first)
"""

FILES = """50000000|1797000133|/sdcard/Music/OpenTune/The Example Band - A Song (That's So Long) (Remastered 2009).flac
1000|1797000140|/sdcard/Music/OpenTune/.pending-1-hidden.flac
40000000|1797000200|/sdcard/Music/OpenTune/Daft Punk - Get Lucky | live.flac
"""


def node(text="", desc="", rid="", cls="android.widget.TextView", clickable=False, enabled=True, password=False, bounds=(0, 0, 10, 10)):
    left, top, right, bottom = bounds
    return (
        f'<node index="0" text="{text}" resource-id="{rid}" class="{cls}" package="p" content-desc="{desc}" clickable="{str(clickable).lower()}"'
        f' enabled="{str(enabled).lower()}" password="{str(password).lower()}" bounds="[{left},{top}][{right},{bottom}]" />'
    )


def screen(*nodes):
    return '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><hierarchy rotation="0">' + "".join(nodes) + "</hierarchy>UI hierchary dumped to: /dev/stdout"


def parse(*nodes):
    return check.parse_screen(screen(*nodes))


def tabs(extra=()):
    return [
        node("Home", bounds=(100, 2207, 200, 2242)),
        node("Search", bounds=(370, 2207, 460, 2242)),
        node("Library", bounds=(620, 2207, 710, 2242)),
        node("On device", bounds=(860, 2207, 980, 2242)),
        *extra,
    ]


class Certificate(unittest.TestCase):
    def test_equal_certificate_passes_and_is_returned(self):
        self.assertEqual(check.compare_certificate(APKSIGNER, DIGEST + "\n"), DIGEST)

    def test_fingerprint_with_colons_and_capitals_is_the_same(self):
        written = ":".join(DIGEST[i : i + 2] for i in range(0, 64, 2)).upper()
        self.assertEqual(check.compare_certificate(APKSIGNER, written), DIGEST)

    def test_other_certificate_fails_with_both_values(self):
        with self.assertRaises(check.CheckFailed) as caught:
            check.compare_certificate(APKSIGNER, OTHER)
        self.assertIn(DIGEST, caught.exception.reason)
        self.assertIn(OTHER, caught.exception.reason)

    def test_second_signer_fails(self):
        two = APKSIGNER + f"Signer #2 certificate SHA-256 digest: {OTHER}\n"
        with self.assertRaises(check.CheckFailed):
            check.compare_certificate(two, DIGEST)

    def test_output_without_certificate_fails(self):
        with self.assertRaises(check.CheckFailed):
            check.compare_certificate("WARNING: something\n", DIGEST)

    def test_expected_value_that_is_no_sha256_fails(self):
        with self.assertRaises(check.CheckFailed):
            check.compare_certificate(APKSIGNER, "abc")

    def test_digest_of_a_file(self):
        with tempfile.TemporaryDirectory() as folder:
            path = pathlib.Path(folder) / "a.apk"
            path.write_bytes(b"abc")
            self.assertEqual(check.sha256_of_file(path), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")


class Screen(unittest.TestCase):
    def test_parse_reads_labels_bounds_and_flags(self):
        nodes = parse(node("Sign in to TIDAL", bounds=(400, 1843, 681, 1896)), node(desc="Close tab", clickable=True, rid="com.android.chrome:id/close_button"))
        self.assertEqual(nodes[0].text, "Sign in to TIDAL")
        self.assertEqual(nodes[0].center, (540, 1869))
        self.assertTrue(nodes[1].clickable)
        self.assertEqual(nodes[1].resource_id, "close_button")
        self.assertEqual(nodes[1].label, "Close tab")

    def test_parse_rejects_output_without_a_dump(self):
        with self.assertRaises(ValueError):
            check.parse_screen("ERROR: could not get idle state.")

    def test_labels_match_as_a_whole(self):
        nodes = parse(node("Continue with Passkey"), node("Continue"))
        self.assertEqual([n.text for n in check.labelled(nodes, "Continue")], ["Continue"])

    def test_tab_is_the_lowest_element_with_its_name(self):
        nodes = parse(node("Search", bounds=(63, 278, 1017, 373)), *tabs())
        self.assertEqual(check.bottom_most(nodes, "Search").bounds[1], 2207)

    def test_tabs_are_found_only_in_the_app(self):
        self.assertTrue(check.has_tabs(parse(*tabs())))
        self.assertFalse(check.has_tabs(parse(node("Home"), node("Search"))))
        self.assertFalse(check.has_tabs(parse(*tabs([node("login.tidal.com", rid="url_bar")]))))

    def test_visible_labels_leave_out_the_sign_in_fields(self):
        nodes = parse(node("user@example.org", rid="email"), node("secret", password=True), node("Log In"))
        self.assertEqual(check.visible_labels(nodes), "Log In")

    def test_offline_row_needs_the_mark_next_to_the_title(self):
        title = node("Song A", bounds=(226, 1157, 896, 1210))
        mark = node(desc="Available offline", bounds=(226, 1225, 260, 1259))
        far = node(desc="Available offline", bounds=(226, 1700, 260, 1740))
        self.assertTrue(check.row_is_offline(parse(title, mark), "Song A"))
        self.assertFalse(check.row_is_offline(parse(title, far), "Song A"))
        self.assertFalse(check.row_is_offline(parse(mark), "Song A"))


class Dialogs(unittest.TestCase):
    def test_update_dialog_is_closed_with_later(self):
        nodes = parse(node("Update available"), node("OpenTune 0.8.4 is available"), node("Later", bounds=(369, 1300, 458, 1353)), node("Download"))
        self.assertEqual(check.dialog_button(nodes).text, "Later")

    def test_notification_permission_is_allowed(self):
        nodes = parse(node("Allow OpenTune to send you notifications?", rid="com.android.permissioncontroller:id/permission_message"),
                      node("Allow", rid="com.android.permissioncontroller:id/permission_allow_button", clickable=True),
                      node("Don't allow", rid="com.android.permissioncontroller:id/permission_deny_button", clickable=True))
        self.assertEqual(check.dialog_button(nodes).resource_id, "permission_allow_button")

    def test_other_permission_dialog_is_left_alone(self):
        nodes = parse(node("Allow OpenTune to access your location?", rid="permission_message"), node("Allow", rid="permission_allow_button"))
        self.assertIsNone(check.dialog_button(nodes))

    def test_chooser_with_a_preferred_app_uses_just_once(self):
        nodes = parse(node("Open with OpenTune", rid="title"), node("Just once", rid="button_once", clickable=True), node("OpenTune Debug", rid="text1"))
        self.assertEqual(check.dialog_button(nodes).resource_id, "button_once")

    def test_chooser_list_picks_the_release_app_first_and_then_just_once(self):
        rows = [node("Open with", rid="title"), node("OpenTune", rid="text1"), node("OpenTune Debug", rid="text1"), node("TIDAL", rid="text1")]
        disabled = parse(*rows, node("Just once", rid="button_once", clickable=True, enabled=False))
        enabled = parse(*rows, node("Just once", rid="button_once", clickable=True))
        self.assertEqual(check.dialog_button(disabled).text, "OpenTune")
        self.assertEqual(check.dialog_button(enabled).resource_id, "button_once")

    def test_permissions_screen_is_continued(self):
        nodes = parse(node("Permissions"), node("OpenTune requires the following permissions."), node("Continue"))
        self.assertEqual(check.dialog_button(nodes).text, "Continue")

    def test_plain_screen_has_no_dialog(self):
        self.assertIsNone(check.dialog_button(parse(*tabs([node("Continue")]))))


class SignIn(unittest.TestCase):
    def test_page_without_readable_content_is_detected(self):
        browser = [node("Login | TIDAL", cls="android.webkit.WebView"), node(desc="Close tab", rid="close_button", clickable=True),
                   node("Login | TIDAL", rid="title_bar"), node("login.tidal.com", rid="url_bar"), node(desc="Customize and control Google Chrome", rid="menu_button")]
        self.assertTrue(check.web_content_empty(parse(*browser)))
        self.assertTrue(check.web_content_empty(parse(*browser, node(desc="Web View"))))
        self.assertFalse(check.web_content_empty(parse(*browser, node("Log In"))))
        self.assertFalse(check.web_content_empty(parse(*tabs())))

    def test_empty_email_field_is_typed_into(self):
        nodes = parse(node("", rid="email", cls="android.widget.EditText"), node("Continue", clickable=True, enabled=False))
        self.assertEqual(check.login_action(nodes)[0], "type-email")

    def test_filled_email_field_continues_when_the_button_is_enabled(self):
        filled = parse(node("a@b.c", rid="email"), node("Continue", clickable=True))
        waiting = parse(node("a@b.c", rid="email"), node("Continue", clickable=True, enabled=False))
        self.assertEqual(check.login_action(filled)[0], "tap")
        self.assertIsNone(check.login_action(waiting))

    def test_password_page_types_the_password_and_taps_the_button_not_the_heading(self):
        empty = parse(node("a@b.c", rid="email"), node("", password=True))
        self.assertEqual(check.login_action(empty)[0], "type-password")
        filled = parse(node("a@b.c", rid="email"), node("....", password=True), node("Log In"), node("Log In", clickable=True, bounds=(0, 1260, 10, 1390)))
        action = check.login_action(filled)
        self.assertEqual((action[0], action[1].clickable), ("tap", True))

    def test_session_in_chrome_asks_to_continue_and_never_switches_the_account(self):
        nodes = parse(node("a@b.c"), node("Yes, continue", clickable=True), node("No, switch account", clickable=True))
        action = check.login_action(nodes)
        self.assertEqual(action[1].text, "Yes, continue")

    def test_captcha_page_is_reported_only_in_the_browser(self):
        page = parse(node("login.tidal.com", rid="url_bar"), node("Please complete the CAPTCHA to continue"))
        self.assertIn("CAPTCHA", check.blocked_message(page))
        blocked = parse(node("login.tidal.com", rid="url_bar"), node("You have been blocked"))
        self.assertIsNotNone(check.blocked_message(blocked))
        app = parse(*tabs([node("Mr. Roboto (not a robot check)")]))
        self.assertIsNone(check.blocked_message(app))
        self.assertIsNone(check.blocked_message(parse(node("login.tidal.com", rid="url_bar"), node("Log In"))))

    def test_text_is_typed_in_pieces_when_it_holds_a_percent_before_s(self):
        self.assertEqual(check.text_chunks("ab%scd"), ["ab", "%", "scd"])
        self.assertEqual(check.text_chunks("100%"), ["100%"])
        self.assertEqual(check.text_chunks("a b"), ["a b"])

    def test_login_file_is_read_and_a_short_file_is_refused_without_its_content(self):
        with tempfile.TemporaryDirectory() as folder:
            path = pathlib.Path(folder) / "login"
            path.write_text("user@example.org\nsecret-password\n")
            self.assertEqual(check.read_login(path), ("user@example.org", "secret-password"))
            path.write_text("user@example.org\n")
            with self.assertRaises(check.SetupError) as caught:
                check.read_login(path)
            self.assertNotIn("user@example.org", str(caught.exception))

    def test_secrets_are_removed_from_printed_text(self):
        with mock.patch.object(check, "SECRETS", ["user@example.org", "secret-password"]):
            self.assertEqual(check.scrub("typed user@example.org and secret-password"), "typed *** and ***")


class Playback(unittest.TestCase):
    def test_session_of_the_app_is_read_and_other_apps_are_ignored(self):
        sessions = check.parse_media_sessions(MEDIA_SESSION, PACKAGE)
        self.assertEqual(len(sessions), 1)
        self.assertEqual((sessions[0].state, sessions[0].position, sessions[0].updated), ("PLAYING", 20802, 359201))
        self.assertIn("Get Lucky (Radio Edit)", sessions[0].description)

    def test_stopped_session_is_read_with_its_state(self):
        dump = MEDIA_SESSION.replace("PLAYING(3), position=20802", "PAUSED(2), position=20802")
        self.assertEqual(check.parse_media_sessions(dump, PACKAGE)[0].state, "PAUSED")

    def test_no_session_of_the_app(self):
        self.assertEqual(check.parse_media_sessions("Sessions Stack - have 0 sessions:\n", PACKAGE), [])

    def test_position_that_stays_is_not_progress(self):
        def sample(position):
            return check.parse_media_sessions(MEDIA_SESSION.replace("position=20802", f"position={position}"), PACKAGE)[0].position

        self.assertGreaterEqual(sample(23000) - sample(20802), check.MINIMUM_PROGRESS_MS)
        self.assertLess(sample(20900) - sample(20802), check.MINIMUM_PROGRESS_MS)


class Files(unittest.TestCase):
    def test_file_list_has_names_sizes_and_times_without_hidden_files(self):
        files = check.parse_file_list(FILES)
        self.assertEqual(len(files), 2)
        self.assertEqual(files["The Example Band - A Song (That's So Long) (Remastered 2009).flac"], (50000000, 1797000133))
        self.assertIn("Daft Punk - Get Lucky | live.flac", files)

    def test_new_and_rewritten_files_are_listed(self):
        before = {"a.flac": (1, 1), "b.flac": (2, 2)}
        after = {"a.flac": (1, 1), "b.flac": (3, 5), "c.flac": (4, 6)}
        self.assertEqual(set(check.changed_files(before, after)), {"b.flac", "c.flac"})
        self.assertEqual(check.changed_files(after, after), {})

    def test_track_choice_skips_used_titles_and_titles_with_a_file(self):
        titles = ["Get Lucky", "Get Lucky (Radio Edit)", "Instant Crush"]
        existing = {"Daft Punk - Get Lucky (Radio Edit).flac"}
        self.assertEqual(check.pick_track(titles, set(), set()), "Get Lucky")
        self.assertEqual(check.pick_track(titles, {"Get Lucky"}, set()), "Get Lucky (Radio Edit)")
        self.assertEqual(check.pick_track(titles, set(), existing), "Instant Crush")
        self.assertIsNone(check.pick_track(titles[:1], {"Get Lucky"}, set()))

    def test_crash_log_lines_name_the_app_only(self):
        log = "12-20 FATAL EXCEPTION: main\n12-20 Process: io.github.yyan115.opentune, PID: 4\n12-20 Process: io.github.yyan115.opentune.debug, PID: 5\nCmdline: io.github.yyan115.opentune\n"
        self.assertEqual(len(check.crash_lines(log, PACKAGE)), 2)
        self.assertEqual(check.crash_lines("", PACKAGE), [])


class Record(unittest.TestCase):
    def test_record_file_is_named_after_the_hash_and_holds_the_checks(self):
        with tempfile.TemporaryDirectory() as folder:
            target = check.write_record(pathlib.Path(folder) / "nested" / "checks", {"sha256": DIGEST, "checks": ["one", "two"], "newVersion": "0.8.4"})
            self.assertEqual(target.name, DIGEST + ".json")
            self.assertEqual(json.loads(target.read_text())["checks"], ["one", "two"])
            self.assertEqual([path.name for path in target.parent.iterdir()], [DIGEST + ".json"])


# A stand-in for adb. Every call is written to calls.log. The properties of an emulator are 1, those of a phone are empty. An install fails, so that
# a run that is allowed to start ends at the first change.
ADB = """#!/usr/bin/env bash
echo "$*" >> "$(dirname "$0")/calls.log"
case "$*" in
  get-state) echo device ;;
  "get-serialno") echo test-device ;;
  "shell getprop ro.boot.qemu") echo "__BOOT__" ;;
  "shell getprop ro.kernel.qemu") echo "__KERNEL__" ;;
  "shell getprop "*) echo value ;;
  uninstall*) echo Success ;;
  install*) echo "Failure [INSTALL_FAILED_TEST]" ;;
  *) echo "unexpected adb call: $*" >&2; exit 1 ;;
esac
"""

SIGNER = """#!/usr/bin/env bash
echo "Signer #1 certificate SHA-256 digest: __DIGEST__"
"""


class Command(unittest.TestCase):
    """The whole script with stand-ins for adb and apksigner. Only the first check needs no device screen."""

    def run_main(self, fingerprint: str, login: str = "user@example.org\nsecret-password\n", boot: str = "1", kernel: str = "", flags: tuple = (),
                 content: bytes = test_app_file_blocks.SIGNED):
        """Runs the script for a new file with [content]. [boot] and [kernel] are the values of ro.boot.qemu and ro.kernel.qemu. Returns the exit code, the output, the error
        output, whether the record folder exists and the calls that reached adb."""
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            for name, body in (("adb", ADB.replace("__BOOT__", boot).replace("__KERNEL__", kernel)), ("apksigner", SIGNER.replace("__DIGEST__", DIGEST))):
                path = root / name
                path.write_text(body)
                path.chmod(path.stat().st_mode | stat.S_IEXEC)
            (root / "new.apk").write_bytes(content)
            (root / "old.apk").write_bytes(b"old")
            (root / "fingerprint").write_text(fingerprint + "\n")
            environment = {"PATH": f"{root}{os.pathsep}{os.environ['PATH']}", "APKSIGNER": str(root / "apksigner")}
            (root / "login").write_text(login)
            environment["OPENTUNE_TEST_LOGIN"] = str(root / "login")
            out, err = io.StringIO(), io.StringIO()
            with mock.patch.dict(os.environ, environment), mock.patch.object(check, "SECRETS", []):
                with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
                    code = check.main([*flags, "--certificate-file", str(root / "fingerprint"), "--record-folder", str(root / "records"),
                                       str(root / "new.apk"), str(root / "old.apk")])
            calls = (root / "calls.log").read_text().splitlines() if (root / "calls.log").exists() else []
            return code, out.getvalue(), err.getvalue(), (root / "records").exists(), calls

    def test_wrong_certificate_fails_names_the_check_and_writes_no_record(self):
        code, out, err, records, _ = self.run_main(OTHER)
        self.assertEqual(code, 1)
        self.assertIn("FAILED: the new file is signed with the release certificate", err)
        self.assertIn(OTHER, err)
        self.assertFalse(records)
        self.assertNotIn("secret-password", out + err)

    def test_a_block_beside_the_signatures_fails_before_the_device_is_changed(self):
        for content, reason in ((test_app_file_blocks.apk([(0x7109871A, b"signature"), (0x504B4453, b"list")]), "encrypted for Google"), (b"new", "the file is no APK")):
            code, _, err, records, calls = self.run_main(DIGEST, content=content)
            self.assertEqual(1, code)
            self.assertIn("FAILED: the new file holds no block beside its signatures", err)
            self.assertIn(reason, err)
            self.assertFalse(records)
            self.assertEqual([], self.changes(calls))

    def changes(self, calls):
        return [call for call in calls if call.startswith(("install", "uninstall"))]

    def test_device_that_is_not_an_emulator_is_refused_before_any_change(self):
        code, out, err, records, calls = self.run_main(DIGEST, boot="", kernel="")
        self.assertEqual(code, 2)
        self.assertIn("not an emulator", err)
        self.assertIn("--real-device", err)
        self.assertEqual(self.changes(calls), [])
        self.assertFalse(records)
        self.assertNotIn("secret-password", out + err)

    def test_flag_allows_a_device_that_is_not_an_emulator(self):
        code, out, err, records, calls = self.run_main(DIGEST, boot="", kernel="", flags=("--real-device",))
        self.assertEqual(code, 1)
        self.assertIn("FAILED: the previous version signs in", err)
        self.assertEqual(self.changes(calls)[0], "uninstall io.github.yyan115.opentune")

    def test_emulator_runs_as_before_with_either_property(self):
        for boot, kernel in (("1", ""), ("", "1")):
            code, out, err, records, calls = self.run_main(DIGEST, boot=boot, kernel=kernel)
            self.assertEqual(code, 1, err)
            self.assertIn("FAILED: the previous version signs in", err)
            self.assertEqual(self.changes(calls)[0], "uninstall io.github.yyan115.opentune")

    def test_missing_login_variable_stops_the_run(self):
        with mock.patch.dict(os.environ, {}, clear=False):
            os.environ.pop("OPENTUNE_TEST_LOGIN", None)
            err = io.StringIO()
            with contextlib.redirect_stderr(err):
                code = check.main(["new.apk", "old.apk"])
        self.assertEqual(code, 2)
        self.assertIn("OPENTUNE_TEST_LOGIN", err.getvalue())


if __name__ == "__main__":
    unittest.main()
