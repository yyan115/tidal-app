import os
import pathlib
import stat
import subprocess
import tempfile
import time
import unittest

import yaml

SCRIPT = pathlib.Path(__file__).with_name("close_notices.sh")
WORKFLOWS = pathlib.Path(__file__).resolve().parent.parent / ".github" / "workflows"
ACTION = "./.github/actions/run-on-emulator"
SYSTEM_UI = "Application Not Responding: com.android.systemui"
CLOSE = "shell am broadcast --receiver-foreground -a android.intent.action.CLOSE_SYSTEM_DIALOGS"


class CloseNotices(unittest.TestCase):
    """The script closes the notices of apps that stopped or did not answer before the tests, whichever app they are of."""

    def run_script(self, *shown: str, setting: str = "1", goes_with: str = "am broadcast", hangs: bool = False):
        """Runs the script with a fake adb. [shown] are the notices on the screen, and they go with the first command that holds [goes_with]."""
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            (root / "windows").write_text("".join(f"  Window #{number} Window{{a1 u0 {title}}}:\n    isVisible=true\n" for number, title in enumerate(shown)),
                                          encoding="utf-8")
            adb = root / "adb"
            adb.write_text(f"""#!/usr/bin/env bash
echo "$*" >> {root}/calls.log
case "$*" in
  "shell settings get global hide_error_dialogs") echo "{setting}" ;;
  "shell dumpsys window windows")
    cat {root}/windows
    echo "  Window #9 Window{{b2 u0 com.example/com.example.Main}}:" ;;
  *"{goes_with}"*) : > {root}/windows ;;
  *broadcast*) [ "{hangs}" = False ] || exec sleep 60 ;;
esac
""", encoding="utf-8")
            adb.chmod(adb.stat().st_mode | stat.S_IEXEC)
            done = subprocess.run(["bash", str(SCRIPT)], capture_output=True, text=True, timeout=50,
                                  env={**os.environ, "PATH": f"{root}:{os.environ['PATH']}", "NOTICE_ATTEMPTS": "3", "NOTICE_WAIT_SECONDS": "0",
                                       "NOTICE_REQUEST_SECONDS": "1"})
            calls = (root / "calls.log").read_text(encoding="utf-8").splitlines()
            return done.returncode, done.stdout, [call for call in calls if "broadcast" in call or "force-stop" in call]

    def test_a_screen_without_a_notice_is_left_alone(self):
        code, output, calls = self.run_script()
        self.assertEqual((0, []), (code, calls))
        self.assertIn("No notice of an app", output)

    def test_every_notice_is_closed_and_named(self):
        code, output, calls = self.run_script(SYSTEM_UI, "Application Error: com.google.android.gms")
        self.assertEqual((0, [CLOSE]), (code, calls))
        self.assertIn(SYSTEM_UI, output)
        self.assertIn("Application Error: com.google.android.gms", output)

    def test_the_app_of_a_notice_that_android_does_not_close_is_stopped(self):
        # Android 10 closes the notice of an app that does not answer in this way only.
        code, output, calls = self.run_script("Application Not Responding: com.example:second", goes_with="force-stop")
        self.assertEqual((0, [CLOSE, "shell am force-stop com.example"]), (code, calls))
        self.assertIn("Closed the notices", output)

    def test_an_app_that_holds_the_request_is_stopped_at_the_limit_of_the_request(self):
        # The request waited for an app that did not answer for more than twenty minutes on Android 13.
        began = time.monotonic()
        code, _, calls = self.run_script(SYSTEM_UI, goes_with="force-stop", hangs=True)
        self.assertEqual((0, [CLOSE, "shell am force-stop com.android.systemui"]), (code, calls))
        self.assertLess(time.monotonic() - began, 20)

    def test_a_notice_that_stays_fails_the_run_and_is_named(self):
        code, output, calls = self.run_script(SYSTEM_UI, goes_with="nothing closes it")
        self.assertEqual(1, code)
        self.assertEqual([CLOSE] + ["shell am force-stop com.android.systemui"] * 2, calls)
        self.assertIn(f"::error::A notice of Android stays on the screen: {SYSTEM_UI}.", output)

    def test_the_run_fails_when_android_would_show_the_next_notice(self):
        self.assertEqual(1, self.run_script(setting="0")[0])
        self.assertEqual(1, self.run_script(setting="null")[0])

    def test_every_device_job_hides_the_notices_and_closes_the_ones_that_are_there(self):
        jobs = 0
        for path in sorted(WORKFLOWS.glob("*.yml")):
            for key, job in yaml.safe_load(path.read_text(encoding="utf-8"))["jobs"].items():
                for step in (step for step in job.get("steps") or [] if step.get("uses") == ACTION):
                    jobs += 1
                    script = step["with"]["script"]
                    order = [script.find(part) for part in ("hide_error_dialogs 1", "scripts/prepare_emulator.sh", "scripts/close_notices.sh",
                                                            "touch build-log/emulator-ready")]
                    self.assertNotIn(-1, order, f"{path.name}:{key} lets a notice stay")
                    self.assertEqual(sorted(order), order, f"{path.name}:{key} does the steps in another order")
                    self.assertRegex(script, r"scripts/limit\.sh \d+ \"[^\"]+\" scripts/close_notices\.sh", f"{path.name}:{key} has no limit")
        self.assertGreaterEqual(jobs, 3)


if __name__ == "__main__":
    unittest.main()
