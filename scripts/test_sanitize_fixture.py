import base64
import json
import pathlib
import re
import sys
import unittest
import xml.etree.ElementTree as ElementTree

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
from sanitize_fixture import ACCOUNT_ID, OTHER_USER_ID, Sanitizer, sanitize, sanitize_exchange, sanitize_token_answer  # noqa: E402


class SanitizeFixtureTest(unittest.TestCase):
    def test_names_and_titles_are_replaced_and_the_same_text_gets_the_same_replacement(self):
        raw = {"items": [{"title": "Real Song", "artists": [{"name": "Real Artist"}]}, {"title": "Real Song", "artists": [{"name": "Other Artist"}]}]}
        clean = sanitize(raw)
        text = json.dumps(clean)
        self.assertNotIn("Real", text)
        self.assertNotIn("Other", text)
        self.assertEqual(clean["items"][0]["title"], clean["items"][1]["title"])
        self.assertNotEqual(clean["items"][0]["artists"][0]["name"], clean["items"][1]["artists"][0]["name"])

    def test_numbers_flags_kinds_and_dates_stay(self):
        raw = {"id": 42, "duration": 183, "explicit": True, "ai": False, "audioQuality": "LOSSLESS", "type": "ALBUM_LIST", "releaseDate": "2002-02-26", "trackNumber": 3}
        self.assertEqual(raw, sanitize(raw))

    def test_a_list_of_items_is_cut_and_the_total_stays(self):
        raw = {"pagedList": {"totalNumberOfItems": 1049, "items": [{"id": n} for n in range(10)]}}
        clean = sanitize(raw, items=3)
        self.assertEqual(3, len(clean["pagedList"]["items"]))
        self.assertEqual(1049, clean["pagedList"]["totalNumberOfItems"])

    def test_the_title_of_a_module_is_a_label_of_the_service_and_stays(self):
        raw = {"type": "TRACK_LIST", "title": "Top Tracks", "pagedList": {"items": [{"id": 1, "title": "Real Song"}]}}
        clean = sanitize(raw)
        self.assertEqual("Top Tracks", clean["title"])
        self.assertNotIn("Real Song", json.dumps(clean))

    def test_a_label_that_names_an_artist_after_the_word_by_loses_the_name(self):
        raw = {"type": "ALBUM_LIST", "title": "More Albums by Real Artist", "pagedList": {"items": []}}
        self.assertEqual("More Albums by Example artist", sanitize(raw)["title"])

    def test_addresses_and_pictures_are_replaced_and_the_paths_of_the_service_stay(self):
        raw = {"url": "https://tidal.com/browse/track/1", "cover": "ab-cd-ef", "apiPath": "pages/contributor?artistId=7", "dataApiPath": "pages/data/x?artistId=7"}
        clean = sanitize(raw)
        self.assertNotIn("tidal.com", clean["url"])
        self.assertNotEqual("ab-cd-ef", clean["cover"])
        self.assertEqual(raw["apiPath"], clean["apiPath"])
        self.assertEqual(raw["dataApiPath"], clean["dataApiPath"])

    def test_empty_text_and_null_stay(self):
        raw = {"title": "", "version": None, "description": "null"}
        self.assertEqual(raw, sanitize(raw))

class AccountTest(unittest.TestCase):
    """What belongs to an account, and not to the catalogue."""

    USER = "424242"

    def sanitize(self, raw, **keywords):
        return sanitize(raw, user_id=self.USER, **keywords)

    def test_the_user_id_goes_wherever_it_is_and_is_the_same_everywhere(self):
        raw = {"userId": 424242, "id": 424242, "owner": "424242", "apiPath": "users/424242/favorites/tracks", "number": [424242]}
        clean = self.sanitize(raw)
        self.assertNotIn("424242", json.dumps(clean))
        self.assertEqual(ACCOUNT_ID, clean["userId"])
        self.assertEqual(ACCOUNT_ID, clean["id"])
        self.assertEqual(str(ACCOUNT_ID), clean["owner"])
        self.assertEqual("users/%d/favorites/tracks" % ACCOUNT_ID, clean["apiPath"])

    def test_a_number_that_only_contains_the_user_id_stays(self):
        raw = {"id": 4242421, "title": "x", "apiPath": "albums/14242425"}
        clean = self.sanitize(raw)
        self.assertEqual(4242421, clean["id"])
        self.assertEqual("albums/14242425", clean["apiPath"])

    def test_another_user_never_gets_the_id_of_the_account(self):
        clean = self.sanitize({"mine": {"userId": 424242}, "theirs": {"userId": 777}, "again": {"userId": 777}})
        self.assertEqual(ACCOUNT_ID, clean["mine"]["userId"])
        self.assertNotEqual(ACCOUNT_ID, clean["theirs"]["userId"])
        self.assertNotEqual(777, clean["theirs"]["userId"])
        self.assertEqual(clean["theirs"]["userId"], clean["again"]["userId"])

    def test_a_playlist_of_the_account_loses_its_identifier_and_one_of_someone_else_keeps_it(self):
        raw = {"items": [{"playlist": {"uuid": "aaaaaaaa-1", "title": "Mine", "creator": {"id": 424242}}},
                         {"playlist": {"uuid": "bbbbbbbb-2", "title": "Theirs", "creator": {"id": 0}}}]}
        clean = self.sanitize(raw)
        own, other = (entry["playlist"] for entry in clean["items"])
        self.assertNotIn("aaaaaaaa", json.dumps(clean))
        self.assertTrue(own["uuid"].startswith("00000000-0000-4000-9000-"))
        self.assertEqual("bbbbbbbb-2", other["uuid"])
        self.assertEqual(ACCOUNT_ID, own["creator"]["id"])
        self.assertEqual(0, other["creator"]["id"])

    def test_the_text_that_names_the_account_is_made_up_whatever_its_key(self):
        raw = {"email": "real@mail.test", "sessionId": "abcdef123456", "countryCode": "NZ", "fullName": "Real Person", "firstName": "Real", "username": "real_person"}
        clean = self.sanitize(raw)
        text = json.dumps(clean)
        for real in ("real@mail.test", "abcdef123456", "NZ", "Real", "real_person"):
            self.assertNotIn(real, text)
        self.assertEqual(set(raw), set(clean))

    def test_the_words_of_lyrics_go_and_the_time_stamps_stay(self):
        raw = {"lyrics": "First words\n\nSecond words", "subtitles": "[00:01.20]First words\n[00:05.00]\n[00:09.55]Second words"}
        clean = self.sanitize(raw)
        self.assertNotIn("words", json.dumps(clean))
        self.assertEqual("[00:01.20]Example line 1\n[00:05.00]\n[00:09.55]Example line 3", clean["subtitles"])
        self.assertEqual("Example line 1\n\nExample line 3", clean["lyrics"])

    def test_lyrics_are_cut_to_a_few_lines(self):
        raw = {"subtitles": "\n".join("[00:%02d.00]Words %d" % (n, n) for n in range(40))}
        self.assertEqual(10, len(self.sanitize(raw)["subtitles"].splitlines()))

    @staticmethod
    def encode(text):
        return base64.b64encode(text.encode("utf-8")).decode("ascii")

    def test_the_audio_address_of_a_manifest_in_json_goes_and_the_codec_stays(self):
        manifest = {"mimeType": "audio/flac", "codecs": "flac", "encryptionType": "NONE", "keyId": None, "urls": ["https://sp.audio.tidal.com/x.flac?token=SECRET"]}
        clean = self.sanitize({"manifest": self.encode(json.dumps(manifest)), "manifestMimeType": "application/vnd.tidal.bts", "audioQuality": "LOSSLESS"})
        decoded = json.loads(base64.b64decode(clean["manifest"]))
        self.assertEqual(["https://example.invalid/audio/1"], decoded["urls"])
        self.assertEqual("flac", decoded["codecs"])
        self.assertEqual("NONE", decoded["encryptionType"])
        self.assertEqual("application/vnd.tidal.bts", clean["manifestMimeType"])
        self.assertNotIn("SECRET", json.dumps(clean))

    def test_the_addresses_of_a_manifest_in_xml_go_and_it_stays_xml(self):
        xml = ('<MPD><Period><AdaptationSet codecs="flac"><Representation id="FLAC,44100,16" codecs="flac"><BaseURL>https://cdn.tidal.test/a/?token=SECRET</BaseURL>'
               '<SegmentTemplate initialization="https://cdn.tidal.test/a/0.mp4?token=SECRET" media="https://cdn.tidal.test/a/$Number$.mp4?token=SECRET"/>'
               '</Representation></AdaptationSet></Period></MPD>')
        clean = self.sanitize({"manifest": self.encode(xml)})
        decoded = base64.b64decode(clean["manifest"]).decode("utf-8")
        self.assertNotIn("SECRET", decoded)
        self.assertNotIn("cdn.tidal.test", decoded)
        self.assertIn("/$Number$", decoded)
        root = ElementTree.fromstring(decoded)
        self.assertEqual("flac", next(root.iter("Representation")).get("codecs"))

    def test_the_name_spaces_of_standards_in_a_manifest_stay(self):
        xml = '<MPD xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"><BaseURL>https://cdn.tidal.test/a?token=SECRET</BaseURL></MPD>'
        decoded = base64.b64decode(self.sanitize({"manifest": self.encode(xml)})["manifest"]).decode("utf-8")
        self.assertIn('xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"', decoded)
        self.assertNotIn("SECRET", decoded)

    def test_an_address_under_a_key_that_is_not_known_is_replaced(self):
        clean = self.sanitize({"icon": "https://resources.tidal.test/icon.png?token=SECRET", "note": "see https://tidal.test/x?token=SECRET for more", "kind": "text"})
        self.assertNotIn("SECRET", json.dumps(clean))
        self.assertNotIn("tidal.test", json.dumps(clean))
        self.assertEqual("text", clean["kind"])

    def test_a_manifest_that_cannot_be_read_is_not_kept(self):
        clean = self.sanitize({"manifest": "https://sp.audio.tidal.com/x.flac?token=SECRET"})
        self.assertNotIn("SECRET", json.dumps(clean))

    def test_one_sanitizer_gives_the_same_replacement_in_every_answer(self):
        sanitizer = Sanitizer(3, self.USER)
        first = sanitize({"title": "Real Song", "creator": {"id": 424242}, "uuid": "aaaaaaaa-1"}, sanitizer=sanitizer)
        second = sanitize({"title": "Real Song", "creator": {"id": 424242}, "uuid": "aaaaaaaa-1"}, sanitizer=sanitizer)
        self.assertEqual(first, second)

    def test_the_identifier_of_a_folder_goes_in_every_field_that_holds_it(self):
        raw = {"items": [{"trn": "trn:playlist:p-1", "data": {"uuid": "p-1", "creator": {"id": 424242}}, "parent": {"id": "f-1", "parentIdAsReferenceId": "trn:folder:f-1"}},
                         {"trn": "trn:folder:f-1", "itemType": "FOLDER", "data": {"trn": "trn:folder:f-1", "id": "f-1", "name": "Real folder"}}]}
        text = json.dumps(self.sanitize(raw))
        for real in ("p-1", "f-1", "Real folder"):
            self.assertNotIn(real, text)

    def test_a_label_that_names_what_the_listener_played_loses_the_name(self):
        for label, expected in (("Because you listened to Real Album", "Because you listened to Example title"), ("Because you liked Real Album", "Because you liked Example title"),
                                ("Suggested for fans of Real Artist", "Suggested for fans of Example title"), ("A label with Real Artist", "Example title 1"),
                                ("Real Album by Real Artist", "Example title 1"), ("Custom mixes", "Custom mixes"), ("Radio stations for you", "Radio stations for you")):
            raw = {"type": "ALBUM_LIST", "title": label, "pagedList": {"items": []}}
            self.assertEqual(expected, self.sanitize(raw)["title"])

    def test_a_hidden_value_goes_wherever_it_is(self):
        sanitizer = Sanitizer(3, self.USER)
        made_up = sanitizer.hide("11111111-aaaa")
        clean = sanitize({"data": {"id": "11111111-aaaa"}, "trn": "trn:playlist:11111111-aaaa", "list": ["11111111-aaaa"]}, sanitizer=sanitizer)
        self.assertNotIn("11111111", json.dumps(clean))
        self.assertEqual(made_up, clean["data"]["id"])
        self.assertEqual("trn:playlist:" + made_up, clean["trn"])
        self.assertEqual([made_up], clean["list"])

    def test_the_token_answer_keeps_its_shape_and_nothing_else(self):
        raw = {"access_token": "eyJreal.access.token", "refresh_token": "real-refresh-token", "token_type": "Bearer", "expires_in": 86400, "scope": "r_usr w_usr",
               "user_id": 424242, "clientName": "Real client", "limit": 7,
               "user": {"userId": 424242, "email": "real@mail.test", "countryCode": "NZ", "created": 1500000000000, "newUser": False, "picture": None}}
        clean = sanitize_token_answer(raw)
        text = json.dumps(clean)
        for real in ("eyJreal", "real-refresh", "real@mail.test", "NZ", "424242", "1500000000000", "Real client"):
            self.assertNotIn(real, text)
        self.assertEqual(86400, clean["expires_in"])
        self.assertEqual(ACCOUNT_ID, clean["user_id"])
        self.assertEqual(0, clean["limit"])
        self.assertEqual("example", clean["clientName"])
        self.assertEqual("ZZ", clean["user"]["countryCode"])
        self.assertEqual(set(raw), set(clean))
        self.assertEqual(ACCOUNT_ID, clean["user"]["userId"])
        self.assertIs(False, clean["user"]["newUser"])
        self.assertIsNone(clean["user"]["picture"])
        self.assertEqual(0, clean["user"]["created"])

    def test_the_token_answer_says_the_same_of_every_account(self):
        first = {"access_token": "one", "expires_in": 60, "clientName": "Real", "user": {"userId": 424242, "email": "real@mail.test", "firstName": "Real", "birthday": 473385600000,
                 "emailVerified": True, "acceptedEULA": True, "newUser": False, "googleUid": "g-1", "unknownFlag": True, "unknownText": "Real", "unknownList": ["Real"], "address": {"city": "Real"}}}
        second = {"access_token": "two", "expires_in": 60, "clientName": "Real", "user": {"userId": 777, "email": "x", "firstName": None, "birthday": None,
                  "emailVerified": False, "acceptedEULA": False, "newUser": True, "googleUid": None, "unknownFlag": False, "unknownText": None, "unknownList": [], "address": {"city": None}}}
        self.assertEqual(sanitize_token_answer(first), sanitize_token_answer(second))

    def test_a_token_answer_without_a_refresh_token_keeps_that_shape(self):
        clean = sanitize_token_answer({"access_token": "real", "token_type": "Bearer", "expires_in": 3600})
        self.assertEqual({"access_token", "token_type", "expires_in"}, set(clean))

    def test_the_numbers_that_name_the_shop_and_the_client_of_a_session_go(self):
        clean = sanitize({"sessionId": "abc", "userId": 424242, "channelId": 77, "partnerId": 12, "client": {"id": 345678901, "name": "Real client"}},
                         user_id=self.USER, of_account=True)
        self.assertEqual((0, 0), (clean["channelId"], clean["partnerId"]))
        self.assertEqual(900000001, clean["client"]["id"])

    def test_the_identifier_of_an_entry_of_a_playlist_goes(self):
        clean = self.sanitize({"items": [{"item": {"id": 5, "itemUuid": "aaaabbbb-cccc-4ddd-8eee-ffff00001111"}}]})
        self.assertEqual("00000000-0000-4000-a000-000000000001", clean["items"][0]["item"]["itemUuid"])

    def test_the_user_id_of_another_person_goes_in_an_answer_of_the_catalogue_too(self):
        raw = {"playlist": {"uuid": "p-1", "creator": {"id": 5551234}}, "creators": [{"id": 5551235}], "artists": [{"id": 77, "userId": 5551234}], "curators": [{"userId": "5551236"}],
               "editorial": {"creator": {"id": 0}}, "nobody": {"creator": {"id": None}, "userId": None}}
        clean = self.sanitize(raw)
        self.assertNotIn("555123", json.dumps(clean))
        self.assertEqual(clean["playlist"]["creator"]["id"], clean["artists"][0]["userId"])
        self.assertEqual(3, len({clean["playlist"]["creator"]["id"], clean["creators"][0]["id"], int(clean["curators"][0]["userId"])} - {ACCOUNT_ID}))
        self.assertEqual((77, 0, None), (clean["artists"][0]["id"], clean["editorial"]["creator"]["id"], clean["nobody"]["creator"]["id"]))


class PageTest(unittest.TestCase):
    """The names of pages and of their parts, and the checksum in the identifier of a module."""

    PAGE, MODULE, DATA = "aaaa1111-0000-4aaa-8aaa-aaaaaaaaaaaa", "bbbb2222-0000-4bbb-8bbb-bbbbbbbbbbbb", "cccc3333-0000-4ccc-8ccc-cccccccccccc"

    @staticmethod
    def encode(parts):
        return base64.b64encode(json.dumps(parts, separators=(",", ":")).encode("ascii")).decode("ascii")

    def test_the_identifier_of_a_module_loses_its_checksum_and_the_names_of_the_page(self):
        raw = {"id": self.encode({"p": self.PAGE, "pV": 6}), "rows": [{"modules": [{"id": self.encode({"p": self.PAGE, "pV": 6, "m": self.MODULE, "mV": 2, "mH": "1a2b3c4d"})}]}],
               "targetModuleId": self.encode({"p": self.PAGE, "pV": 6, "m": self.MODULE, "mV": 2, "mH": "5e6f7a8b"})}
        clean = sanitize(raw)
        module = json.loads(base64.b64decode(clean["rows"][0]["modules"][0]["id"]))
        self.assertEqual({"p": "00000000-0000-4000-b000-000000000001", "pV": 1, "m": "00000000-0000-4000-b000-000000000002", "mV": 1, "mH": "00000000"}, module)
        self.assertEqual({"p": module["p"], "pV": 1}, json.loads(base64.b64decode(clean["id"])))
        self.assertEqual(clean["rows"][0]["modules"][0]["id"], clean["targetModuleId"])
        self.assertEqual(clean, sanitize(clean))

    def test_the_address_of_a_page_gets_the_same_names_as_its_identifier(self):
        address = f"pages/single-module-page/{self.PAGE}/6/{self.MODULE}/2?artistId=10249"
        clean = sanitize({"id": self.encode({"p": self.PAGE, "pV": 6}), "selfLink": address, "dataApiPath": f"pages/data/{self.DATA}?artistId=10249", "apiPath": "pages/genre_pop"})
        page = json.loads(base64.b64decode(clean["id"]))["p"]
        self.assertEqual(f"pages/single-module-page/{page}/1/00000000-0000-4000-b000-000000000002/1?artistId=10249", clean["selfLink"])
        self.assertEqual(("pages/data/00000000-0000-4000-b000-000000000003?artistId=10249", "pages/genre_pop"), (clean["dataApiPath"], clean["apiPath"]))
        self.assertEqual(clean, sanitize(clean))

    def test_a_new_page_next_to_a_clean_one_gets_a_name_of_its_own(self):
        clean = sanitize({"apiPath": f"pages/data/{self.DATA}", "dataApiPath": "pages/data/00000000-0000-4000-b000-000000000001", "id": self.encode({"p": "00000000-0000-4000-b000-000000000004"})})
        self.assertEqual("pages/data/00000000-0000-4000-b000-000000000005", clean["apiPath"])

    def test_text_in_base64_that_is_no_identifier_of_a_page_stays(self):
        raw = {"key": self.encode({"other": 1}), "type": "eyJub3QganNvbg=="}
        self.assertEqual(raw, sanitize(raw))


class DatesTest(unittest.TestCase):
    """The dates say when the account made, changed or saved something."""

    def test_each_date_becomes_a_fixed_one_in_its_own_format(self):
        formats = {"created": "2024-05-06T07:08:09.010+0000", "dateAdded": "2024-05-06T07:08:09.01Z", "addedAt": "2024-05-06T07:08:09+02:00", "lastUpdated": "2024-05-06",
                   "lastModifiedAt": "2024-05-06T07:08", "lastItemAddedAt": 1714979289010, "updated": 1714979289, "savedAt": "1714979289"}
        expected = {"created": "2020-01-01T00:00:00.000+0000", "dateAdded": "2020-01-01T00:00:00.00Z", "addedAt": "2020-01-01T00:00:00+00:00", "lastUpdated": "2020-01-01",
                    "lastModifiedAt": "2020-01-01T00:00", "lastItemAddedAt": 1577836800000, "updated": 1577836800, "savedAt": "1577836800"}
        for key, date in formats.items():
            with self.subTest(key=key):
                self.assertEqual({key: expected[key]}, sanitize({key: date}))

    def test_the_dates_keep_their_order_and_the_same_date_stays_the_same_in_every_format(self):
        raw = {"items": [{"created": "2025-03-04T05:06:07.089+0000", "item": {"id": 1}}, {"created": "2023-02-01T03:04:05.006+0000", "item": {"id": 2}},
                         {"created": "2025-03-04T06:06:07.089+01:00", "item": {"id": 3}}], "lastUpdated": 1741064767089, "lastModifiedAt": "2025-03-04T05:06:07.090+0000"}
        clean = sanitize(raw)
        self.assertEqual(["2020-01-02T00:00:00.000+0000", "2020-01-01T00:00:00.000+0000", "2020-01-02T00:00:00.000+00:00"], [entry["created"] for entry in clean["items"]])
        self.assertEqual(1577836800000 + 86400000, clean["lastUpdated"])
        self.assertEqual("2020-01-03T00:00:00.000+0000", clean["lastModifiedAt"])

    def test_an_item_that_is_cut_leaves_no_gap_in_the_dates(self):
        raw = {"items": [{"created": "2026-12-0%dT00:00:00Z" % (9 - day)} for day in range(5)]}
        self.assertEqual(["2020-01-02T00:00:00Z", "2020-01-01T00:00:00Z"], [entry["created"] for entry in sanitize(raw, items=2)["items"]])

    def test_a_date_under_a_key_that_is_not_known_and_inside_a_text_goes_too(self):
        clean = sanitize({"seen": "2025-03-04T05:06:07Z", "note": "since 2025-03-04, again", "at": ["2025-03-04"], "tag": "x-1741064767089"})
        self.assertEqual({"seen": "2020-01-02T00:00:00Z", "note": "since 2020-01-01, again", "at": ["2020-01-01"], "tag": "x-1578009600000"}, clean)

    def test_the_dates_of_the_catalogue_stay(self):
        raw = {"releaseDate": "2002-02-26", "streamStartDate": "2019-07-12T00:00:00.000+0000", "album": {"releaseDate": "2026-07-09T00:00:00.000+0000"}}
        self.assertEqual(raw, sanitize(raw, of_account=True))

    def test_a_number_that_is_no_date_stays(self):
        raw = {"id": 1741064767, "duration": 1741064, "bitrate": 1741064767, "key": "17410647670001", "expires": 0, "added": True}
        self.assertEqual(raw, sanitize(raw))

    def test_a_date_that_no_calendar_has_goes_too(self):
        self.assertEqual({"created": "2020-01-01T00:00:00Z"}, sanitize({"created": "2026-02-31T10:00:00Z"}))


class ItemsOfTheAccountTest(unittest.TestCase):
    """What an answer lists because the account saved, made or played it."""

    MIX = "016cdcdcdcdcdcdcdcdcdcdcdcdcdc"

    def sanitize(self, raw, kept=()):
        return sanitize(raw, sanitizer=Sanitizer(3, "424242", kept), of_account=True)

    def test_the_identifiers_of_the_items_go_wherever_they_are(self):
        raw = {"pagedList": {"dataApiPath": "pages/data/x?albumId=123456780", "items": [
            {"id": 123456789, "artist": {"id": 2345678}, "album": {"id": 123456780}, "mixes": {"TRACK_MIX": "001abababababababababababababc"}},
            {"id": self.MIX}, {"uuid": "abcd1234-0000-4abc-8abc-abcdabcdabcd", "creator": {"id": 0}}]}}
        clean = self.sanitize(raw)
        text = json.dumps(clean)
        for real in ("123456789", "2345678", "123456780", "001abababababababababababababc", self.MIX, "abcd1234"):
            self.assertNotIn(real, text)
        song, mix, playlist = clean["pagedList"]["items"]
        self.assertEqual("pages/data/x?albumId=%d" % song["album"]["id"], clean["pagedList"]["dataApiPath"])
        self.assertEqual(3, len({song["id"], song["artist"]["id"], song["album"]["id"]}))
        self.assertRegex(mix["id"], r"^fff0{26}\d$")
        self.assertEqual("00000000-0000-4000-9000-000000000001", playlist["uuid"])
        self.assertEqual(0, playlist["creator"]["id"])

    def test_an_item_that_the_recording_chose_itself_stays(self):
        raw = {"items": [{"item": {"id": 112706877, "mixes": {"TRACK_MIX": "00188faa4c02e6e6bb68458c5be9e6"}}}, {"item": {"id": 123456789}}]}
        first, second = (entry["item"] for entry in self.sanitize(raw, kept=("112706877",))["items"])
        self.assertEqual(raw["items"][0]["item"], first)
        self.assertEqual(900000001, second["id"])

    def test_a_number_that_is_like_an_identifier_and_names_nothing_stays(self):
        clean = self.sanitize({"items": [{"id": 187}, {"id": 2002}, {"id": 5, "duration": 187, "releaseDate": "2002-02-26", "streamStartDate": "2002-02-26T00:00:00.000+0000"}]}, ("5",))
        self.assertEqual({"id": 5, "duration": 187, "releaseDate": "2002-02-26", "streamStartDate": "2002-02-26T00:00:00.000+0000"}, clean["items"][2])

    # Two items of each kind that differ in every value, also in what is missing. The answers for them must be the same after the sanitizer.
    PAIRS = {
        "a saved track": (
            {"created": "2024-05-06T07:08:09.010+0000", "item": {
                "id": 123456789, "title": "Real Song", "duration": 211, "replayGain": -7.31, "peak": 0.912345, "streamStartDate": "2021-02-03T00:00:00.000+0000", "trackNumber": 7, "volumeNumber": 2,
                "version": "Live", "popularity": 41, "copyright": "Real Records", "bpm": 97, "key": "F#", "keyScale": "MINOR", "isrc": "QM1", "explicit": True, "allowStreaming": False, "ai": True,
                "audioQuality": "HIGH", "audioModes": ["DOLBY_ATMOS", "STEREO"], "mediaMetadata": {"tags": []}, "artist": {"id": 10249, "name": "Real", "handle": "real", "picture": None},
                "artists": [{"id": 10249, "name": "Real", "type": "MAIN", "userId": 5551234}, {"id": 2345678, "name": "Other", "type": "FEATURED"}], "unknown": 3, "other": True, "more": None,
                "album": {"id": 123456780, "title": "Real Song", "releaseDate": "2021-02-03"}, "mixes": {"TRACK_MIX": "001abababababababababababababc"}}},
            {"created": "2025-05-06T07:08:09.010+0000", "item": {
                "id": 34567, "title": "A", "duration": 33, "replayGain": None, "peak": 1.0, "streamStartDate": "2001-02-03T00:00:00.000+0000", "trackNumber": 1, "volumeNumber": 1,
                "version": None, "popularity": 0, "copyright": None, "bpm": None, "key": None, "keyScale": None, "isrc": "", "explicit": False, "allowStreaming": True, "ai": False,
                "audioQuality": "LOSSLESS", "audioModes": ["STEREO"], "mediaMetadata": {"tags": ["LOSSLESS"]}, "artist": {"id": 88, "name": "B", "handle": None, "picture": "ab-cd"},
                "artists": [{"id": 88, "name": "B", "type": "MAIN", "userId": None}], "unknown": 4, "other": False, "more": "",
                "album": {"id": 99, "title": "C", "releaseDate": "1999-12-31"}, "mixes": {"TRACK_MIX": "001cdcdcdcdcdcdcdcdcdcdcdcdcdc"}}}),
        "an album": (
            {"id": 123456780, "title": "Real", "type": "SINGLE", "duration": 3333, "numberOfTracks": 19, "numberOfVolumes": 2, "releaseDate": "2021-02-03", "upc": "1", "cover": None, "ai": True},
            {"id": 5, "title": "B", "type": "ALBUM", "duration": 100, "numberOfTracks": 1, "numberOfVolumes": 1, "releaseDate": "1999-12-31", "upc": None, "cover": "ab-cd", "ai": False}),
        "an artist": (
            {"id": 2345678, "name": "Real", "artistTypes": ["ARTIST", "OTHER"], "popularity": 71, "artistRoles": [{"categoryId": 5, "category": "Real role"}, {"categoryId": 6}],
             "picture": None},
            {"id": 6, "name": "B", "artistTypes": ["ARTIST"], "popularity": 22, "artistRoles": [], "picture": "ab-cd"}),
        "a playlist of the account": (
            {"type": "USER_CREATED", "playlist": {"uuid": "aaaabbbb-cccc-4ddd-8eee-ffff00001111", "creator": {"id": 424242, "name": "Real"}, "numberOfTracks": 44, "duration": 8080,
                                                  "description": "Real", "publicPlaylist": True, "created": "2024-01-01", "lastUpdated": "2024-02-02", "lastItemAddedAt": "2024-02-01"}},
            {"type": "USER_CREATED", "playlist": {"uuid": "aaaabbbb-cccc-4ddd-8eee-ffff00002222", "creator": {"id": 424242, "name": None}, "numberOfTracks": 0, "duration": 0,
                                                  "description": "", "publicPlaylist": False, "created": "2025-03-03", "lastUpdated": "2025-03-03", "lastItemAddedAt": "2025-03-03"}}),
        "a folder": (
            {"trn": "trn:folder:aaaabbbb-cccc-4ddd-8eee-ffff00003333", "itemType": "FOLDER", "name": "Real", "data": {"id": "aaaabbbb-cccc-4ddd-8eee-ffff00003333", "totalNumberOfItems": 4}},
            {"trn": "trn:folder:aaaabbbb-cccc-4ddd-8eee-ffff00004444", "itemType": "FOLDER", "name": "B", "data": {"id": "aaaabbbb-cccc-4ddd-8eee-ffff00004444", "totalNumberOfItems": 0}}),
        "a mix": (
            {"id": MIX, "title": "Real", "mixType": "HISTORY_MONTHLY_MIX", "description": None, "graphic": {"images": [{"id": "ab-1", "vibrantColor": "#112233"}, {"id": "ab-2"}]}},
            {"id": "016efefefefefefefefefefefefefe", "title": "B", "mixType": "DAILY_MIX", "description": "B", "graphic": {"images": [{"id": "cd-1", "vibrantColor": None}]}}),
    }

    def test_nothing_of_an_item_tells_it_from_another_one(self):
        for kind, pair in self.PAIRS.items():
            with self.subTest(kind=kind):
                first, second = (self.sanitize({"totalNumberOfItems": total, "items": [item]}, ("10249",)) for item, total in zip(pair, (57, 1049)))
                self.assertEqual(first, second)
                self.assertNotIn("Real", json.dumps(first))
                self.assertEqual(first, sanitize(first, sanitizer=Sanitizer(3), of_account=True))

    def test_what_is_cut_leaves_no_gap_in_the_identifiers(self):
        raw = {"items": [{"id": 1000 + n, "artists": [{"id": 2000 + n}, {"id": 3000 + n}]} for n in range(40)], "lists": [{"id": 5000}]}
        self.assertEqual([900000001 + n for n in range(7)], [int(number) for number in re.findall(r"9\d{8}", json.dumps(self.sanitize(raw)))])

    def test_an_item_keeps_its_keys_and_values_of_the_same_kind(self):
        raw = self.PAIRS["a saved track"][0]
        clean = self.sanitize({"items": [raw]})["items"][0]
        self.assertEqual(set(raw["item"]), set(clean["item"]))
        self.assertEqual((180, -9.0, 0.9, "2020-01-01", 1, False), (*(clean["item"][key] for key in ("duration", "replayGain", "peak")), clean["item"]["album"]["releaseDate"],
                                                                      clean["item"]["trackNumber"], clean["item"]["explicit"]))
        self.assertEqual((None, None), (clean["item"]["unknown"], clean["item"]["other"]))
        self.assertEqual("2020-01-01T00:00:00.000+0000", clean["created"])

    def test_what_a_row_of_a_page_was_made_from_goes_also_when_the_recording_knows_it(self):
        module = {"type": "ALBUM_LIST", "title": "Because you listened to Real", "header": {"type": "ALBUM", "title": "Real", "numberOfTracks": 19},
                  "pagedList": {"dataApiPath": "pages/data/x?albumId=112706876", "items": [], "totalNumberOfItems": 0}}
        clean = self.sanitize({"rows": [{"modules": [module]}]}, ("112706876",))["rows"][0]["modules"][0]
        self.assertEqual({"type": "ALBUM", "title": "Example title 0", "numberOfTracks": 10}, clean["header"])
        self.assertEqual("pages/data/x?albumId=900000001", clean["pagedList"]["dataApiPath"])
        self.assertEqual(0, clean["pagedList"]["totalNumberOfItems"])

    def test_the_totals_of_the_lists_are_made_up_and_each_list_of_a_page_has_another_one(self):
        lists = [{"pagedList": {"limit": 15, "totalNumberOfItems": total, "items": [{"id": number} for number in range(1, total + 1)]}} for total in (9, 9, 1)]
        clean = self.sanitize({"rows": [{"modules": lists}]})
        self.assertEqual([(3, 4), (3, 5), (1, 4)], [(len(part["pagedList"]["items"]), part["pagedList"]["totalNumberOfItems"]) for part in clean["rows"][0]["modules"]])

    def test_an_answer_of_the_catalogue_keeps_its_identifiers(self):
        raw = {"id": 123456789, "artist": {"id": 2345678}, "mixes": {"TRACK_MIX": "001abababababababababababababc"}}
        self.assertEqual(raw, sanitize(raw, user_id="424242"))


class ExchangeTest(unittest.TestCase):
    """A recorded exchange, with the request and the ETag."""

    def exchange(self, path, etag=None, body=None, request="GET v1 x"):
        return dict({"request": request, "path": path, "status": 200}, **({"etag": etag} if etag else {}), **({"body": body} if body is not None else {}))

    def test_an_etag_that_is_a_time_becomes_a_fixed_one_in_the_order_of_the_dates_of_the_answer(self):
        clean = sanitize_exchange(self.exchange("v1/users/{user}/favorites/tracks", '"1741064767075"', {"items": [{"created": "2025-03-04T05:06:07.089+0000"}]}), Sanitizer(3))
        self.assertEqual('"1577836800000"', clean["etag"])
        self.assertEqual("2020-01-02T00:00:00.000+0000", clean["body"]["items"][0]["created"])

    def test_an_etag_without_an_answer_becomes_a_fixed_one(self):
        self.assertEqual('"1577836800000"', sanitize_exchange(self.exchange("v1/playlists/{playlist}", '"1741064767075"'), Sanitizer(3))["etag"])

    def test_an_etag_that_is_a_checksum_goes(self):
        for path in ("v2/my-collection/playlists/folders?folderId=root", "v1/pages/for_you", "v1/pages/my_collection_my_mixes", "v1/pages/home", "v1/albums/1/credits"):
            for etag in ('"123454321"', '"-987654321"', 'W/"0123456789abcdef"'):
                self.assertEqual('"example-etag-1"', sanitize_exchange(self.exchange(path, etag, {"id": "x"}), Sanitizer(3))["etag"], path)

    def test_each_list_of_the_library_has_a_total_of_its_own(self):
        lists = ("v1/users/{user}/favorites/tracks", "v1/users/{user}/favorites/albums", "v1/users/{user}/favorites/artists", "v1/users/{user}/playlistsAndFavoritePlaylists",
                 "v2/my-collection/playlists/folders?folderId=root")
        body = {"limit": 50, "totalNumberOfItems": 43, "items": [{"id": 34567890}, {"id": 34567891}]}
        self.assertEqual([21, 22, 23, 24, 25], [sanitize_exchange(self.exchange(path, body=body), Sanitizer(3))["body"]["totalNumberOfItems"] for path in lists])

    def test_what_the_recording_made_keeps_its_size_and_loses_its_identifier(self):
        playlist = {"uuid": "aaaabbbb-cccc-4ddd-8eee-ffff00001111", "numberOfTracks": 1, "duration": 198, "creator": {"id": 424242}}
        clean = {**playlist, "uuid": "00000000-0000-4000-9000-000000000001", "creator": {"id": ACCOUNT_ID}}
        for path in ("v1/users/{user}/playlists?countryCode={country}", "v1/playlists/{playlist}?countryCode={country}"):
            self.assertEqual(clean, sanitize_exchange(self.exchange(path, body=playlist), Sanitizer(3, "424242"))["body"], path)
        listed = {"totalNumberOfItems": 1, "items": [{"data": playlist}]}
        self.assertEqual({"totalNumberOfItems": 1, "items": [{"data": clean}]},
                         sanitize_exchange(self.exchange("v2/my-collection/playlists/folders?folderId={folder}", body=listed), Sanitizer(3, "424242"))["body"])
        self.assertEqual(10, sanitize_exchange(self.exchange("v2/my-collection/playlists/folders?folderId=root", body=listed), Sanitizer(3, "424242"))["body"]["items"][0]["data"]["numberOfTracks"])

    def test_the_address_of_an_exchange_names_no_page_of_the_service(self):
        path = "v1/pages/data/cccc3333-0000-4ccc-8ccc-cccccccccccc?artistId=10249&countryCode={country}"
        clean = sanitize_exchange(self.exchange(path, body={"dataApiPath": path[3:]}), Sanitizer(3))
        self.assertEqual("v1/pages/data/00000000-0000-4000-b000-000000000001?artistId=10249&countryCode={country}", clean["path"])
        self.assertEqual(clean["path"][3:], clean["body"]["dataApiPath"])

    def test_the_address_tells_whether_the_items_are_those_of_the_account(self):
        for path, expected in (("v1/users/{user}/favorites/artists", 900000001), ("v1/playlists/{playlist}/items", 900000001), ("v1/sessions", 900000001),
                               ("v1/artists/34567890/radio", 34567890), ("v1/pages/explore", 34567890)):
            self.assertEqual(expected, sanitize_exchange(self.exchange(path, body={"items": [{"id": 34567890}]}), Sanitizer(3))["body"]["items"][0]["id"], path)

    def test_a_clean_exchange_comes_out_as_it_is(self):
        manifest = base64.b64encode(b'<MPD><BaseURL>https://cdn.tidal.test/a/?token=SECRET</BaseURL><S media="https://cdn.tidal.test/$Number$?token=SECRET"/></MPD>').decode("ascii")
        body = {"title": "Real", "url": "https://tidal.test/1", "cover": "ab-cd", "isrc": "QM1", "email": "real@mail.test", "sessionId": "abc", "countryCode": "NZ", "userId": 424242,
                "vibrantColor": "#123456", "itemUuid": "aaaabbbb-cccc-4ddd-8eee-ffff00001111", "lyrics": "One\n\nTwo\n", "manifest": manifest, "channelId": 7,
                "items": [{"uuid": "abcd1234-0000-4abc-8abc-abcdabcdabcd", "name": "Mine", "creator": {"id": 424242}, "created": "2025-03-04T05:06:07.089+0000"},
                          {"id": 34567890, "userId": 777, "name": "Theirs", "mixes": {"ARTIST_MIX": "000efefefefefefefefefefefefefc"}, "lastUpdated": 1741064767089}]}
        token = {"access_token": "real", "expires_in": 60, "user_id": 424242, "user": {"userId": 424242, "email": "real@mail.test", "created": 1500000000000}}
        for exchange in (self.exchange("v1/users/{user}/favorites/tracks", '"0123456789abcdef"', body), self.exchange("v1/playlists/{playlist}", '"1741064767075"', body),
                         self.exchange("v1/oauth2/token", None, token, "POST auth token")):
            once = sanitize_exchange(exchange, Sanitizer(3, "424242"))
            self.assertNotEqual(exchange, once)
            self.assertEqual(once, sanitize_exchange(once, Sanitizer(3)), exchange["path"])

    def test_text_that_is_made_up_already_and_new_text_never_get_the_same_name(self):
        clean = sanitize({"items": [{"title": "New"}, {"title": "Example title 1"}, {"title": "Example title 2"}]})
        self.assertEqual(["Example title 3", "Example title 1", "Example title 2"], [item["title"] for item in clean["items"]])

    def test_a_made_up_user_stays_and_is_not_the_account(self):
        self.assertEqual({"userId": OTHER_USER_ID + 1}, sanitize({"userId": OTHER_USER_ID + 1}))
        self.assertEqual({"userId": ACCOUNT_ID}, sanitize({"userId": ACCOUNT_ID}))


if __name__ == "__main__":
    unittest.main()
