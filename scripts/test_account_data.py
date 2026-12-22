"""The rule that no file of the tests holds anything of an account or of a person.

The files of the tests are public. An answer that was taken with an account goes through sanitize_fixture.py before it is added, and an example that is written
into a test, into an input of a fuzz test or into a comment is an invented one. A real value that is copied from an answer or from a log is found here:
- the answers in fixtures/live must be as the sanitizer writes them,
- an input of a fuzz test holds only invented or well-known identifiers, and an entry of a library in it is as the sanitizer writes it,
- a time of day to the second or finer is one of the year 2020, because the service gives the time of a change like that,
- a user id and a country in an address are the made-up ones.
A failure names the file and never the value, because the value can be private.
"""
import json
import pathlib
import re
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import tidal_service_check as service  # noqa: E402
from sanitize_fixture import ACCOUNT_ID, OTHER_USER_ID, sanitize  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parent.parent
RESOURCES = ROOT / "core" / "src" / "test" / "resources"
FUZZ_INPUTS = RESOURCES / "io"
LIVE = RESOURCES / "fixtures" / "live"
# The answers, with whether they hold what an account saved or was offered, as scripts/refresh_fixtures.sh passes them on.
LIVE_ANSWERS = {"album": False, "artist": False, "favorites": True, "home": True, "search": False}
ITEMS = 2
# The items of the catalogue that the scripts ask for themselves. They say nothing about an account.
WELL_KNOWN = {service.TRACK_ID, service.ALBUM_ID, service.ARTIST_ID, service.PLAYLIST_ID, service.MIX_ID, service.VIDEO_ID, *service.LYRICS_TRACK_IDS}
MADE_UP = re.compile(r"9\d{8}|fff\d{27}|0{8}-0000-4000-[89ab]000-\d{12}")
# A number of up to four digits is an invented identifier, and so is a text that has no form of the service.
REAL_FORM = re.compile(r"\d{5,}|[0-9a-f]{30}|[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
TIME = re.compile(r"(?<!\d)(\d{4})-\d\d-\d\dT\d\d:\d\d:(\d\d(?:\.\d+)?)")
USER = re.compile(r"(?:users/|\buser_?[iI]d\W{1,6})(\d{5,})")
COUNTRY = re.compile(r"countryCode=([A-Z]{2})\b")


def times(text):
    """The times of a text that no one invented: to the second or finer, and not of the year 2020."""
    return [match.group(0) for match in TIME.finditer(text) if match.group(1) != "2020" and float(match.group(2)) > 0]


def people(text):
    """The user ids of a text that are not made up."""
    return [number for number in USER.findall(text) if int(number) != ACCOUNT_ID and not OTHER_USER_ID < int(number) < OTHER_USER_ID + 1000000]


def countries(text):
    return [country for country in COUNTRY.findall(text) if country != "ZZ"]


def identifiers(value):
    """The identifiers in an answer that are neither invented nor of a well-known item. The mix of a well-known item is as well known as the item."""
    if isinstance(value, list):
        return [found for inner in value for found in identifiers(inner)]
    if not isinstance(value, dict):
        return []
    mixes = value.get("mixes")
    own = [str(value.get(key)) for key in ("id", "uuid")]
    if isinstance(mixes, dict) and not WELL_KNOWN.intersection(own):
        own += [str(mix) for mix in mixes.values()]
    return [text for text in own if REAL_FORM.fullmatch(text) and text not in WELL_KNOWN and not MADE_UP.fullmatch(text)] + identifiers(list(value.values()))


def entries(value):
    """The entries of a library in an answer, which say when their item was saved."""
    if isinstance(value, list):
        return [entry for inner in value for entry in entries(inner)]
    if not isinstance(value, dict):
        return []
    return [value] if "created" in value and isinstance(value.get("item"), dict) else entries(list(value.values()))


def answer_of(data):
    """The answer in an input of a fuzz test, which can have a byte before it that chooses a variant of the test. None when the input is no answer."""
    for part in (data, data[1:]):
        try:
            return json.loads(part.decode("utf-8"))
        except ValueError:
            continue
    return None


def written(value):
    """The text of a file as sanitize_fixture.py writes it."""
    return json.dumps(value, indent=1, ensure_ascii=False) + "\n"


def sources():
    """The text of the code, of its tests and of their inputs, by path. The answers of the service have rules of their own."""
    for module in ("app", "core", "lint-rules"):
        for file in sorted((ROOT / module / "src").rglob("*")):
            if file.is_file() and LIVE not in file.parents and LIVE.parent / "recorded" not in file.parents:
                try:
                    yield file.relative_to(ROOT).as_posix(), file.read_text(encoding="utf-8")
                except UnicodeDecodeError:
                    continue


@unittest.skipUnless(LIVE.is_dir(), "the tests of the app are not next to this script")
class NoAccountDataTest(unittest.TestCase):
    def test_the_answers_of_the_service_are_as_the_sanitizer_writes_them(self):
        self.assertEqual({file.stem for file in LIVE.glob("*.json")}, set(LIVE_ANSWERS))
        for name, of_account in LIVE_ANSWERS.items():
            with self.subTest(file=name):
                text = (LIVE / (name + ".json")).read_text(encoding="utf-8")
                self.assertTrue(text == written(sanitize(json.loads(text), ITEMS, of_account=of_account)), "the sanitizer changes a value of the file")

    def test_the_inputs_of_the_fuzz_tests_hold_no_item_of_an_account(self):
        read = 0
        for file in sorted(path for path in FUZZ_INPUTS.rglob("*") if path.is_file()):
            answer = answer_of(file.read_bytes())
            read += isinstance(answer, (dict, list))
            with self.subTest(file=file.relative_to(FUZZ_INPUTS).as_posix()):
                self.assertEqual(0, len(identifiers(answer)), "identifiers that are neither invented nor well known")
                for entry in entries(answer):
                    self.assertTrue([entry] == sanitize({"items": [entry]}, of_account=True)["items"], "the sanitizer changes a value of an entry")
        self.assertGreater(read, 20)

    def test_the_code_and_the_tests_name_no_time_no_user_and_no_country_of_an_account(self):
        read = 0
        for path, text in sources():
            read += 1
            with self.subTest(file=path):
                self.assertEqual({"times": 0, "user ids": 0, "countries": 0}, {"times": len(times(text)), "user ids": len(people(text)), "countries": len(countries(text))})
        self.assertGreater(read, 100)


class TheRuleFailsTest(unittest.TestCase):
    """The rule is tried on invented values that have the form of real ones."""

    ENTRY = {"created": "2020-01-01T00:00:00.000+0000", "item": {"id": 900000001, "duration": 180, "mixes": {"TRACK_MIX": "fff000000000000000000000000001"}}}

    def test_a_time_to_the_second_is_found_and_an_invented_one_is_not(self):
        self.assertEqual(["2025-03-04T05:06:07.089", "2025-03-04T05:06:07", "2025-03-04T05:06:00.5"],
                         times('"2025-03-04T05:06:07.089+0000" 2025-03-04T05:06:07Z 2025-03-04T05:06:00.5Z'))
        self.assertEqual([], times('"2020-01-02T03:04:05.678+0000" 2025-03-04T05:06:00.000Z 2025-03-04T05:06 2025-03-04 +999999999-12-31T23:59:59'))

    def test_a_user_id_is_found_in_each_form_and_a_made_up_one_is_not(self):
        self.assertEqual(["5551234"] * 5, people('users/5551234/favorites "userId": 5551234, {\\"userId\\":5551234} userId="5551234" "user_id":5551234'))
        self.assertEqual([], people('users/1000000001/favorites "userId": 2000000001, "userId": null, users/42/x "userId":456'))

    def test_a_country_in_an_address_is_found(self):
        self.assertEqual(["NZ"], countries("v1/sessions?countryCode=NZ&limit=1 countryCode=ZZ countryCode={country}"))

    def test_an_identifier_of_the_form_of_the_service_is_found(self):
        raw = {"items": [{"id": 5551234}, {"uuid": "aaaabbbb-cccc-4ddd-8eee-ffff00001111"}, {"id": "abc", "mixes": {"TRACK_MIX": "001abababababababababababababc"}},
                         {"id": int(service.TRACK_ID), "mixes": {"TRACK_MIX": "001cdcdcdcdcdcdcdcdcdcdcdcdcdc"}}, {"id": 42}]}
        self.assertEqual(["5551234", "aaaabbbb-cccc-4ddd-8eee-ffff00001111", "001abababababababababababababc"], identifiers(raw))
        self.assertEqual([], identifiers(self.ENTRY))

    def test_a_fact_of_an_entry_changes_in_the_sanitizer_and_a_clean_entry_does_not(self):
        self.assertEqual([self.ENTRY], entries({"items": [self.ENTRY]}))
        self.assertEqual([self.ENTRY], sanitize({"items": [self.ENTRY]}, of_account=True)["items"])
        real = {**self.ENTRY, "item": {**self.ENTRY["item"], "duration": 211}}
        self.assertNotEqual([real], sanitize({"items": [real]}, of_account=True)["items"])

    def test_an_input_is_read_with_and_without_the_byte_that_chooses_a_variant(self):
        for data in (b'{"id": 5551234}', b'\x12{"id": 5551234}'):
            self.assertEqual(["5551234"], identifiers(answer_of(data)))
        self.assertIsNone(answer_of(b"fLaC\xff\x00"))


if __name__ == "__main__":
    unittest.main()
