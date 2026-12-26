import json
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
    added and a removed picture each have to show, and each fails the run unless the pull request names its screen. A picture that the same code
    draws in two ways is no change, and it fails the run of the code that draws it."""

    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        self.base = self.folder / "base"
        self.head = self.folder / "head"
        self.named = self.folder / "picture-changes.json"
        self.name([{"branch": "new-look", "screens": ["*"], "reason": "A new theme"}])

    def name(self, changes: list) -> None:
        self.named.write_text(json.dumps({"changes": changes}))

    def run_script(self, *extra: str, branch: str = "new-look"):
        return subprocess.run([sys.executable, "-I", str(SCRIPT), str(self.base), str(self.head), "--named", str(self.named), "--branch", branch, *extra],
                              capture_output=True, text=True)

    def test_a_pull_request_that_names_no_screen_fails_for_a_changed_an_added_and_a_removed_picture(self):
        self.name([])
        for base, head in (({"Queue/a.png": b"1"}, {"Queue/a.png": b"2"}), ({"Queue/a.png": b"1"}, {"Queue/a.png": b"1", "Queue/b.png": b"1"}),
                           ({"Queue/a.png": b"1", "Queue/b.png": b"1"}, {"Queue/a.png": b"1"})):
            with self.subTest(base=base, head=head):
                shutil.rmtree(self.base, True)
                shutil.rmtree(self.head, True)
                draw(self.base, base)
                draw(self.head, head)
                done = self.run_script(branch="move-the-queue")
                self.assertEqual(1, done.returncode)
                self.assertIn("changes pictures of Queue and does not say so", done.stderr)
                # The message holds the entry to add, for the branch and the screens of this run.
                self.assertIn('{"branch": "move-the-queue", "screens": ["Queue"], "reason": "The reason"}', done.stderr)

    def test_the_message_names_every_pull_request_whose_pictures_are_compared_together(self):
        self.name([])
        draw(self.base, {"Queue/a.png": b"1"})
        draw(self.head, {"Queue/a.png": b"2"})
        done = self.run_script("--part", "#4, #5, #6", branch="the-last-one")
        self.assertEqual(1, done.returncode)
        self.assertIn("::error::One of the pull requests #4, #5, #6 changes pictures of Queue and does not say so.", done.stderr)
        # The last one draws for all of them, so an entry with its branch would be the wrong one in most cases.
        self.assertNotIn("the-last-one", done.stderr)
        self.assertIn('"screens": ["Queue"]', done.stderr)
        for alone in ("#6", ""):
            text = self.run_script("--part", alone, branch="the-last-one").stderr
            self.assertIn("::error::This pull request changes pictures of Queue and does not say so.", text)
            self.assertIn('{"branch": "the-last-one", "screens": ["Queue"], "reason": "The reason"}', text)

    def test_a_pull_request_that_changes_no_picture_passes_without_an_entry(self):
        self.name([])
        draw(self.base, {"Queue/a.png": b"1"})
        draw(self.head, {"Queue/a.png": b"1"})
        self.assertEqual(0, self.run_script(branch="move-the-queue").returncode)

    def test_only_the_named_screens_may_change_and_only_for_the_branch_of_the_entry(self):
        self.name([{"branch": "queue-look", "screens": ["Queue"], "reason": "Larger covers"}])
        draw(self.base, {"Queue/a.png": b"1", "Search/a.png": b"1"})
        draw(self.head, {"Queue/a.png": b"2", "Search/a.png": b"1"})
        self.assertEqual(0, self.run_script(branch="queue-look").returncode)
        self.assertEqual(1, self.run_script(branch="another-branch").returncode)
        draw(self.head, {"Search/a.png": b"2"})
        done = self.run_script(branch="queue-look")
        self.assertEqual(1, done.returncode)
        self.assertIn("changes pictures of Search and does not say so", done.stderr)

    def test_an_entry_without_a_branch_a_screen_or_a_reason_fails_the_run(self):
        draw(self.base, {"Queue/a.png": b"1"})
        draw(self.head, {"Queue/a.png": b"1"})
        whole = {"branch": "queue-look", "screens": ["Queue"], "reason": "Larger covers"}
        for entry in ({**whole, "reason": " "}, {**whole, "screens": []}, {**whole, "screens": "Queue"}, {**whole, "branch": ""},
                      {"branch": "queue-look", "screens": ["Queue"]}, "queue-look"):
            with self.subTest(entry=entry):
                self.name([entry])
                self.assertEqual(2, self.run_script(branch="another-branch").returncode)
        self.named.write_text("not JSON")
        self.assertEqual(2, self.run_script().returncode)
        self.named.unlink()
        self.assertEqual(2, self.run_script().returncode)

    def test_an_unsteady_picture_fails_the_run_of_a_pull_request_that_names_every_screen(self):
        draw(self.base, {"Statistics/a.png": b"list"})
        draw(self.head, {"Statistics/a.png": b"spinner"})
        self.assertEqual(1, self.run_script(*self.again("head", {"Statistics/a.png": b"list"})).returncode)

    def test_a_changed_an_added_and_a_removed_picture_are_listed_and_do_not_fail_a_run_that_names_them(self):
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

    def test_a_base_without_pictures_fails_the_run_because_nothing_was_compared(self):
        draw(self.head, {"Search/a.png": b"1"})
        done = self.run_script()
        self.assertEqual(1, done.returncode)
        self.assertIn("The base drew no pictures", done.stdout)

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
