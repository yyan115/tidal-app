import datetime
import pathlib
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import release  # noqa: E402
from check_changelog import ORDER, fault_problems, main, problems  # noqa: E402

FAULT_LIST = "# Repaired faults\n\n## [Unreleased]\n\nRepeated tracks in the Library\n"

GOOD = """# Changelog

## [Unreleased]

### Added

- Pull to refresh in the Library

### Fixed

- Repeated tracks in the Library

## [0.8.1] - 2026-11-24

### Changed

- 24-bit songs are checked before they play, and a phone that fails the check uses 16-bit.
"""


class CheckChangelogTest(unittest.TestCase):
    def test_a_good_changelog_has_no_problem(self):
        self.assertEqual([], problems(GOOD))

    def test_the_changelog_of_the_repository_follows_the_rules(self):
        root = pathlib.Path(__file__).resolve().parent.parent
        text = (root / "CHANGELOG.md").read_text(encoding="utf-8")
        self.assertEqual([], problems(text))
        self.assertEqual([], fault_problems(text, (root / "scripts" / "fixed_faults.txt").read_text(encoding="utf-8")))

    def test_released_lines_are_history_and_only_the_dash_and_semicolon_rule_applies_to_them(self):
        self.assertEqual([], problems(GOOD.replace("check uses 16-bit.", "check used to use 16-bit.")))
        self.assertEqual(1, len(problems(GOOD.replace("check uses 16-bit.", "check uses 16-bit — really."))))

    def test_unreleased_must_come_first(self):
        self.assertTrue(problems(GOOD.replace("## [Unreleased]", "## [0.9.0] - 2026-12-01")))

    def test_a_line_that_sets_the_new_against_the_old_is_found(self):
        for words in ("Refresh button no longer shown", "Pull to refresh instead of a button", "Menu that used to open"):
            self.assertTrue(problems(GOOD.replace("Pull to refresh in the Library", words)), words)

    def test_a_full_stop_a_small_letter_a_dash_and_a_semicolon_are_found(self):
        for line in ("Pull to refresh.", "pull to refresh", "Pull to refresh — fast", "Pull; refresh"):
            self.assertTrue(problems(GOOD.replace("Pull to refresh in the Library", line)), line)

    def test_an_unknown_heading_is_found(self):
        self.assertTrue(problems(GOOD.replace("### Added", "### Improved")))

    def test_a_heading_twice_in_one_section_is_found(self):
        twice = GOOD.replace("## [0.8.1]", "### Fixed\n\n- Crash at the start of the app\n\n## [0.8.1]")
        self.assertEqual(["Line 13: the heading 'Fixed' is in this section twice."], problems(twice))

    def test_the_same_heading_in_two_sections_is_no_problem(self):
        self.assertEqual([], problems(GOOD.replace("### Changed", "### Fixed")))

    # The order of the headings

    def test_all_headings_in_the_order_of_keep_a_changelog_are_no_problem(self):
        section = "\n\n".join(f"### {heading}\n\n- Entry of {heading}" for heading in ORDER)
        self.assertEqual([], problems(f"# Changelog\n\n## [Unreleased]\n\n{section}\n"))

    def test_every_pair_of_headings_in_the_wrong_order_is_found_in_an_unreleased_and_in_a_released_section(self):
        for section in ("## [Unreleased]", "## [Unreleased]\n\n## [0.9.0] - 2026-12-01"):
            for position, first in enumerate(ORDER):
                for later in ORDER[position + 1:]:
                    with self.subTest(section=section, first=first, later=later):
                        text = f"# Changelog\n\n{section}\n\n### {later}\n\n- One entry\n\n### {first}\n\n- Another entry\n"
                        line = text.splitlines().index(f"### {first}") + 1
                        self.assertEqual([f"Line {line}: the heading '{first}' belongs above '{later}'. The order is {', '.join(ORDER)}."], problems(text))

    def test_an_entry_under_the_wrong_heading_and_a_heading_without_an_empty_line_are_found(self):
        broken = GOOD.replace("### Added\n\n- Pull to refresh in the Library\n",
                              "### Changed\n\n- Round loading indicator\n### Added\n\n- Shorter messages for a refused song\n")
        self.assertEqual(["Line 8: the heading 'Added' belongs above 'Changed'. The order is Added, Changed, Deprecated, Removed, Fixed, Security.",
                          "Line 8: an empty line is missing before '### Added'.",
                          "Line 10: an entry about something that was there belongs under Changed, 'Shorter messages for a refused song'."], problems(broken))

    # The entries of a heading

    def test_an_entry_under_added_that_compares_renames_or_moves_is_found(self):
        for entry in ("Same search field on every page", "Larger title in dialogs", "General section renamed to Playback", "Update check moved to About"):
            self.assertEqual([f"Line 7: an entry about something that was there belongs under Changed, '{entry}'."],
                             problems(GOOD.replace("Pull to refresh in the Library", entry)), entry)
            self.assertEqual([], problems(GOOD.replace("### Added", "### Changed").replace("Pull to refresh in the Library", entry)), entry)

    def test_a_word_that_only_begins_like_a_comparison_is_no_problem(self):
        for entry in ("Lowercase search", "Newest songs on Home", "Move tracks up in a playlist", "Moreover button"):
            self.assertEqual([], problems(GOOD.replace("Pull to refresh in the Library", entry)), entry)

    def test_a_heading_without_an_entry_is_found(self):
        self.assertEqual(["Line 5: the heading 'Added' has no entry."], problems(GOOD.replace("- Pull to refresh in the Library\n\n", "")))
        self.assertEqual(["Line 19: the heading 'Fixed' has no entry."], problems(GOOD + "\n### Fixed\n"))
        self.assertEqual(["Line 13: the heading 'Security' has no entry."], problems(GOOD.replace("## [0.8.1]", "### Security\n\n## [0.8.1]")))

    def test_an_entry_without_a_heading_is_found(self):
        self.assertEqual(["Line 5: an entry without a heading, 'Pull to refresh in the Library'."], problems(GOOD.replace("### Added\n\n", "")))

    def test_an_entry_before_the_first_version_is_found(self):
        self.assertIn("Line 3: an entry outside a version section.", problems(GOOD.replace("## [Unreleased]", "- Lyrics\n\n## [Unreleased]")))

    def test_an_entry_without_text_is_found(self):
        self.assertEqual(["Line 7: an empty entry."], problems(GOOD.replace("- Pull to refresh in the Library", "-  ")))

    def test_an_unknown_heading_is_the_only_problem_of_its_entries(self):
        self.assertEqual(["Line 5: '### Improved' is not a heading of Keep a Changelog."],
                         problems(GOOD.replace("### Added", "### Improved").replace("in the Library\n\n###", "in the Library\n- Lyrics\n\n###")))

    def test_a_line_under_a_heading_that_is_no_entry_is_found(self):
        for line in ("* Lyrics", "+ Lyrics", "  Lyrics", "Lyrics", "-Lyrics"):
            self.assertEqual([f"Line 8: a line under a heading is an entry that starts with '- ', '{line.strip()}'."],
                             problems(GOOD.replace("in the Library\n\n###", f"in the Library\n{line}\n\n###")), line)

    def test_a_text_between_a_version_and_its_first_heading_is_no_problem(self):
        self.assertEqual([], problems(GOOD.replace("### Changed", "This version needs Android 10.\n\n### Changed")))

    # The empty lines

    def test_a_heading_without_an_empty_line_before_or_after_it_is_found(self):
        lines = GOOD.splitlines()
        for number, line in enumerate(lines, 1):
            if not line.startswith("#"):
                continue
            for side, index in (("before", number - 2), ("after", number)):
                if index < 0:
                    continue
                with self.subTest(line=line, side=side):
                    text = "\n".join(lines[:index] + lines[index + 1:]) + "\n"
                    moved = number - 1 if side == "before" else number
                    self.assertIn(f"Line {moved}: an empty line is missing {side} '{line}'.", problems(text))

    def test_two_empty_lines_together_are_found(self):
        self.assertEqual(["Line 5: two empty lines follow each other."], problems(GOOD.replace("## [Unreleased]\n", "## [Unreleased]\n\n")))

    def test_an_empty_line_between_two_entries_is_found(self):
        self.assertEqual(["Line 8: an empty line between two entries of a heading."],
                         problems(GOOD.replace("in the Library\n\n### Fixed", "in the Library\n\n- Lyrics\n\n### Fixed")))

    # The versions

    def test_a_version_without_its_number_or_its_date_is_found(self):
        for section in ("## [0.8.1]", "## 0.8.1 - 2026-11-24", "## [0.8] - 2026-11-24", "## [0.8.1] - 24.11.2026", "## [0.8.1] - 2026-02-30",
                        "## [0.8.1] - 2026-11-24 [yanked]", "## [v0.8.1] - 2026-11-24"):
            self.assertEqual([f"Line 13: '{section}' is not a version with its date, such as '## [1.2.3] - 2026-12-31'."],
                             problems(GOOD.replace("## [0.8.1] - 2026-11-24", section)), section)

    def test_a_version_that_was_taken_back_is_no_problem(self):
        self.assertEqual([], problems(GOOD.replace("2026-11-24", "2026-11-24 [YANKED]")))

    def test_the_versions_go_from_the_newest_to_the_oldest_and_each_is_there_once(self):
        def after(section: str) -> list[str]:
            return problems(GOOD + f"\n## {section}\n\n### Fixed\n\n- Crash at the start\n")

        # The numbers are compared as numbers, so 0.8.0 is older than 0.8.1 and 0.10.0 is newer.
        self.assertEqual([], after("[0.8.0] - 2026-11-24"))
        for section in ("[0.8.1] - 2026-11-24", "[0.8.2] - 2026-11-20", "[0.10.0] - 2026-11-20"):
            self.assertEqual([f"Line 19: '## {section}' is not older than the version above it. The newest version comes first, and each version once."],
                             after(section), section)
        self.assertEqual(["Line 19: '## [0.8.0] - 2026-11-25' has a later date than the newer version above it."], after("[0.8.0] - 2026-11-25"))

    def test_unreleased_is_there_once(self):
        self.assertEqual(["Line 19: '## [Unreleased]' is the first section and stands in the file once."], problems(GOOD + "\n## [Unreleased]\n"))

    def test_the_title_comes_first(self):
        self.assertIn("The first line must be '# Changelog'.", problems(GOOD.replace("# Changelog\n", "# History\n", 1)))
        self.assertIn("The first line must be '# Changelog'.", problems(""))

    def test_a_heading_of_another_level_is_found(self):
        for line in ("#### Added", "###Added", "# Added"):
            self.assertIn(f"Line 5: '{line}' is neither a version ('## ') nor a heading of a version ('### ').", problems(GOOD.replace("### Added", line)), line)

    def test_the_changelog_that_the_release_script_writes_follows_the_rules(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            (root / "VERSION").write_text("0.8.1\n")
            (root / "CHANGELOG.md").write_text(GOOD)
            (root / "scripts").mkdir()
            (root / "scripts" / "fixed_faults.txt").write_text(FAULT_LIST)
            release.prepare(root, "0.9.0", datetime.date(2026, 12, 1))
            written = (root / "CHANGELOG.md").read_text()
            fault_list = (root / "scripts" / "fixed_faults.txt").read_text()
            self.assertEqual(0, main([str(root / "CHANGELOG.md")]))
        self.assertIn("## [0.9.0] - 2026-12-01", written)
        self.assertEqual([], problems(written))
        self.assertIn("## [Unreleased]\n\n## [0.9.0] - 2026-12-01\n\nRepeated tracks in the Library\n", fault_list)
        self.assertEqual([], fault_problems(written, fault_list))


class FaultList(unittest.TestCase):
    """The list of the repaired faults, and the lines under Fixed that stand for them."""

    def found(self, fault_list: str, changelog: str = GOOD) -> list[str]:
        return fault_problems(changelog, fault_list)

    def test_a_line_under_fixed_is_a_fault_or_stands_for_one(self):
        self.assertEqual([], self.found(FAULT_LIST))
        grouped = "## [Unreleased]\n\nRepeated tracks after a refresh\tRepeated tracks in the Library\n"
        self.assertEqual([], self.found(grouped))
        self.assertEqual(["The line under Fixed of Unreleased 'Repeated tracks in the Library' stands for no fault of scripts/fixed_faults.txt."],
                         self.found("## [Unreleased]\n\nRepeated tracks after a refresh\n"))

    def test_a_fault_can_stand_under_no_line(self):
        self.assertEqual([], self.found(FAULT_LIST + "Slow start of the app\n"))

    def test_a_fault_under_a_line_that_the_changelog_does_not_have_is_found(self):
        self.assertEqual(["scripts/fixed_faults.txt has faults under 'Crashes', which is no line under Fixed of Unreleased."],
                         self.found(FAULT_LIST + "Slow start of the app\tCrashes\n"))

    def test_a_released_section_of_the_list_goes_with_its_section_of_the_changelog(self):
        released = FAULT_LIST + "\n## [0.8.1] - 2026-11-24\n\nCrash at the start\n"
        self.assertEqual([], self.found(released))
        self.assertEqual(["scripts/fixed_faults.txt has faults of 0.9.0, and CHANGELOG.md has no section for it."],
                         self.found(FAULT_LIST + "\n## [0.9.0] - 2026-12-01\n\nCrash at the start\n"))

    def test_the_form_of_the_list_is_checked(self):
        for wrong, message in (
            ("Repeated tracks in the Library\nCrash at the start\n", "sorted and each stands once"),
            ("Crash at the start\nCrash at the start\nRepeated tracks in the Library\n", "sorted and each stands once"),
            ("Crash at the start\tLibrary\tCrashes\nRepeated tracks in the Library\n", "a tab and the line of the changelog"),
            ("Crash at the start \nRepeated tracks in the Library\n", "a tab and the line of the changelog"),
            ("Crash at the start.\nRepeated tracks in the Library\n", "no full stop at the end"),
            ("Crash at the start instead of the app\nRepeated tracks in the Library\n", "set the new against the old"),
        ):
            found = self.found("## [Unreleased]\n\n" + wrong)
            self.assertTrue(any(message in line for line in found), f"{wrong!r}: {found}")
        self.assertIn("a fault outside a release section", " ".join(self.found("Crash at the start\n" + FAULT_LIST)))
        self.assertIn("the first section must be", " ".join(self.found("# Faults\n")))
        self.assertIn("is neither '## [Unreleased]' nor a version", " ".join(self.found(FAULT_LIST + "\n## [Next]\n")))


if __name__ == "__main__":
    unittest.main()
