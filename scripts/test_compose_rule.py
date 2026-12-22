"""Every Compose test makes its rule with the functions of androidx.compose.ui.test.junit4.v2.

With the earlier functions of the same names, an effect that reads in the background continues on the thread of the read, where the app continues on the
main thread. Two threads then work on the same screen, and now and then a test ended with "Detected multithreaded access to SnapshotStateObserver".
EffectsOnMainThreadTest shows the difference on a device. This test fails when a test makes an earlier rule again, or runs its screen without a rule
through the earlier runComposeUiTest."""
import pathlib
import re
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
EARLIER = re.compile(r"androidx\.compose\.ui\.test\.(junit4\.(\*|create\w*ComposeRule)|run\w*ComposeUiTest)")
CURRENT = re.compile(r"androidx\.compose\.ui\.test\.junit4\.v2\.create\w*ComposeRule")


def files_with(pattern: re.Pattern) -> list[str]:
    return sorted(
        str(path.relative_to(ROOT))
        for path in (ROOT / "app" / "src").rglob("*.kt")
        if pattern.search(path.read_text(encoding="utf-8"))
    )


class ComposeRule(unittest.TestCase):
    def test_no_test_makes_an_earlier_rule(self):
        self.assertEqual([], files_with(EARLIER), "Import the rule from androidx.compose.ui.test.junit4.v2")

    def test_the_tests_make_the_current_rule(self):
        self.assertTrue(files_with(CURRENT), "No Compose test was found: correct the folder or the name of the rule")

    def test_the_pattern_finds_an_earlier_rule(self):
        for name in ("createComposeRule", "createAndroidComposeRule", "createEmptyComposeRule", "*"):
            self.assertTrue(EARLIER.search(f"import androidx.compose.ui.test.junit4.{name}"), name)
        for name in ("runComposeUiTest", "runAndroidComposeUiTest", "runEmptyComposeUiTest"):
            self.assertTrue(EARLIER.search(f"import androidx.compose.ui.test.{name}"), name)
            self.assertFalse(EARLIER.search(f"import androidx.compose.ui.test.v2.{name}"), name)
        self.assertFalse(EARLIER.search("import androidx.compose.ui.test.junit4.v2.createComposeRule"))
        self.assertFalse(EARLIER.search("import androidx.compose.ui.test.junit4.ComposeTestRule"))


if __name__ == "__main__":
    unittest.main()
