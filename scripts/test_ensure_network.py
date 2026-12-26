import os
import pathlib
import shutil
import stat
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).with_name("ensure_network.sh")
WORKFLOWS = pathlib.Path(__file__).resolve().parent.parent / ".github" / "workflows"

# A stand-in for adb with an emulator that has Wi-Fi and mobile data. A network is validated when the check of the network was switched off
# before the network connected. Each line also says that the network was validated once, which is not the same.
ADB = r"""#!/usr/bin/env bash
root="$(dirname "$0")"
echo "$*" >> "$root/calls.log"
line() {  # the name of the transport, the file with the mode that the network connected with
  local capabilities="INTERNET&NOT_RESTRICTED&TRUSTED"
  [ "$(cat "$root/$2")" = 0 ] && capabilities="$capabilities&VALIDATED&NOT_ROAMING"
  echo "  NetworkAgentInfo{network{1} Score(Policies : EVER_EVALUATED&EVER_VALIDATED) nc{[ Transports: $1 Capabilities: $capabilities LinkUpBandwidth>=1]}}"
}
case "$*" in
  "shell settings put global captive_portal_mode 0") echo 0 > "$root/mode" ;;
  "shell svc wifi disable") rm -f "$root/wifi" ;;
  "shell svc data disable") rm -f "$root/data" ;;
  "shell svc wifi enable") [ "__WIFI__" = itself ] && cp "$root/mode" "$root/wifi" ;;
  "shell svc data enable") [ "__DATA__" = yes ] && cp "$root/mode" "$root/data" ;;
  "shell cmd wifi connect-network AndroidWifi open") [ "__WIFI__" = name ] && cp "$root/mode" "$root/wifi" ;;
  "shell dumpsys connectivity")
    echo "Current Networks:"
    [ -f "$root/data" ] && line CELLULAR data
    [ -f "$root/wifi" ] && line WIFI wifi ;;
esac
exit 0
"""


class EnsureNetwork(unittest.TestCase):
    """The emulator gets networks that Android has validated before the device tests start, or the run stops."""

    def run_script(self, wifi: str = "itself", data: str = "yes"):
        """Runs the script. [wifi] says how the Wi-Fi comes back: by 'itself', by its 'name', or 'never'. [data] says whether mobile data comes back."""
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            shutil.copy(SCRIPT, root / "ensure_network.sh")
            adb = root / "adb"
            adb.write_text(ADB.replace("__WIFI__", wifi).replace("__DATA__", data), encoding="utf-8")
            adb.chmod(adb.stat().st_mode | stat.S_IEXEC)
            # The emulator starts with both networks, which connected while the check was on and did not pass it.
            for name in ("mode", "wifi", "data"):
                (root / name).write_text("1\n", encoding="utf-8")
            done = subprocess.run(["bash", "ensure_network.sh"], cwd=root, capture_output=True, text=True,
                                  env={**os.environ, "PATH": f"{root}:{os.environ['PATH']}", "WAIT_SECONDS": "0", "WAIT_ATTEMPTS": "3"})
            return done.returncode, (root / "calls.log").read_text(encoding="utf-8").splitlines(), done.stdout

    def test_the_check_is_switched_off_before_the_networks_connect_again(self):
        code, calls, output = self.run_script()
        self.assertEqual(0, code)
        off = calls.index("shell settings put global captive_portal_mode 0")
        self.assertLess(off, calls.index("shell svc wifi enable"))
        self.assertLess(off, calls.index("shell svc data enable"))
        self.assertIn("Transports: WIFI", output); self.assertIn("Transports: CELLULAR", output)

    def test_the_networks_are_disconnected_before_they_are_connected(self):
        _, calls, _ = self.run_script()
        for kind in ("wifi", "data"):
            self.assertLess(calls.index(f"shell svc {kind} disable"), calls.index(f"shell svc {kind} enable"))

    def test_mobile_data_connects_after_wifi_so_that_android_never_changes_from_one_to_the_other(self):
        # Android gives a network that it used before up after 30 seconds, and WorkManager on Android 10 then stops the download of a test.
        _, calls, _ = self.run_script()
        wifi, data = calls.index("shell svc wifi enable"), calls.index("shell svc data enable")
        self.assertIn("shell dumpsys connectivity", calls[wifi:data], "Wi-Fi was not looked at before mobile data was switched on")

    def test_wifi_alone_is_enough(self):
        code, _, output = self.run_script(data="no")
        self.assertEqual(0, code)
        self.assertIn("Transports: WIFI", output); self.assertNotIn("Transports: CELLULAR", output)

    def test_a_wifi_that_does_not_come_back_by_itself_is_joined_by_its_name(self):
        code, calls, output = self.run_script(wifi="name")
        self.assertEqual(0, code)
        self.assertIn("shell cmd wifi connect-network AndroidWifi open", calls)
        self.assertIn("Transports: WIFI", output)

    def test_a_wifi_that_comes_back_by_itself_is_not_joined_by_its_name(self):
        _, calls, _ = self.run_script()
        self.assertNotIn("shell cmd wifi connect-network AndroidWifi open", calls)

    def test_mobile_data_alone_is_enough(self):
        code, _, output = self.run_script(wifi="never")
        self.assertEqual(0, code)
        self.assertIn("Transports: CELLULAR", output); self.assertNotIn("Transports: WIFI", output)

    def test_no_validated_network_stops_the_run(self):
        code, _, output = self.run_script(wifi="never", data="no")
        self.assertNotEqual(0, code)
        self.assertIn("no validated network", output)

    def test_a_network_that_was_validated_once_does_not_count(self):
        # The stand-in writes "validated once" on every line, and here no network connects again with the check switched off.
        code, _, _ = self.run_script(wifi="never", data="no")
        self.assertNotEqual(0, code)

    def test_the_wait_is_limited(self):
        _, calls, _ = self.run_script(wifi="never", data="no")
        self.assertLess(calls.count("shell dumpsys connectivity"), 20)

    def test_every_device_job_makes_sure_of_the_network_before_the_tests(self):
        for name in ("check.yml", "nightly.yml"):
            text = (WORKFLOWS / name).read_text(encoding="utf-8")
            self.assertIn("scripts/ensure_network.sh", text, name)
            self.assertLess(text.index("scripts/ensure_network.sh"), text.index("scripts/run_device_tests.sh"), name)


if __name__ == "__main__":
    unittest.main()
