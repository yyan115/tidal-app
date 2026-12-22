"""Tests of record_answers.py against a stand-in server on this computer. No test contacts the internet.

The stand-in keeps an account in memory: a saved track, a playlist, and the lists of the library. Each test starts from the same account, runs the recorder and
reads the account again, so that a change that is not taken back shows as a difference.
"""
import base64
import http.server
import io
import json
import os
import pathlib
import re
import shutil
import sys
import tempfile
import threading
import unittest
import urllib.parse

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import record_answers as recorder  # noqa: E402
import tidal_service_check as service  # noqa: E402

USER = "424242"
COUNTRY = "NZ"
ACCESS = "stand-in-access-token-7f3a"
REFRESH = "stand-in-refresh-token-91bc"
ROTATED = "stand-in-refresh-token-rotated-22de"
SESSION_ID = "stand-in-session-id-5d6e7f"
EMAIL = "person@mail.test"
NAME = "Real Person"
OWN_PLAYLIST = "11111111-aaaa-4000-8000-00000000real"
OWN_TITLE = "My private playlist"
SAVED_TRACK = "900"


def song(identifier):
    return {"id": int(identifier), "title": "Real song " + str(identifier), "duration": 187, "artists": [{"id": 5, "name": "Real artist"}], "album": {"id": 6, "title": "Real album"}}


class Account:
    """The state of the stand-in. A test compares it before and after."""

    def __init__(self):
        self.favorites = {"tracks": [SAVED_TRACK], "albums": [], "artists": [], "playlists": []}
        self.playlists = {OWN_PLAYLIST: {"title": OWN_TITLE, "tracks": [], "version": 1, "folder": "root"}}
        self.folders = {}

    def view(self):
        return json.dumps({"favorites": self.favorites, "playlists": self.playlists, "folders": self.folders}, sort_keys=True)


class StandIn:
    def __init__(self):
        self.account = Account()
        self.requests = []
        self.fail = {}
        self.rotate = False
        self.silent_create = False
        self.extra = None
        self.counter = 0
        self.lock = threading.Lock()
        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), self.handler())
        self.thread = threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True)

    def start(self):
        self.thread.start()
        return "http://127.0.0.1:%d" % self.server.server_address[1]

    def stop(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(5)

    def handler(self):
        stand_in = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, *arguments):
                pass

            def answer(self, status, body=None, headers=None):
                data = b"" if body is None else json.dumps(body).encode("utf-8")
                self.send_response(status)
                self.send_header("Content-Length", str(len(data)))
                self.send_header("Content-Type", "application/json")
                for name, value in (headers or {}).items():
                    self.send_header(name, value)
                self.end_headers()
                self.wfile.write(data)

            def handle_any(self):
                length = int(self.headers.get("Content-Length") or 0)
                form = dict(urllib.parse.parse_qsl(self.rfile.read(length).decode("utf-8")))
                parts = urllib.parse.urlsplit(self.path)
                query = dict(urllib.parse.parse_qsl(parts.query, keep_blank_values=True))
                with stand_in.lock:
                    stand_in.requests.append((self.command, parts.path, self.headers.get("Authorization")))
                    try:
                        status, body, headers = stand_in.route(self.command, parts.path, query, form, self.headers)
                    except Exception as error:  # a fault of the stand-in must show in the test, so it answers 599
                        status, body, headers = 599, {"stand-in fault": repr(error)}, {}
                self.answer(status, body, headers)

            do_GET = do_POST = do_PUT = do_DELETE = handle_any

        return Handler

    def route(self, method, path, query, form, headers):
        for (wanted, pattern), status in self.fail.items():
            if wanted == method and re.search(pattern, path):
                return status, {"status": status, "userMessage": "failed"}, {}
        if path == "/oauth2/token":
            if form.get("refresh_token") != REFRESH:
                return 400, {"error": "invalid_grant"}, {}
            answer = {"access_token": ACCESS, "token_type": "Bearer", "expires_in": 86400, "scope": "r_usr w_usr",
                      "user": {"userId": int(USER), "email": EMAIL, "countryCode": COUNTRY, "firstName": "Real", "fullName": NAME, "created": 1500000000000, "newUser": False}}
            if self.rotate:
                answer["refresh_token"] = ROTATED
            return 200, answer, {}
        if headers.get("Authorization") != "Bearer " + ACCESS:
            return 401, {"status": 401}, {}
        parts = path.split("/")
        route = "/".join(parts[2:])
        account = self.account
        if method == "GET" and route == "sessions":
            return 200, {"sessionId": SESSION_ID, "userId": int(USER), "countryCode": COUNTRY, "client": {"id": 9, "name": "Real client"}}, {}
        if route == "users/" + USER + "/playlists":
            return self.playlist(method, [USER], query, form, headers)
        if route.startswith("users/" + USER + "/"):
            return self.library(method, route.split("/")[2:], query, form)
        if route.startswith("playlists/") and (route.split("/")[1] in account.playlists or method != "GET"):
            return self.playlist(method, route.split("/")[1:], query, form, headers)
        if route.startswith("my-collection/playlists/folders"):
            return self.folders(method, route.rsplit("/", 1)[-1], query)
        if method == "GET" and re.fullmatch(r"tracks/\d+/lyrics", route):
            if route.startswith("tracks/156230"):
                return 404, {"status": 404, "subStatus": 11001, "userMessage": "No lyrics"}, {}
            return 200, {"lyrics": "First words\nSecond words", "subtitles": "[00:01.00]First words\n[00:03.00]Second words", "lyricsProvider": "Provider", "isRightToLeft": False}, {}
        if method == "GET" and route.endswith("playbackinfopostpaywall"):
            manifest = {"mimeType": "audio/flac", "codecs": "flac", "encryptionType": "NONE", "urls": ["https://audio.cdn.test/stream.flac?token=SECRET-TOKEN"]}
            return 200, {"trackId": 112706877, "assetPresentation": "FULL", "audioQuality": "LOSSLESS", "manifestMimeType": "application/vnd.tidal.bts",
                         "manifest": base64.b64encode(json.dumps(manifest).encode()).decode(), "bitDepth": 16, "sampleRate": 44100}, {}
        if method == "GET" and route.startswith("pages/") and "/" not in route[6:]:
            modules = [{"type": "TRACK_LIST", "title": "Top Tracks", "showMore": {"apiPath": "pages/single-module-page/x"},
                        "pagedList": {"dataApiPath": "pages/data/tracks?artistId=10249", "items": [song("1")], "totalNumberOfItems": 1}},
                       {"type": "ALBUM_LIST", "title": "Albums", "pagedList": {"dataApiPath": "pages/data/albums?artistId=10249", "items": [{"id": 2, "title": "Real album"}]}}]
            return 200, dict({"id": "p", "title": "Page", "rows": [{"modules": modules}]}, **({"note": self.extra} if self.extra else {})), {}
        if method == "GET" and "/items" in route and route.startswith("playlists/"):
            return 200, {"totalNumberOfItems": 2, "items": [{"item": song("1")}, {"item": song("2")}]}, {}
        if method == "GET":
            body = {"id": 1, "title": "Real public title", "totalNumberOfItems": 3, "items": [{"item": song("1")}, {"item": song("2")}, {"item": song("3")}]}
            if self.extra:
                body["note"] = self.extra
            return 200, body, {}
        return 404, {"status": 404}, {}

    def library(self, method, rest, query, form):
        account = self.account
        kind = rest[-1] if len(rest) < 2 else rest[1]
        if method == "GET" and kind == "playlistsAndFavoritePlaylists":
            own = [{"type": "USER", "playlist": {"uuid": uuid, "title": value["title"], "creator": {"id": int(USER)}, "lastUpdated": "2026-01-01T00:00:00.000+0000"}}
                   for uuid, value in account.playlists.items() if value["title"] == OWN_TITLE or value["title"].startswith(recorder.PREFIX)]
            saved = [{"type": "FAVORITE", "playlist": {"uuid": uuid, "title": "Real public playlist", "creator": {"id": 0}}} for uuid in account.favorites["playlists"]]
            entries = (own + saved)[int(query.get("offset", 0)):][:int(query.get("limit", 50))]
            return 200, {"totalNumberOfItems": len(own + saved), "items": entries}, {}
        if method == "GET":
            ids = account.favorites[kind][int(query.get("offset", 0)):][:int(query.get("limit", 100))]
            wrap = (lambda value: {"created": "2026-01-01T00:00:00.000+0000", "item": song(value)}) if kind == "tracks" else (lambda value: {"item": {"id": int(value), "title": "Real " + kind}})
            return 200, {"totalNumberOfItems": len(account.favorites[kind]), "items": [wrap(value) for value in ids]}, {}
        if method == "POST":
            value = next(iter(form.values()))
            if value not in account.favorites[kind]:
                account.favorites[kind].append(value)
            return 200, {"lastModifiedAt": "2026-01-01"}, {}
        if method == "DELETE":
            if rest[2] not in account.favorites[kind]:
                return 404, {"status": 404}, {}
            account.favorites[kind].remove(rest[2])
            return 200, {}, {}
        return 404, {}, {}

    def playlist(self, method, rest, query, form, headers):
        account = self.account
        if rest[0] == USER:
            self.counter += 1
            uuid = "22222222-bbbb-4000-8000-%012d" % self.counter
            account.playlists[uuid] = {"title": form["title"], "tracks": [], "version": 1, "folder": "root"}
            answer = {"uuid": uuid, "title": form["title"], "description": "", "creator": {"id": int(USER)}, "numberOfTracks": 0}
            if self.silent_create:
                answer.pop("uuid")
            return 201, answer, {}
        uuid = rest[0]
        playlist = account.playlists.get(uuid)
        if playlist is None:
            return 404, {"status": 404}, {}
        etag = '"%d"' % playlist["version"]
        if len(rest) == 1:
            if method == "GET":
                return 200, {"uuid": uuid, "title": playlist["title"], "numberOfTracks": len(playlist["tracks"]), "creator": {"id": int(USER)}}, {"ETag": etag}
            if method == "POST":
                playlist["title"] = form["title"]
                return 200, {}, {}
            if method == "DELETE":
                del account.playlists[uuid]
                return 204, None, {}
        if method == "GET":
            offset, limit = int(query.get("offset", 0)), int(query.get("limit", 100))
            return 200, {"totalNumberOfItems": len(playlist["tracks"]), "items": [{"item": song(value), "type": "track"} for value in playlist["tracks"][offset:][:limit]]}, {}
        if headers.get("If-None-Match") != etag:
            return 412, {"status": 412}, {}
        playlist["version"] += 1
        if len(rest) == 2:
            playlist["tracks"].insert(int(form["toIndex"]), form["trackIds"])
        elif method == "POST":
            playlist["tracks"].insert(int(form["toIndex"]), playlist["tracks"].pop(int(rest[2])))
        else:
            playlist["tracks"].pop(int(rest[2]))
        return 200, {"lastUpdated": 1}, {"ETag": '"%d"' % playlist["version"]}

    def folders(self, method, last, query):
        account = self.account
        if method == "GET":
            wanted = query.get("folderId", "root")
            items = [{"itemType": "PLAYLIST", "data": {"uuid": uuid, "title": value["title"], "creator": {"id": int(USER)}}} for uuid, value in account.playlists.items()
                     if value["folder"] == wanted]
            if wanted == "root":
                items += [{"itemType": "FOLDER", "trn": "trn:folder:" + identifier, "name": value, "data": {"id": identifier, "name": value, "totalNumberOfItems": 0}}
                          for identifier, value in account.folders.items()]
            return 200, {"items": items, "cursor": None}, {}
        if last == "create-folder":
            self.counter += 1
            identifier = "33333333-cccc-4000-8000-%012d" % self.counter
            account.folders[identifier] = query["name"]
            return 200, {"itemType": "FOLDER", "trn": "trn:folder:" + identifier, "name": query["name"], "data": {"id": identifier, "name": query["name"]}}, {}
        if last == "move":
            account.playlists[query["trns"].rsplit(":", 1)[-1]]["folder"] = query["folderId"]
        elif last == "rename":
            account.folders[query["trn"].rsplit(":", 1)[-1]] = query["name"]
        elif last == "remove":
            account.folders.pop(query["trns"].rsplit(":", 1)[-1], None)
        return 200, {}, {}


class RecorderTest(unittest.TestCase):
    def setUp(self):
        self.stand_in = StandIn()
        base = self.stand_in.start()
        self.addCleanup(self.stand_in.stop)
        self.endpoints = service.Endpoints(api=base + "/v1/", api_v2=base + "/v2/", auth=base + "/oauth2/", allow_plain_http=True, pause=0, timeout=10)
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        self.session_file = self.folder / "session.json"
        service.save_session(str(self.session_file), {"refreshToken": REFRESH, "userId": USER, "country": COUNTRY})
        self.out = self.folder / "recorded"
        self.sleeps = []

    def run_recorder(self, *arguments):
        output = io.StringIO()
        code = recorder.main(list(arguments) + ["--out", str(self.out)], {service.SESSION_VARIABLE: str(self.session_file)}, self.endpoints, self.sleeps.append, output)
        return code, output.getvalue()

    def written(self):
        return {path.name: path.read_text(encoding="utf-8") for path in self.out.glob("*.json")} if self.out.exists() else {}

    def methods(self):
        return {method for method, _, _ in self.stand_in.requests}

    def test_the_reads_send_nothing_but_reading_requests_and_the_token_refresh(self):
        code, output = self.run_recorder("reads")
        self.assertEqual(0, code, output)
        self.assertEqual({"GET", "POST"}, self.methods())
        self.assertEqual(["/oauth2/token"], [path for method, path, _ in self.stand_in.requests if method == "POST"])

    def test_the_reads_write_one_file_for_each_step_and_each_holds_its_request(self):
        code, output = self.run_recorder("reads")
        self.assertEqual(0, code, output)
        files = self.written()
        for name in ("token-refresh", "session", "folders-root", "page-explore", "page-show-more", "module-items-tracks", "album-tracks", "track-lyrics", "track-lyrics-missing", "track-playback-lossless",
                     "video-playback"):
            self.assertIn(name + ".json", files)
        album = json.loads(files["album-tracks.json"])
        self.assertEqual("GET v1 albums/{}/tracks", album["request"])
        self.assertEqual("v1/albums/112706876/tracks?countryCode={country}&limit=100&offset=0", album["path"])
        self.assertEqual(200, album["status"])
        self.assertEqual(3, album["body"]["totalNumberOfItems"])
        self.assertEqual(2, len(album["body"]["items"]))
        self.assertEqual("DYNAMIC moduleItems", json.loads(files["module-items-tracks.json"])["request"])
        self.assertEqual(404, json.loads(files["track-lyrics-missing.json"])["status"])

    def test_nothing_of_the_account_reaches_a_file(self):
        self.stand_in.rotate = True
        code, output = self.run_recorder("reads")
        self.assertEqual(0, code, output)
        everything = output + "".join(self.written().values())
        for secret in (USER, COUNTRY, ACCESS, REFRESH, ROTATED, SESSION_ID, EMAIL, NAME, "SECRET-TOKEN", "First words", "audio.cdn.test"):
            self.assertNotIn(secret, everything, secret)
        manifest = json.loads(self.written()["track-playback-lossless.json"])["body"]["manifest"]
        self.assertEqual(["https://example.invalid/audio/1"], json.loads(base64.b64decode(manifest))["urls"])

    def test_the_token_answer_is_recorded_with_its_shape_and_nothing_else(self):
        self.run_recorder("reads", "--only", "session")
        token = json.loads(self.written()["token-refresh.json"])
        self.assertEqual("POST auth token", token["request"])
        self.assertEqual("v1/oauth2/token", token["path"])
        self.assertEqual(86400, token["body"]["expires_in"])
        self.assertEqual({"access_token", "token_type", "expires_in", "scope", "user"}, set(token["body"]))
        self.assertNotIn("stand-in", json.dumps(token))
        self.assertIn("{refresh_token}", token["form"])

    def test_a_new_refresh_token_is_kept_for_the_next_run(self):
        self.stand_in.rotate = True
        self.run_recorder("reads", "--only", "session")
        self.assertEqual(ROTATED, service.load_session(str(self.session_file))["refreshToken"])
        self.assertEqual(0o600, os.stat(self.session_file).st_mode & 0o777)

    def test_the_pause_before_a_request_is_at_least_two_seconds_even_when_less_is_asked(self):
        self.run_recorder("reads", "--only", "session,album-info", "--pause", "0.1")
        self.assertEqual(2, len(self.sleeps))
        self.assertTrue(all(pause >= 2.0 for pause in self.sleeps), self.sleeps)

    def test_a_reading_step_that_fails_does_not_stop_the_others(self):
        self.stand_in.fail[("GET", r"/v1/albums/\d+/tracks$")] = 500
        code, output = self.run_recorder("reads")
        self.assertEqual(1, code, output)
        self.assertIn("The step album-tracks failed", output)
        files = self.written()
        self.assertNotIn("album-tracks.json", files)
        self.assertIn("album-credits.json", files)
        self.assertIn("video-playback.json", files)

    def test_a_run_stops_at_the_limit_and_sends_nothing_more(self):
        code, output = self.run_recorder("reads", "--budget", "5")
        self.assertEqual(3, code, output)
        self.assertEqual(5, len(self.stand_in.requests))
        self.assertIn("The limit of 5 requests is reached.", output)

    def test_the_limit_cannot_be_raised_above_150(self):
        recorded = recorder.Recorder(self.endpoints, {"refreshToken": REFRESH, "userId": USER, "country": COUNTRY}, ACCESS, self.out, budget=1000)
        self.assertEqual(150, recorded.budget)

    def test_an_answer_that_holds_the_token_is_not_written(self):
        self.stand_in.extra = ACCESS
        code, output = self.run_recorder("reads", "--only", "album-info")
        self.assertEqual(1, code, output)
        self.assertIn("still holds a token or an identifier of the session after the sanitizer (at .note)", output)
        self.assertNotIn("album-info.json", self.written())
        self.assertNotIn(ACCESS, output)

    def test_an_answer_that_names_the_user_in_a_field_that_is_not_known_is_not_written(self):
        self.stand_in.extra = "owner " + USER
        code, output = self.run_recorder("reads", "--only", "album-info")
        self.assertEqual(0, code, output)
        self.assertNotIn(USER, self.written()["album-info.json"])

    def test_a_page_of_the_account_that_still_holds_a_name_is_not_written(self):
        self.stand_in.extra = "Page"  # the title of the page, under a key that the sanitizer does not know
        code, output = self.run_recorder("reads", "--only", "page-for-you,page-my-mixes,page-explore")
        self.assertEqual(1, code, output)
        for name in ("page-for-you", "page-my-mixes"):
            self.assertIn("The answer for %s still holds a name from the library of the account" % name, output)
        self.assertEqual({"token-refresh.json", "page-explore.json"}, set(self.written()))

    def test_the_changes_end_with_the_account_as_it_began(self):
        before = self.stand_in.account.view()
        code, output = self.run_recorder("changes")
        self.assertEqual(0, code, output)
        self.assertEqual(before, self.stand_in.account.view())
        self.assertIn("The account after is the same as the account before.", output)
        self.assertEqual({"GET", "POST", "PUT", "DELETE"}, self.methods())

    def test_the_changes_are_recorded_and_hold_nothing_of_the_account(self):
        code, output = self.run_recorder("changes")
        self.assertEqual(0, code, output)
        files = self.written()
        for name in ("playlist-create", "playlist-own-info", "playlist-add-track", "playlist-own-items", "playlist-move-track", "playlist-remove-track", "playlist-rename",
                     "playlist-delete", "favorite-track-add", "favorite-track-remove", "favorite-playlist-add", "favorite-playlist-remove", "saved-tracks", "saved-tracks-probe",
                     "playlists-of-account", "folder-create", "folder-move-in", "folder-move-out", "folder-rename", "folder-remove", "folders-inside"):
            self.assertIn(name + ".json", files)
        everything = output + "".join(files.values())
        for private in (USER, OWN_PLAYLIST, OWN_TITLE, "22222222-bbbb", "33333333-cccc", ACCESS, "Real song"):
            self.assertNotIn(private, everything, private)
        own = json.loads(files["playlist-own-info.json"])
        self.assertEqual("GET v1 playlists/{}", own["request"])
        self.assertEqual("v1/playlists/{playlist}?countryCode={country}", own["path"])
        self.assertTrue(own["etag"])
        move = json.loads(files["playlist-move-track.json"])
        self.assertEqual("toIndex=1", move["form"])
        self.assertEqual("v1/playlists/{playlist}/items/0?countryCode={country}", move["path"])
        self.assertEqual("v2/my-collection/playlists/folders/move?countryCode={country}&folderId={folder}&trns=trn%3Aplaylist%3A{playlist}",
                         json.loads(files["folder-move-in.json"])["path"])

    def test_the_lists_of_the_account_hold_fixed_dates_and_facts_and_no_identifier_of_what_was_saved_before(self):
        self.stand_in.account.favorites["tracks"] = ["123456789"]
        code, output = self.run_recorder("changes", "--track", "555001")
        self.assertEqual(0, code, output)
        files = self.written()
        answer = json.loads(files["saved-tracks.json"])["body"]
        saved = answer["items"]
        self.assertEqual((555001, 187), (saved[1]["item"]["id"], saved[1]["item"]["duration"]))
        self.assertRegex(str(saved[0]["item"]["id"]), r"^90000000\d$")
        self.assertEqual((180, "Example title 0"), (saved[0]["item"]["duration"], saved[0]["item"]["title"]))
        self.assertEqual(21, answer["totalNumberOfItems"])
        self.assertEqual({"2020-01-01T00:00:00.000+0000"}, {entry["created"] for entry in saved})
        self.assertNotIn("123456789", "".join(files.values()))
        self.assertEqual([], recorder.dates_of_account("".join(files.values())))

    def test_a_file_that_still_holds_a_date_or_an_identifier_of_the_account_is_refused(self):
        recorded = recorder.Recorder(self.endpoints, {"refreshToken": REFRESH, "userId": USER, "country": COUNTRY}, ACCESS, self.out, log=lambda text: None)
        recorded.sanitizer.hide("123456789", "item")
        manifest = base64.b64encode(b'<MPD publishTime="2025-03-04T05:06:07Z"/>').decode("ascii")
        for line, problem in (('"created": "2025-03-04T05:06:07.089+0000"', "a date of the account"), ('"etag": "\\"1741064767075\\""', "a date of the account"),
                              ('"lastUpdated": 1741064767075', "a date of the account"), ('"manifest": "%s"' % manifest, "a date of the account"),
                              ('"apiPath": "pages/album?albumId=123456789"', "an identifier from the library of the account")):
            with self.subTest(line=line):
                self.assertEqual([problem], recorded.leaks("{\n %s\n}\n" % line, set()))
        for line in ('"created": "2020-01-02T00:00:00.000+0000"', '"etag": "\\"1577836800000\\""', '"releaseDate": "2026-07-09"', '"id": 123456788'):
            with self.subTest(line=line):
                self.assertEqual([], recorded.leaks("{\n %s\n}\n" % line, set()))

    def test_the_files_that_are_there_are_cleaned_again_without_a_session_and_without_a_request(self):
        self.session_file.unlink()
        self.out.mkdir()
        exchange = {"request": "GET v1 users/{}/favorites/tracks", "path": "v1/users/{user}/favorites/tracks?countryCode={country}", "status": 200, "etag": '"1741064767075"',
                    "body": {"items": [{"created": "2024-07-08T09:10:11.012+0000", "item": {"id": 123456789, "title": "Example title 5", "duration": 211}}]}}
        (self.out / "saved-tracks.json").write_text(recorder.written(exchange), encoding="utf-8")
        (self.out / "index.json").write_text('{"created": "2024-07-08"}', encoding="utf-8")
        self.assertEqual((0, "Cleaned saved-tracks.json\nFiles read: 1. Files changed: 1. Requests sent: 0.\n"), self.run_recorder("clean"))
        clean = json.loads(self.written()["saved-tracks.json"])
        self.assertEqual({"created": "2020-01-01T00:00:00.000+0000", "item": {"id": 900000001, "title": "Example title 0", "duration": 180}}, clean["body"]["items"][0])
        self.assertEqual('"1577923200000"', clean["etag"])
        self.assertEqual((0, "Files read: 1. Files changed: 0. Requests sent: 0.\n"), self.run_recorder("clean"))
        self.assertEqual('{"created": "2024-07-08"}', self.written()["index.json"])
        self.assertEqual([], self.stand_in.requests)

    def test_a_step_that_fails_in_the_middle_takes_back_everything_before_it(self):
        before = self.stand_in.account.view()
        self.stand_in.fail[("POST", r"/v1/playlists/[^/]+$")] = 500
        code, output = self.run_recorder("changes")
        self.assertEqual(1, code, output)
        self.assertEqual(before, self.stand_in.account.view())
        self.assertIn("A step stopped", output)
        self.assertIn("The account after is the same as the account before.", output)

    def test_a_fault_of_the_script_in_the_middle_takes_back_everything_too(self):
        before = self.stand_in.account.view()
        original = recorder.check_item
        self.addCleanup(setattr, recorder, "check_item", original)

        def broken(*arguments):
            raise KeyError("a fault")

        recorder.check_item = broken
        with self.assertRaises(KeyError):
            self.run_recorder("changes")
        self.assertEqual(before, self.stand_in.account.view())

    def test_a_folder_whose_answer_names_no_identifier_is_found_by_its_name_and_taken_back(self):
        before = self.stand_in.account.view()
        original = StandIn.folders

        def silent(stand_in, method, last, query):
            status, body, headers = original(stand_in, method, last, query)
            return (status, {"itemType": "FOLDER", "name": body["name"]}, headers) if last == "create-folder" else (status, body, headers)

        StandIn.folders = silent
        self.addCleanup(setattr, StandIn, "folders", original)
        code, output = self.run_recorder("changes")
        self.assertEqual(0, code, output)
        self.assertEqual(before, self.stand_in.account.view())

    def test_a_playlist_whose_answer_names_no_identifier_is_found_by_the_name_of_the_run_and_taken_back(self):
        before = self.stand_in.account.view()
        self.stand_in.silent_create = True
        code, output = self.run_recorder("changes")
        self.assertEqual(1, code, output)
        self.assertIn("Swept a playlist of this run.", output)
        self.assertEqual(before, self.stand_in.account.view())

    def test_a_failure_before_the_first_favourite_leaves_no_playlist(self):
        before = self.stand_in.account.view()
        self.stand_in.fail[("GET", r"/v1/playlists/[^/]+/items$")] = 500
        code, output = self.run_recorder("changes")
        self.assertEqual(1, code, output)
        self.assertEqual(before, self.stand_in.account.view())

    def test_a_sign_of_a_block_stops_at_once_and_says_what_is_left(self):
        self.stand_in.fail[("POST", r"/v1/users/%s/favorites/albums$" % USER)] = 429
        code, output = self.run_recorder("changes")
        self.assertEqual(3, code, output)
        self.assertEqual("POST", self.stand_in.requests[-1][0])
        self.assertTrue(self.stand_in.requests[-1][1].endswith("/favorites/albums"))
        self.assertIn("NOT TAKEN BACK", output)
        self.assertIn("the playlist " + recorder.PREFIX, output)
        self.assertIn("the favourite track 112706877", output)
        self.assertIn("Stopped: TIDAL answered with the status 429.", output)

    def test_each_sign_of_a_block_stops_a_reading_run(self):
        for status in (401, 403, 429):
            with self.subTest(status=status):
                self.stand_in.requests.clear()
                self.stand_in.fail = {("GET", r"/v1/sessions$"): status}
                code, output = self.run_recorder("reads")
                self.assertEqual(3, code, output)
                self.assertEqual(2, len(self.stand_in.requests))

    def test_a_favourite_that_exists_already_is_not_touched(self):
        before = self.stand_in.account.view()
        code, output = self.run_recorder("changes", "--track", SAVED_TRACK)
        self.assertEqual(1, code, output)
        self.assertEqual(before, self.stand_in.account.view())
        self.assertEqual({"GET", "POST"}, self.methods())
        self.assertIn("is a favourite already", output)

    def test_a_change_for_a_thing_that_the_run_did_not_make_is_refused(self):
        session = {"refreshToken": REFRESH, "userId": USER, "country": COUNTRY}
        recorded = recorder.Recorder(self.endpoints, session, ACCESS, self.out)
        with self.assertRaises(recorder.Refused):
            recorded.call("DELETE v1 playlists/{}", "playlists/" + OWN_PLAYLIST, thing=("playlist", OWN_PLAYLIST))
        recorded.changes_allowed = True
        with self.assertRaises(recorder.Refused):
            recorded.call("DELETE v1 playlists/{}", "playlists/" + OWN_PLAYLIST, thing=("playlist", OWN_PLAYLIST))
        with self.assertRaises(recorder.Refused):
            recorded.call("DELETE v1 playlists/{}", "playlists/" + OWN_PLAYLIST)
        with self.assertRaises(recorder.Refused):
            recorded.call("DELETE v1 users/{}/blocks/{}", "users/{user}/blocks/1", thing=("block", "1"))
        self.assertEqual([], self.stand_in.requests)
        self.assertIn(OWN_PLAYLIST, self.stand_in.account.playlists)

    def test_a_request_to_an_address_that_the_app_does_not_use_is_refused(self):
        session = {"refreshToken": REFRESH, "userId": USER, "country": COUNTRY}
        recorded = recorder.Recorder(self.endpoints, session, ACCESS, self.out)
        with self.assertRaises(recorder.Refused):
            recorded.send("GET", "http://127.0.0.1:1/elsewhere", {}, None)
        self.assertEqual(0, recorded.sent)

    def test_the_session_is_refused_when_the_token_address_refuses_it(self):
        service.save_session(str(self.session_file), {"refreshToken": "another", "userId": USER, "country": COUNTRY})
        code, output = self.run_recorder("reads")
        self.assertEqual(2, code, output)
        self.assertIn("Refused: TIDAL refused the session", output)
        self.assertNotIn("another", output)

    def test_there_is_no_session(self):
        self.session_file.unlink()
        code, output = self.run_recorder("reads")
        self.assertEqual(2, code, output)
        self.assertEqual([], self.stand_in.requests)

    def test_the_snapshot_file_is_private_and_holds_the_names_of_the_playlists(self):
        snapshot = self.folder / "snapshot.json"
        code, output = self.run_recorder("changes", "--snapshot", str(snapshot))
        self.assertEqual(0, code, output)
        self.assertEqual(0o600, os.stat(snapshot).st_mode & 0o777)
        state = json.loads(snapshot.read_text())
        self.assertEqual(state["before"], state["after"])
        self.assertEqual([OWN_TITLE], state["before"]["playlists-of-account"]["names"])
        self.assertNotIn(OWN_TITLE, output)


if __name__ == "__main__":
    unittest.main()
