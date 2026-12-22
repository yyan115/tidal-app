"""The rule that no recorded answer in the repository holds anything of the account that it was taken with.

The files of core/src/test/resources/fixtures/recorded are public. They are written by record_answers.py, which passes each answer through the sanitizer. A file
that somebody edits or that an older sanitizer wrote is found here: the sanitizer must have nothing left to change in it. A second look at the file, which does not
use the sanitizer, must find no date apart from the fixed ones and the release dates of the catalogue, and no number next to a made-up identifier apart from the
fixed ones.
"""
import base64
import copy
import json
import pathlib
import re
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import record_answers as recorder  # noqa: E402
from sanitize_fixture import Sanitizer, sanitize_exchange  # noqa: E402

FILES = recorder.recorded_files(recorder.DEFAULT_OUT)
# The numbers and the dates of an item that the account saved, followed, made or was offered. They stand here again, so that a change of the sanitizer alone lets no
# real one through.
ITEM_NUMBERS = {"duration": 180, "replayGain": -9.0, "peak": 0.9, "bpm": 120, "popularity": 50, "trackNumber": 1, "volumeNumber": 1, "numberOfTracks": 10, "numberOfVideos": 0,
                "numberOfVolumes": 1, "totalNumberOfItems": 3}
MADE_UP_IDENTIFIER = re.compile(r"9\d{8}|fff\d{27}|00000000-0000-4000-9000-\d{12}")
# What the recording made itself, a playlist and a folder, has made-up identifiers and its real size.
MADE_BY_THE_RECORDING = re.compile(r"\{(playlist|folder)\}|create-folder|\{user\}/playlists\?")


def differences(before, after, path=""):
    """The places where two values differ, without the values, because a value can be private."""
    if isinstance(before, dict) and isinstance(after, dict) and set(before) == set(after):
        return [place for key in before for place in differences(before[key], after[key], f"{path}.{key}")]
    if isinstance(before, list) and isinstance(after, list) and len(before) == len(after):
        return [place for old, new in zip(before, after) for place in differences(old, new, path + "[]")]
    return [] if before == after and type(before) is type(after) else [path]


def facts_of_items(value):
    """The keys of the facts next to a made-up identifier that are not the fixed ones."""
    if isinstance(value, list):
        return [key for inner in value for key in facts_of_items(inner)]
    if not isinstance(value, dict):
        return []
    found = [key for inner in value.values() for key in facts_of_items(inner)]
    if any(MADE_UP_IDENTIFIER.fullmatch(str(value.get(key))) for key in ("id", "uuid")):
        found += [key for key, fact in value.items() if key != "id" and isinstance(fact, (int, float)) and not isinstance(fact, bool) and fact != ITEM_NUMBERS.get(key)]
        found += [key for key in ("releaseDate", "streamStartDate") if not str(value.get(key, "2020-01-01")).startswith("2020-01-01")]
    return found


def problems(exchange):
    """The places of a recorded answer that hold something of the account."""
    found = differences(exchange, sanitize_exchange(exchange, Sanitizer(recorder.ITEMS, kept=recorder.WELL_KNOWN)))
    facts = [] if MADE_BY_THE_RECORDING.search(exchange["path"]) else facts_of_items(exchange.get("body"))
    return found + ["a date in the text"] * bool(recorder.dates_of_account(recorder.written(exchange))) + ["a fact of an item: " + key for key in facts]


def module_with(checksum):
    parts = {"p": "00000000-0000-4000-b000-000000000001", "pV": 1, "m": "00000000-0000-4000-b000-000000000002", "mV": 1, "mH": checksum}
    return base64.b64encode(json.dumps(parts, separators=(",", ":")).encode("ascii")).decode("ascii")


def read(name):
    return json.loads((recorder.DEFAULT_OUT / (name + ".json")).read_text(encoding="utf-8"))


@unittest.skipUnless(FILES, "the recorded answers are not next to this script")
class RecordedFilesTest(unittest.TestCase):
    def test_no_file_holds_anything_of_the_account(self):
        for file in FILES:
            with self.subTest(file=file.name):
                text = file.read_text(encoding="utf-8")
                self.assertEqual([], problems(json.loads(text)))
                self.assertEqual(text, recorder.written(json.loads(text)), "the file is not in the form that record_answers.py writes")

    def test_a_date_that_comes_back_is_found(self):
        for name, change in (
                ("folders-root", lambda exchange: exchange["body"]["items"][0].update(addedAt="2024-05-06T07:08:09.010+0000")),
                ("playlists-of-account", lambda exchange: exchange["body"]["items"][1]["playlist"].update(lastItemAddedAt="2024-06-07T08:09:10.011+0000")),
                ("saved-tracks", lambda exchange: exchange["body"]["items"][1].update(created="2024-07-08T09:10:11.012+0000")),
                ("followed-artists", lambda exchange: exchange["body"]["items"][0].update(created="2023-02-01")),
                ("playlist-add-track", lambda exchange: exchange["body"].update(lastUpdated=1714979289010)),
                ("favorite-track-add", lambda exchange: exchange.update(etag='"1741064767075"')),
                ("album-info", lambda exchange: exchange["body"].update(note="saved on 2025-03-04"))):
            with self.subTest(file=name):
                exchange = read(name)
                change(exchange)
                self.assertIn("a date in the text", problems(exchange))
                self.assertGreater(len(problems(exchange)), 1, "the sanitizer finds the date too")

    def test_an_identifier_of_the_library_that_comes_back_is_found(self):
        for name, place, change in (
                ("followed-artists", ".body.items[].item.id", lambda exchange: exchange["body"]["items"][0]["item"].update(id=34567890)),
                ("saved-tracks", ".body.items[].item.mixes.TRACK_MIX", lambda exchange: exchange["body"]["items"][1]["item"]["mixes"].update(TRACK_MIX="001" + "ab" * 13 + "c")),
                ("page-my-mixes", ".body.rows[].modules[].pagedList.items[].id",
                 lambda exchange: exchange["body"]["rows"][0]["modules"][0]["pagedList"]["items"][0].update(id="016" + "ab" * 13 + "c")),
                ("playlist-own-items", ".body.items[].item.itemUuid", lambda exchange: exchange["body"]["items"][0]["item"].update(itemUuid="aaaabbbb-cccc-4ddd-8eee-ffff00001111")),
                ("session", ".body.client.id", lambda exchange: exchange["body"]["client"].update(id=345678901)),
                ("session", ".body.channelId", lambda exchange: exchange["body"].update(channelId=12))):
            with self.subTest(file=name, place=place):
                exchange = read(name)
                before = copy.deepcopy(exchange)
                change(exchange)
                self.assertNotEqual(before, exchange)
                self.assertEqual([place], problems(exchange))

    def test_a_fact_of_an_item_that_comes_back_is_found_by_both_looks(self):
        for name, place, key, fact, item in (
                ("saved-tracks", ".body.items[].item", "duration", 211, lambda body: body["items"][1]["item"]),
                ("saved-tracks", ".body.items[].item", "peak", 0.912345, lambda body: body["items"][1]["item"]),
                ("saved-albums", ".body.items[].item", "releaseDate", "2021-02-03", lambda body: body["items"][1]["item"]),
                ("saved-albums", ".body.items[].item", "numberOfTracks", 19, lambda body: body["items"][1]["item"]),
                ("followed-artists-probe", ".body.items[].item", "popularity", 41, lambda body: body["items"][0]["item"]),
                ("playlists-of-account", ".body.items[].playlist", "duration", 3333, lambda body: body["items"][0]["playlist"]),
                ("folders-root", ".body.items[].data", "totalNumberOfItems", 4, lambda body: body["items"][0]["data"]),
                ("page-for-you", ".body.rows[].modules[].pagedList.items[]", "streamStartDate", "2021-02-03T00:00:00.000+00:00",
                 lambda body: body["rows"][3]["modules"][0]["pagedList"]["items"][1])):
            with self.subTest(file=name, key=key):
                exchange = read(name)
                item(exchange["body"])[key] = fact
                self.assertEqual([place + "." + key, "a fact of an item: " + key], problems(exchange))

    def test_what_else_tells_something_of_the_account_is_found_when_it_comes_back(self):
        for name, place, change in (
                ("saved-tracks", ".body.items[].item.explicit", lambda exchange: exchange["body"]["items"][1]["item"].update(explicit=True)),
                ("saved-tracks", ".body.items[].item.version", lambda exchange: exchange["body"]["items"][1]["item"].update(version="Live")),
                ("followed-artists", ".body.items[].item.artistRoles", lambda exchange: exchange["body"]["items"][1]["item"]["artistRoles"].append({"categoryId": 5, "category": "Real role"})),
                ("saved-tracks-probe", ".body.totalNumberOfItems", lambda exchange: exchange["body"].update(totalNumberOfItems=57)),
                ("folders-root", ".body.totalNumberOfItems", lambda exchange: exchange["body"].update(totalNumberOfItems=9)),
                ("page-my-mixes", ".body.rows[].modules[].pagedList.totalNumberOfItems",
                 lambda exchange: exchange["body"]["rows"][0]["modules"][0]["pagedList"].update(totalNumberOfItems=12)),
                ("page-for-you", ".body.rows[].modules[].title", lambda exchange: exchange["body"]["rows"][0]["modules"][0].update(title="A label with a name")),
                ("page-for-you", ".body.rows[].modules[].id", lambda exchange: exchange["body"]["rows"][0]["modules"][0].update(id=module_with("1a2b3c4d"))),
                ("page-show-more", ".body.id", lambda exchange: exchange["body"].update(id=module_with("1a2b3c4d"))),
                ("album-credits", ".etag", lambda exchange: exchange.update(etag='"-987654321"')),
                ("playlist-info", ".body.creator.id", lambda exchange: exchange["body"]["creator"].update(id=5551234)),
                ("artist-info", ".body.userId", lambda exchange: exchange["body"].update(userId=5551234)),
                ("session", ".body.countryCode", lambda exchange: exchange["body"].update(countryCode="NZ")),
                ("session", ".body.client.authorizedForOffline", lambda exchange: exchange["body"]["client"].update(authorizedForOffline=True)),
                ("token-refresh", ".body.user.emailVerified", lambda exchange: exchange["body"]["user"].update(emailVerified=True)),
                ("token-refresh", ".body.user.firstName", lambda exchange: exchange["body"]["user"].update(firstName="Real")),
                ("token-refresh", ".body.user.birthday", lambda exchange: exchange["body"]["user"].update(birthday=None))):
            with self.subTest(file=name, place=place):
                exchange = read(name)
                change(exchange)
                self.assertEqual([place], problems(exchange))


if __name__ == "__main__":
    unittest.main()
