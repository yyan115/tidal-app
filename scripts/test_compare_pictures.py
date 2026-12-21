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
    added and a removed picture each have to show, and a difference alone has to leave the exit code at 0."""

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

    def test_pictures_of_the_data_of_the_machine_are_left_out(self):
        draw(self.base, {"DebugLogPage/of-this-device--dark.png": b"1", "DebugLogPage/loading--dark.png": b"1"})
        draw(self.head, {"DebugLogPage/of-this-device--dark.png": b"2", "DebugLogPage/loading--dark.png": b"1"})
        self.assertIn("No picture differs.", self.run_script().stdout)

    def test_a_head_without_pictures_is_a_wrong_call(self):
        done = self.run_script()
        self.assertEqual(done.returncode, 2)


if __name__ == "__main__":
    unittest.main()
