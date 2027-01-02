import pathlib
import re
import tempfile
import unittest

import compare_screens

RENDER = ("AppDialog", "default", "dark", "1.0", "normal", "Ltr")


def side(*elements: tuple[str, str, float, float, float, float], render: tuple[str, ...] = RENDER) -> dict:
    return {render: {way: (name, tuple(numbers)) for way, name, *numbers in elements}}


class CompareScreens(unittest.TestCase):
    """The screens of a phone and of the build machine are the same, or the difference has a reason."""

    PHONE = side(("0", "", 0, 0, 393, 852), ("0.0", "Save", 24, 700, 120, 48))

    def problems(self, build: dict, reasons: dict | None = None) -> list[str]:
        return compare_screens.problems(self.PHONE, build, reasons or {})

    def test_the_same_places_are_no_problem_and_neither_is_one_dp(self):
        self.assertEqual([], self.problems(self.PHONE))
        self.assertEqual([], self.problems(side(("0", "", 0, 0, 393, 852), ("0.0", "Save", 24, 701, 119, 48))))

    def test_an_element_that_is_wider_in_the_picture_is_named_with_both_sizes(self):
        said = self.problems(side(("0", "", 0, 0, 393, 852), ("0.0", "Save", 24, 700, 160, 48)))
        self.assertEqual(["AppDialog, Save: width 160 and not 120 dp (default, dark, 1.0, normal, Ltr), in 1 renders"], said)

    def test_an_element_that_one_side_lacks_or_that_says_something_else_is_named(self):
        self.assertIn("only on the phone", self.problems(side(("0", "", 0, 0, 393, 852)))[0])
        self.assertIn('says "Send"', self.problems(side(("0", "", 0, 0, 393, 852), ("0.0", "Send", 24, 700, 120, 48)))[0])

    def test_a_screen_that_only_one_side_drew_and_a_comparison_of_nothing_are_problems(self):
        other = side(("0", "", 0, 0, 393, 852), render=("HomeScreen", *RENDER[1:]))
        self.assertEqual(["HomeScreen, [default]: drawn on one side only, in 1 renders"], self.problems({**self.PHONE, **other}))
        self.assertEqual(1, len(self.problems({})))

    def test_a_reason_covers_its_element_and_fails_once_it_is_not_needed(self):
        wider = side(("0", "", 0, 0, 393, 852), ("0.0", "Save", 24, 700, 160, 48))
        reasons = {("AppDialog", "Save"): "The reason"}
        self.assertEqual([], self.problems(wider, reasons))
        self.assertIn("Take the row out", self.problems(self.PHONE, reasons)[0])

    def test_the_lines_of_a_file_are_read_by_their_render(self):
        with tempfile.TemporaryDirectory() as folder:
            pathlib.Path(folder, "places.tsv").write_text("#\t" + "\t".join(RENDER) + "\n0\t\t0.00\t0.00\t393.00\t852.00\n0.0\tSave\t24.00\t700.00\t120.00\t48.00\n")
            self.assertEqual(self.PHONE, compare_screens.read(pathlib.Path(folder)))

    def test_every_row_of_the_list_has_a_reason_and_the_number_that_may_only_go_down_is_right(self):
        text = compare_screens.KNOWN.read_text(encoding="utf-8")
        self.assertEqual([str(len(compare_screens.known(text)))], re.findall(r"^# rows\t(\d+)$", text, re.M))


if __name__ == "__main__":
    unittest.main()
