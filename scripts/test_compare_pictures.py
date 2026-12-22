import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parent / "compare_pictures.py"


def draw(folder: pathlib.Path, pictures: dict[str, bytes]) -> None:
    for name, content in pictures.items():
        path = folder / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(content)


class ComparePictures(unittest.TestCase):
    """The job of the picture tests draws the screens of the base and of the head and lists what differs. A reviewer reads the list, so a changed, an
    added and a removed picture each have to show, and a change alone has to leave the exit code at 0. A picture that the same code draws in two
    ways is no change, and it fails the run of the code that draws it."""

    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        self.base = self.folder / "base"
        self.head = self.folder / "head"

    def run_script(self, *extra: str):
        return subprocess.run([sys.executable, "-I", str(SCRIPT), str(self.base), str(self.head), *extra], capture_output=True, text=True)

    def test_a_changed_an_added_and_a_removed_picture_are_listed_and_the_run_does_not_fail(self):
        draw(self.base, {"Search/a.png": b"1", "Search/b.png": b"1", "Queue/gone.png": b"1", "Queue/same.png": b"1"})
        draw(self.head, {"Search/a.png": b"2", "Search/b.png": b"1", "Queue/new.png": b"1", "Queue/same.png": b"1"})
        done = self.run_script()
        self.assertEqual(done.returncode, 0, done.stderr)
        self.assertIn("| Changed | 1 |", done.stdout)
        self.assertIn("| Added | 1 |", done.stdout)
        self.assertIn("| Removed | 1 |", done.stdout)
        self.assertIn("| Unchanged | 2 |", done.stdout)
        self.assertIn("**Changed, Search** (1)", done.stdout)
        self.assertIn("- a.png", done.stdout)
        self.assertIn("- new.png", done.stdout)
        self.assertIn("- gone.png", done.stdout)

    def test_the_same_pictures_differ_in_nothing(self):
        draw(self.base, {"Search/a.png": b"1"})
        draw(self.head, {"Search/a.png": b"1"})
        done = self.run_script()
        self.assertEqual(done.returncode, 0, done.stderr)
        self.assertIn("No picture differs.", done.stdout)

    def test_a_base_without_pictures_has_nothing_to_compare_with(self):
        draw(self.head, {"Search/a.png": b"1"})
        done = self.run_script()
        self.assertEqual(done.returncode, 0, done.stderr)
        self.assertIn("nothing to compare with", done.stdout)

    def test_a_long_list_is_cut_and_says_how_many_more(self):
        draw(self.base, {f"Search/{i}.png": b"1" for i in range(50)})
        draw(self.head, {f"Search/{i}.png": b"2" for i in range(50)})
        self.assertIn("- and 10 more", self.run_script().stdout)

    def test_both_sides_of_a_changed_picture_are_kept_and_the_others_are_not(self):
        draw(self.base, {"Search/a.png": b"base", "Search/b.png": b"1"})
        draw(self.head, {"Search/a.png": b"head", "Search/b.png": b"1"})
        kept = self.folder / "kept"
        self.assertEqual(self.run_script("--changed", str(kept)).returncode, 0)
        self.assertEqual(b"base", (kept / "base" / "Search" / "a.png").read_bytes())
        self.assertEqual(b"head", (kept / "head" / "Search" / "a.png").read_bytes())
        self.assertFalse((kept / "head" / "Search" / "b.png").exists())

    def test_no_picture_is_left_out_of_the_comparison(self):
        draw(self.base, {"DebugLogPage/loaded--dark.png": b"1", "DebugLogPage/loading--dark.png": b"1"})
        draw(self.head, {"DebugLogPage/loaded--dark.png": b"2", "DebugLogPage/loading--dark.png": b"2"})
        self.assertIn("| Changed | 2 |", self.run_script().stdout)

    def again(self, side: str, pictures: dict[str, bytes]) -> tuple[str, str]:
        draw(self.folder / f"{side}-again", pictures)
        return f"--{side}-again", str(self.folder / f"{side}-again")

    def test_a_picture_that_the_head_draws_in_two_ways_fails_the_run(self):
        draw(self.base, {"Statistics/a.png": b"list", "Search/b.png": b"1"})
        draw(self.head, {"Statistics/a.png": b"spinner", "Search/b.png": b"1"})
        done = self.run_script(*self.again("head", {"Statistics/a.png": b"list"}), *self.again("base", {"Statistics/a.png": b"list"}))
        self.assertEqual(done.returncode, 1)
        self.assertIn("| Not the same twice | 1 |", done.stdout)
        self.assertIn("**Not the same twice, Statistics** (1)", done.stdout)
        self.assertIn("| Changed | 0 |", done.stdout)
        self.assertIn("::error::1 pictures are not the same", done.stderr)

    def test_a_new_picture_that_is_drawn_in_two_ways_fails_the_run(self):
        draw(self.base, {"Search/b.png": b"1"})
        draw(self.head, {"Statistics/a.png": b"spinner", "Search/b.png": b"1"})
        done = self.run_script(*self.again("head", {"Statistics/a.png": b"list"}))
        self.assertEqual(done.returncode, 1)
        self.assertIn("| Added | 0 |", done.stdout)

    def test_a_picture_that_the_second_drawing_does_not_hold_fails_the_run(self):
        draw(self.base, {"Search/a.png": b"1", "Search/b.png": b"1"})
        draw(self.head, {"Search/a.png": b"2", "Search/b.png": b"1"})
        done = self.run_script(*self.again("head", {"Search/b.png": b"1"}))
        self.assertEqual(done.returncode, 1)
        self.assertIn("**Not the same twice, Search** (1)", done.stdout)

    def test_a_change_that_is_the_same_twice_is_a_change(self):
        draw(self.base, {"Search/a.png": b"old"})
        draw(self.head, {"Search/a.png": b"new"})
        done = self.run_script(*self.again("head", {"Search/a.png": b"new"}), *self.again("base", {"Search/a.png": b"old"}))
        self.assertEqual(done.returncode, 0, done.stderr)
        self.assertIn("| Changed | 1 |", done.stdout)
        self.assertIn("| Not the same twice | 0 |", done.stdout)

    def test_a_picture_that_only_the_base_draws_in_two_ways_is_named_and_is_no_change(self):
        draw(self.base, {"Statistics/a.png": b"spinner"})
        draw(self.head, {"Statistics/a.png": b"list"})
        done = self.run_script(*self.again("head", {"Statistics/a.png": b"list"}), *self.again("base", {"Statistics/a.png": b"list"}))
        self.assertEqual(done.returncode, 0, done.stderr)
        self.assertIn("| Changed | 0 |", done.stdout)
        self.assertIn("| Unchanged | 1 |", done.stdout)
        self.assertIn("**Not the same twice in the base, Statistics** (1)", done.stdout)

    def test_the_screens_with_the_fewest_differences_are_drawn_again_and_the_rest_is_named(self):
        draw(self.base, {"Theme/a.png": b"1", "Theme/b.png": b"1", "Statistics/a.png": b"1", "Same/a.png": b"1", "Gone/a.png": b"1"})
        draw(self.head, {"Theme/a.png": b"2", "Theme/b.png": b"2", "Statistics/a.png": b"2", "Same/a.png": b"1", "New/a.png": b"1"})
        done = self.run_script("--screens-to-draw-again", "2")
        self.assertEqual((0, "New,Statistics\n"), (done.returncode, done.stdout))
        self.assertIn("drawn once: Theme", done.stderr)

    def test_no_screen_is_drawn_again_when_nothing_differs_or_the_base_is_empty(self):
        draw(self.head, {"Search/a.png": b"1"})
        self.assertEqual("\n", self.run_script("--screens-to-draw-again", "2").stdout)
        draw(self.base, {"Search/a.png": b"1"})
        self.assertEqual("\n", self.run_script("--screens-to-draw-again", "2").stdout)

    def test_two_drawings_of_the_same_code_fail_for_every_difference(self):
        draw(self.base, {"Search/a.png": b"1", "Search/b.png": b"1"})
        draw(self.head, {"Search/a.png": b"1", "Search/b.png": b"1"})
        self.assertEqual(0, self.run_script("--same-code").returncode)
        draw(self.head, {"Search/b.png": b"2"})
        done = self.run_script("--same-code")
        self.assertEqual(1, done.returncode)
        self.assertIn("**Not the same twice, Search** (1)", done.stdout)
        draw(self.head, {"Search/b.png": b"1", "Search/c.png": b"1"})
        self.assertEqual(1, self.run_script("--same-code").returncode)

    def test_a_first_drawing_without_pictures_is_not_the_same(self):
        draw(self.head, {})
        self.head.mkdir()
        self.assertEqual(1, self.run_script("--same-code").returncode)

    def test_a_head_without_pictures_is_a_wrong_call(self):
        done = self.run_script()
        self.assertEqual(done.returncode, 2)


if __name__ == "__main__":
    unittest.main()
