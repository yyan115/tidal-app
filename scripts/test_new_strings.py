import unittest

import new_strings

BEFORE = """<resources>
    <string name="action_play">Play</string>
    <string name="settings_theme">Theme</string>
    <string name="old_text">Load more tracks</string>
    <plurals name="track_count">
        <item quantity="one">%1$d track</item>
        <item quantity="other">%1$d tracks</item>
    </plurals>
</resources>"""

AFTER = """<resources>
    <string name="action_play">Play</string>
    <string name="settings_theme">Colour theme</string>
    <string name="label_ai">AI</string>
    <plurals name="track_count">
        <item quantity="one">%1$d song</item>
        <item quantity="other">%1$d tracks</item>
    </plurals>
</resources>"""


class NewStringsTest(unittest.TestCase):
    def test_reads_strings_and_each_quantity_of_a_plural(self):
        self.assertEqual({"action_play": "Play", "settings_theme": "Theme", "old_text": "Load more tracks",
                          "track_count[one]": "%1$d track", "track_count[other]": "%1$d tracks"}, new_strings.texts(BEFORE))

    def test_lists_what_was_added_changed_and_removed(self):
        found = new_strings.differences(new_strings.texts(BEFORE), new_strings.texts(AFTER))
        self.assertEqual(['label_ai: "AI"'], found["Added"])
        self.assertEqual(['settings_theme: "Theme" -> "Colour theme"', 'track_count[one]: "%1$d track" -> "%1$d song"'], found["Changed"])
        self.assertEqual(['old_text: "Load more tracks"'], found["Removed"])

    def test_a_text_that_stays_is_not_listed(self):
        found = new_strings.differences(new_strings.texts(BEFORE), new_strings.texts(BEFORE))
        self.assertEqual({"Added": [], "Changed": [], "Removed": []}, found)

    def test_the_report_counts_each_kind(self):
        text = new_strings.report(new_strings.texts(BEFORE), new_strings.texts(AFTER))
        self.assertIn("Added (1)", text)
        self.assertIn("Changed (2)", text)
        self.assertIn("Removed (1)", text)
        self.assertIn('  label_ai: "AI"', text)

    def test_an_entry_without_a_name_is_skipped(self):
        self.assertEqual({"a": "A"}, new_strings.texts('<resources><string name="a">A</string><string>lost</string></resources>'))


if __name__ == "__main__":
    unittest.main()
