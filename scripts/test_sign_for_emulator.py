import os
import pathlib
import shutil
import stat
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).with_name("sign_for_emulator.sh")

# Stand-ins for the tools of the Android SDK. Each writes its arguments to a file, and the aligner and the signer write the file that they were asked for.
ZIPALIGN = """#!/usr/bin/env bash
echo "zipalign $*" >> "$FAKE/calls.log"
cp "$4" "$5"
"""
APKSIGNER = """#!/usr/bin/env bash
echo "apksigner $*" >> "$FAKE/calls.log"
[ -f "$FAKE/signer-fails" ] && exit 1
if [ "$1" = sign ]; then
  while [ "$#" -gt 0 ]; do [ "$1" = --out ] && cp "${@: -1}" "$2"; shift; done
fi
"""


class SignForEmulator(unittest.TestCase):
    """The release app of the build gets a key of the checks, and nothing else about it changes."""

    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        for version in ("34.0.0", "36.0.0", "9.0.0"):
            for name, body in (("zipalign", ZIPALIGN), ("apksigner", APKSIGNER)):
                tool = self.folder / "sdk" / "build-tools" / version / name
                tool.parent.mkdir(parents=True, exist_ok=True)
                tool.write_text(body.replace("zipalign ", f"zipalign {version} ").replace("apksigner ", f"apksigner {version} "), encoding="utf-8")
                tool.chmod(tool.stat().st_mode | stat.S_IEXEC)
        (self.folder / "release.apk").write_bytes(b"release app")

    def run_script(self, *arguments: str, **environment: str):
        arguments = arguments or (str(self.folder / "release.apk"), str(self.folder / "signed.apk"))
        env = {k: v for k, v in os.environ.items() if not k.startswith("OPENTUNE_")}
        env.update({"ANDROID_HOME": str(self.folder / "sdk"), "HOME": str(self.folder / "home"), "FAKE": str(self.folder), **environment})
        return subprocess.run([str(SCRIPT), *arguments], capture_output=True, text=True, env=env)

    def calls(self) -> list[str]:
        return (self.folder / "calls.log").read_text(encoding="utf-8").splitlines() if (self.folder / "calls.log").exists() else []

    def test_the_key_of_the_preview_app_signs_the_aligned_app_and_the_signature_is_checked(self):
        key = self.folder / "preview.p12"
        key.write_text("key", encoding="utf-8")
        done = self.run_script(OPENTUNE_PREVIEW_KEYSTORE=str(key), OPENTUNE_PREVIEW_STORE_PASSWORD="secret-password")
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        calls = self.calls()
        # The newest build tools are used, and the order of the numbers is the order of the versions: 36.0.0 comes after 9.0.0.
        self.assertTrue(calls[0].startswith("zipalign 36.0.0 -f -p 4 " + str(self.folder / "release.apk")), calls)
        self.assertRegex(calls[1], rf"^apksigner 36\.0\.0 sign --ks {key} --ks-key-alias preview --ks-pass env:OPENTUNE_PREVIEW_STORE_PASSWORD --out {self.folder}/signed\.apk ")
        self.assertEqual(f"apksigner 36.0.0 verify {self.folder}/signed.apk", calls[2])
        self.assertEqual(b"release app", (self.folder / "signed.apk").read_bytes())
        self.assertNotIn("secret-password", done.stdout + done.stderr + "".join(calls))
        self.assertIn("Signing with the key of the preview app.", done.stdout)

    def test_the_alias_of_the_preview_key_can_be_named(self):
        key = self.folder / "preview.p12"
        key.write_text("key", encoding="utf-8")
        self.run_script(OPENTUNE_PREVIEW_KEYSTORE=str(key), OPENTUNE_PREVIEW_KEY_ALIAS="other", OPENTUNE_PREVIEW_STORE_PASSWORD="x")
        self.assertIn("--ks-key-alias other ", self.calls()[1])

    def test_a_run_without_the_key_signs_with_the_debug_key(self):
        done = self.run_script()
        self.assertEqual(0, done.returncode, done.stdout + done.stderr)
        self.assertIn(f"--ks {self.folder}/home/.android/debug.keystore --ks-key-alias androiddebugkey --ks-pass pass:android", self.calls()[1])
        self.assertIn("Signing with the debug key", done.stdout)

    def test_a_key_that_is_named_but_missing_falls_back_to_the_debug_key(self):
        done = self.run_script(OPENTUNE_PREVIEW_KEYSTORE=str(self.folder / "gone.p12"), OPENTUNE_PREVIEW_STORE_PASSWORD="x")
        self.assertEqual(0, done.returncode)
        self.assertIn("androiddebugkey", self.calls()[1])

    def test_a_missing_release_app_fails_with_its_name(self):
        done = self.run_script(str(self.folder / "none.apk"), str(self.folder / "signed.apk"))
        self.assertEqual(1, done.returncode)
        self.assertIn(f"::error::The release app {self.folder}/none.apk is missing.", done.stdout)
        self.assertEqual([], self.calls())

    def test_a_signature_that_fails_fails_the_script_and_leaves_no_signed_app_unchecked(self):
        (self.folder / "signer-fails").write_text("", encoding="utf-8")
        done = self.run_script()
        self.assertEqual(1, done.returncode)
        self.assertNotIn("is signed", done.stdout)

    def test_wrong_arguments_are_refused(self):
        self.assertEqual(2, self.run_script("only-one.apk").returncode)

    def test_the_script_needs_the_sdk(self):
        done = subprocess.run([str(SCRIPT), str(self.folder / "release.apk"), str(self.folder / "signed.apk")], capture_output=True, text=True,
                              env={k: v for k, v in os.environ.items() if k not in ("ANDROID_HOME", "FAKE")})
        self.assertNotEqual(0, done.returncode)
        self.assertIn("Set ANDROID_HOME", done.stderr)


if __name__ == "__main__":
    unittest.main()
