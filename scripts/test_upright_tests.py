import pathlib
import re
import unittest

import yaml

import upright_tests

ROOT = pathlib.Path(__file__).resolve().parent.parent
TESTS = ROOT / "app" / "src" / "androidTest" / "kotlin" / "io" / "github" / "yyan115" / "opentune"


class UprightTests(unittest.TestCase):
    """The list of the device tests that a run on a device on its side leaves out."""

    def test_every_row_names_a_test_that_is_there_once(self):
        names = [test for test, _, _ in upright_tests.read()]
        self.assertEqual(sorted(set(names)), names)
        for name in names:
            group, test = name.split("#")
            self.assertRegex((TESTS / f"{group}.kt").read_text(encoding="utf-8"), rf"@Test fun {test}\(\)", name)

    def test_the_number_that_may_only_go_down_is_the_number_of_the_rows(self):
        counted = re.findall(r"^# rows\t(\d+)$", upright_tests.TABLE.read_text(encoding="utf-8"), re.M)
        self.assertEqual([str(len(upright_tests.read()))], counted)

    def test_a_phone_leaves_out_more_than_a_tablet(self):
        phone, tablet = upright_tests.left_out("1080x2400@420"), upright_tests.left_out("1600x2560@320")
        self.assertEqual(len(upright_tests.read()), len(phone))
        self.assertLess(set(tablet), set(phone))
        self.assertTrue(all(name.startswith("io.github.yyan115.opentune.") for name in phone))

    def test_the_night_runs_both_parts_on_the_phone_and_the_tablet_of_the_upright_nights(self):
        jobs = yaml.safe_load((ROOT / ".github" / "workflows" / "nightly.yml").read_text(encoding="utf-8"))["jobs"]
        job = jobs["device-on-its-side"]
        self.assertEqual([1, 2], job["strategy"]["matrix"]["part"])
        step = next(step for step in job["steps"] if step.get("uses") == "./.github/actions/run-on-emulator")
        sizes = re.findall(r"'(\d+)x(\d+)@(\d+)'", step["env"]["SCREEN"])
        self.assertTrue(step["env"]["SCREEN"].startswith("${{ matrix.device == 'phone' && "))
        upright = {screen["name"]: screen for screen in jobs["device"]["strategy"]["matrix"]["screen"]}
        for name, (width, height, density) in zip(("phone", "tablet"), sizes, strict=True):
            self.assertGreater(int(width), int(height))
            self.assertEqual(upright[name], {"name": name, "size": f"{height}x{width}", "density": int(density)})
        for name in ("last-times", "budgets"):
            self.assertIn("device-on-its-side", jobs[name]["needs"])


if __name__ == "__main__":
    unittest.main()
