"""Tests of tidal_service_check.py against a stand-in server on this computer. No test contacts the internet.

The stand-in answers like TIDAL. Its answers are the recorded answers of the project (core/src/test/resources/fixtures), so the checks are tried on the shapes
that the service really sends. Each kind of fault is put into the stand-in on its own, and the run must report it and end with the right exit code.
"""
import base64
import collections
import csv
import hashlib
import http.server
import io
import json
import os
import pathlib
import re
import shutil
import socket
import stat
import subprocess
import sys
import tempfile
import threading
import unittest
import urllib.parse
from unittest import mock

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import tidal_service_check as service  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parent.parent
FIXTURES = ROOT / "core" / "src" / "test" / "resources" / "fixtures"
KOTLIN_CORE = ROOT / "core" / "src" / "main" / "kotlin" / "io" / "github" / "yyan115" / "opentune" / "core"
KOTLIN_CLIENT = KOTLIN_CORE / "TidalClient.kt"
KOTLIN_IDENTITY = ROOT / "app" / "src" / "main" / "kotlin" / "io" / "github" / "yyan115" / "opentune" / "data" / "SecureSessionStore.kt"
VERSIONS = ROOT / "gradle" / "libs.versions.toml"

USER_ID = "424242"
COUNTRY = "NZ"
ACCESS_TOKEN = "stand-in-access-token-7f3a"
REFRESH_TOKEN = "stand-in-refresh-token-91bc"
NEW_REFRESH_TOKEN = "stand-in-refresh-token-rotated-22de"
EMAIL = "person@example.test"
OWN_PLAYLIST_TITLE = "Private name of an own playlist"
OWN_PLAYLIST_ID = "00000000-0000-4000-8000-0000000000aa"
LOOPBACK = ("127.0.0.1", "::1", "localhost")


def fixture(*names):
    return json.loads(FIXTURES.joinpath(*names).read_text(encoding="utf-8"))


def modules_of(page):
    return [module for row in page["rows"] for module in row["modules"]]


class StandIn:
    """A server on localhost that answers like TIDAL, from the recorded answers. Faults are put in through status, mutations and options."""

    def __init__(self):
        self.requests = []
        self.status = {}
        self.mutations = {}
        self.options = {"preview": False, "forbidden_playback": False, "token": None, "rotate": False, "etag": True, "lossy": False, "encrypted": False}
        self.lock = threading.Lock()
        search = fixture("live", "search.json")
        self.search = search
        self.tracks = search["tracks"]["items"]
        self.albums = search["albums"]["items"]
        self.artists = search["artists"]["items"]
        self.playlists = search["playlists"]["items"]
        self.artist_page = fixture("live", "artist.json")
        self.album_page = fixture("live", "album.json")
        self.pages = {"pages/home": fixture("live", "home.json"), "pages/for_you": fixture("live", "home.json"), "pages/explore": fixture("explore.json"),
                      "pages/artist": self.artist_page, "pages/album": self.album_page, "pages/mix": fixture("mix.json"),
                      "pages/my_collection_my_mixes": {"id": "mixes", "title": "My mixes", "rows": []}}
        self.data = {}
        for module in modules_of(self.artist_page):
            paged = module.get("pagedList")
            if paged and paged.get("dataApiPath"):
                self.data[paged["dataApiPath"].split("?")[0]] = paged
        header = next(module for module in modules_of(self.album_page) if module["type"] == "ALBUM_HEADER")
        self.album = header["album"]
        self.artist = next(module for module in modules_of(self.artist_page) if module["type"] == "ARTIST_HEADER")["artist"]
        self.album_tracks = next(module for module in modules_of(self.album_page) if module["type"] == "ALBUM_ITEMS")["pagedList"]["items"]
        self.video = next(module for module in modules_of(self.artist_page) if module["type"] == "VIDEO_LIST")["pagedList"]["items"][0]
        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), self._handler())
        self.port = self.server.server_address[1]
        self.base = "http://127.0.0.1:" + str(self.port)
        self.thread = threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True)
        self.thread.start()

    def endpoints(self):
        return service.Endpoints(api=self.base + "/v1/", api_v2=self.base + "/v2/", auth=self.base + "/oauth2/", allow_plain_http=True, pause=0, timeout=5)

    def close(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(5)

    def gets(self):
        return [request for request in self.requests if request["method"] == "GET"]

    # --- answers

    def list_of(self, items, wrapped=False):
        entries = [{"item": item, "type": "track"} for item in items] if wrapped else list(items)
        return {"limit": 100, "offset": 0, "totalNumberOfItems": len(entries), "items": entries}

    def playback(self, quality, video):
        if self.options["preview"]:
            preview = json.dumps({"mimeType": "audio/mp4", "codecs": "mp4a.40.2", "encryptionType": "NONE", "urls": [self.base + "/audio/preview.m4a"]})
            return {"assetPresentation": "PREVIEW", "audioQuality": quality, "manifestMimeType": "application/vnd.tidal.bts", "manifest": base64.b64encode(preview.encode()).decode()}
        lossless = quality in ("LOSSLESS", "HI_RES_LOSSLESS") and not self.options["lossy"]
        encryption = "OLD_AES" if self.options["encrypted"] else "NONE"
        if video:
            mime, text = "application/vnd.tidal.bts", json.dumps({"mimeType": "application/vnd.apple.mpegurl", "encryptionType": "NONE", "urls": [self.base + "/audio/video.m3u8"]})
        elif quality == "HI_RES_LOSSLESS" and lossless:
            mime = "application/dash+xml"
            text = ('<?xml version="1.0" encoding="UTF-8"?><MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static"><Period><AdaptationSet contentType="audio">'
                    '<Representation id="0" codecs="flac" audioSamplingRate="96000"><SegmentTemplate timescale="96000" initialization="' + self.base + '/audio/init.mp4"'
                    ' media="' + self.base + '/audio/$Number$.mp4" startNumber="0"/></Representation></AdaptationSet></Period></MPD>')
        elif lossless:
            mime, text = "application/vnd.tidal.bts", json.dumps({"mimeType": "audio/flac", "codecs": "flac", "encryptionType": encryption, "urls": [self.base + "/audio/lossless.flac"]})
        else:
            mime, text = "application/vnd.tidal.bts", json.dumps({"mimeType": "audio/mp4", "codecs": "mp4a.40.2", "encryptionType": encryption,
                                                                  "urls": [self.base + "/audio/" + quality.lower() + ".m4a"]})
        return {"trackId": 1, "assetPresentation": "FULL", "audioMode": "STEREO", "audioQuality": quality, "manifestMimeType": mime,
                "manifest": base64.b64encode(text.encode()).decode(), "bitDepth": 16, "sampleRate": 44100, "trackReplayGain": -7.1,
                "trackPeakAmplitude": 0.99, "albumReplayGain": -7.0, "albumPeakAmplitude": 0.98}

    def own_playlist(self):
        return dict(self.playlists[0], uuid=OWN_PLAYLIST_ID, title=OWN_PLAYLIST_TITLE, creator={"id": int(USER_ID)}, lastUpdated="2026-11-02T10:00:00.000+0000")

    def credits(self):
        return [{"type": "Producer", "contributors": [{"name": "Example name 1", "id": 5}]}, {"type": "Composer", "contributors": [{"name": "Example name 2"}]}]

    def api(self, path, query, version):
        """Returns (key, body) for an API address, or None when the address is unknown."""
        if version == "v2":
            if path == "my-collection/playlists/folders":
                return path, {"items": [{"itemType": "FOLDER", "name": "Private folder name", "trn": "trn:folder:1", "data": {"id": "1", "name": "Private folder name", "totalNumberOfItems": 2}},
                                        {"itemType": "PLAYLIST", "data": self.own_playlist()}], "cursor": None}
            return None
        if path == "sessions":
            return path, {"userId": int(USER_ID), "countryCode": COUNTRY, "email": EMAIL}
        if path == "search":
            return path, json.loads(json.dumps(self.search))
        if path in self.pages:
            return path, json.loads(json.dumps(self.pages[path]))
        if path.startswith("pages/data/"):
            return "pages/data", json.loads(json.dumps(self.data[path]))
        if path.startswith("pages/"):
            return "pages/other", json.loads(json.dumps(self.pages["pages/home"]))
        fixed = [
            (r"albums/[^/]+", "albums/{}", lambda: self.album),
            (r"albums/[^/]+/tracks", "albums/{}/tracks", lambda: self.list_of([entry["item"] for entry in self.album_tracks], True)),
            (r"albums/[^/]+/credits", "albums/{}/credits", self.credits),
            (r"artists/[^/]+", "artists/{}", lambda: self.artist),
            (r"artists/[^/]+/toptracks", "artists/{}/toptracks", lambda: self.list_of(self.tracks)),
            (r"artists/[^/]+/radio", "artists/{}/radio", lambda: self.list_of(self.tracks)),
            (r"artists/[^/]+/albums", "artists/{}/albums", lambda: self.list_of(self.albums)),
            (r"mixes/[^/]+/items", "mixes/{}/items", lambda: self.list_of(self.tracks, True)),
            (r"playlists/[^/]+", "playlists/{}", lambda: self.own_playlist() if path.endswith(OWN_PLAYLIST_ID) else self.playlists[0]),
            (r"playlists/[^/]+/items", "playlists/{}/items", lambda: self.list_of(self.tracks, True)),
            (r"tracks/[^/]+", "tracks/{}", lambda: self.tracks[0]),
            (r"tracks/[^/]+/radio", "tracks/{}/radio", lambda: self.list_of(self.tracks)),
            (r"tracks/[^/]+/credits", "tracks/{}/credits", self.credits),
            (r"tracks/[^/]+/lyrics", "tracks/{}/lyrics",
             lambda: {"trackId": 1, "lyricsProvider": "Example", "isRightToLeft": False, "lyrics": "One\nTwo", "subtitles": "[00:01.00] One\n[00:03.50] Two"}),
            (r"tracks/[^/]+/playbackinfopostpaywall", "tracks/{}/playbackinfopostpaywall", lambda: self.playback(query.get("audioquality", [""])[0], False)),
            (r"videos/[^/]+", "videos/{}", lambda: self.video),
            (r"videos/[^/]+/playbackinfopostpaywall", "videos/{}/playbackinfopostpaywall", lambda: self.playback("HIGH", True)),
            (r"users/[^/]+/favorites/tracks", "users/{}/favorites/tracks", lambda: fixture("live", "favorites.json")),
            (r"users/[^/]+/favorites/albums", "users/{}/favorites/albums",
             lambda: self.list_of([{"created": "2026-11-01T00:00:00.000+0000", "item": album} for album in self.albums])),
            (r"users/[^/]+/favorites/artists", "users/{}/favorites/artists",
             lambda: self.list_of([{"created": "2026-11-01T00:00:00.000+0000", "item": artist} for artist in self.artists])),
            (r"users/[^/]+/playlistsAndFavoritePlaylists", "users/{}/playlistsAndFavoritePlaylists",
             lambda: self.list_of([{"type": "USER_CREATED", "created": "2026-11-01T00:00:00.000+0000", "playlist": self.own_playlist()},
                                   {"type": "FAVORITE", "playlist": self.playlists[0]}])),
        ]
        for pattern, key, make in fixed:
            if re.fullmatch(pattern, path):
                return key, json.loads(json.dumps(make()))
        return None

    def audio(self, name):
        if name.endswith(".flac"):
            return b"fLaC\x00\x00\x00\x22" + bytes(200)
        if name.endswith(".m3u8"):
            return b"#EXTM3U\n#EXT-X-VERSION:3\n" + bytes(40)
        return b"\x00\x00\x00\x20ftypisom\x00\x00\x02\x00isomiso2" + bytes(200)

    # --- the server

    def _handler(self):
        stand_in = self

        class Handler(http.server.BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, *arguments):
                pass

            def send(self, status, body=b"", headers=None):
                self.send_response(status)
                for name, value in (headers or {}).items():
                    self.send_header(name, value)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def reply_json(self, status, value, headers=None):
                self.send(status, json.dumps(value).encode(), dict(headers or {}, **{"Content-Type": "application/json"}))

            def handle_any(self):
                parts = urllib.parse.urlsplit(self.path)
                query = urllib.parse.parse_qs(parts.query, keep_blank_values=True)
                length = int(self.headers.get("Content-Length") or 0)
                pairs = urllib.parse.parse_qsl(self.rfile.read(length).decode()) if length else []
                form = {}
                for name, value in pairs:
                    form.setdefault(name, []).append(value)
                with stand_in.lock:
                    stand_in.requests.append({"method": self.command, "path": parts.path, "query": query, "headers": {k.lower(): v for k, v in self.headers.items()},
                                              "form": form, "form_names": [name for name, _ in pairs]})
                path = parts.path
                if path.startswith("/audio/"):
                    if stand_in.status.get("audio"):
                        return self.send(stand_in.status["audio"], b"error")
                    return self.send(206 if self.headers.get("Range") else 200, stand_in.audio(path)[:service.AUDIO_BYTES], {"Content-Type": "application/octet-stream"})
                if path == "/oauth2/token":
                    return self.token(form)
                if self.command != "GET":
                    return self.reply_json(405, {"status": 405})
                if self.headers.get("Authorization") != "Bearer " + ACCESS_TOKEN:
                    return self.reply_json(401, {"status": 401, "subStatus": 11002})
                version, _, rest = path.lstrip("/").partition("/")
                found = stand_in.api(rest, query, version)
                if found is None:
                    return self.reply_json(404, {"status": 404, "subStatus": 2001})
                key, body = found
                if stand_in.status.get(key):
                    return self.reply_json(stand_in.status[key], {"status": stand_in.status[key], "subStatus": 9999, "userMessage": "not for the result"})
                if key == "tracks/{}/playbackinfopostpaywall" and stand_in.options["forbidden_playback"]:
                    return self.reply_json(403, {"status": 403, "subStatus": 4005})
                if key in stand_in.mutations:
                    stand_in.mutations[key](body)
                headers = {"ETag": '"v1"'} if key == "playlists/{}" and stand_in.options["etag"] else {}
                return self.reply_json(200, body, headers)

            def token(self, form):
                if stand_in.options["token"]:
                    code, error = stand_in.options["token"]
                    return self.reply_json(code, {"status": code, "error": error, "error_description": "for the log only"})
                grant = form.get("grant_type", [""])[0]
                if grant == "refresh_token" and form.get("refresh_token", [""])[0] != REFRESH_TOKEN:
                    return self.reply_json(400, {"error": "invalid_grant"})
                answer = {"access_token": ACCESS_TOKEN, "token_type": "Bearer", "expires_in": 86400, "user": {"userId": int(USER_ID), "email": EMAIL, "countryCode": COUNTRY}}
                if grant == "authorization_code":
                    answer["refresh_token"] = REFRESH_TOKEN
                elif stand_in.options["rotate"]:
                    answer["refresh_token"] = NEW_REFRESH_TOKEN
                return self.reply_json(200, answer)

            do_GET = do_POST = do_PUT = do_DELETE = do_PATCH = handle_any

        return Handler


def unused_port():
    sock = socket.socket()
    sock.bind(("127.0.0.1", 0))
    port = sock.getsockname()[1]
    sock.close()
    return port


class OnlyThisComputer(unittest.TestCase):
    """Base class: no test reaches an address outside this computer, and each test has its own session file and result folder."""

    def setUp(self):
        real_connect, real_lookup = socket.socket.connect, socket.getaddrinfo

        def connect(sock, address, *arguments):
            if not (isinstance(address, tuple) and address[0] in LOOPBACK):
                raise AssertionError("A test tried to reach " + str(address[0]))
            return real_connect(sock, address, *arguments)

        def lookup(host, *arguments, **keywords):
            if host not in LOOPBACK:
                raise AssertionError("A test tried to look up " + str(host))
            return real_lookup(host, *arguments, **keywords)

        for patcher in (mock.patch.object(socket.socket, "connect", connect), mock.patch.object(socket, "getaddrinfo", lookup)):
            patcher.start()
            self.addCleanup(patcher.stop)
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        self.session_file = self.folder / "config" / "tidal-session.json"
        self.out = self.folder / "result"
        self.environment = {service.SESSION_VARIABLE: str(self.session_file)}

    def make_session(self, refresh=REFRESH_TOKEN):
        service.save_session(str(self.session_file), {"refreshToken": refresh, "userId": USER_ID, "country": COUNTRY})


class ServiceTest(OnlyThisComputer):
    def setUp(self):
        super().setUp()
        self.stand_in = StandIn()
        self.addCleanup(self.stand_in.close)
        self.make_session()

    def run_script(self, *options, endpoints=None):
        stdout = io.StringIO()
        code = service.main(["run", "--out", str(self.out)] + list(options), self.environment, endpoints or self.stand_in.endpoints(), io.StringIO(), stdout)
        return code, stdout.getvalue()

    def latest(self):
        return (self.out / "latest.txt").read_text(encoding="utf-8")

    def history(self):
        with (self.out / "history.csv").open(encoding="utf-8") as handle:
            return list(csv.reader(handle))

    def statuses(self, text):
        """The lines of the result: the name of a check and PASS, FAIL or SKIP."""
        return {match.group(2).split(" (")[0]: match.group(1) for match in re.finditer(r"^(PASS|FAIL|SKIP)  (.+)$", text, re.M)}

    def failed(self, text):
        return sorted(name for name, status in self.statuses(text).items() if status == "FAIL")

    def assert_no_secrets(self, *texts):
        for text in texts:
            for secret in (ACCESS_TOKEN, REFRESH_TOKEN, NEW_REFRESH_TOKEN, USER_ID, COUNTRY, EMAIL, OWN_PLAYLIST_TITLE, "Private folder name", OWN_PLAYLIST_ID):
                self.assertNotIn(secret, text)


def form_names_of_the_app():
    """The names of the fields that TidalClient.kt sends to the token address, for the code exchange and for the refresh."""
    source = KOTLIN_CLIENT.read_text(encoding="utf-8")
    forms = [re.findall(r'"(\w+)" to ', source[match.start():end_of_call(source, source.index("(", match.start()))]) for match in re.finditer(r'form\(\s*"token",', source)]
    refresh, exchange = sorted(forms, key=len)
    return exchange, refresh


class FullRunTest(ServiceTest):
    def test_a_full_run_passes(self):
        code, text = self.run_script()
        self.assertEqual(0, code, text)
        self.assertEqual([], self.failed(text), text)
        self.assertIn("Result: PASS", text)
        self.assertEqual(text, self.latest())
        self.assertEqual("PASS", self.history()[1][1])

    def test_the_run_checks_everything_that_is_listed_and_names_it_in_the_result(self):
        code, text = self.run_script()
        self.assertEqual({entry.name for entry in service.CHECKS} | {service.TOKEN_REFRESH}, set(self.statuses(text)))
        count = str(len(service.CHECKS) + 1)
        self.assertIn("Checks: " + count + " in total, " + count + " passed, 0 failed, 0 skipped", text)

    def test_a_passed_playback_check_names_what_came(self):
        _, text = self.run_script()
        self.assertIn("PASS  playback information LOSSLESS (bts, flac, answered LOSSLESS)", text)
        self.assertIn("PASS  playback information HI_RES_LOSSLESS (dash, flac, answered HI_RES_LOSSLESS)", text)
        self.assertIn("PASS  playback information LOW (bts, mp4a.40.2, answered LOW)", text)

    def test_no_check_is_skipped_on_an_account_that_has_a_playlist(self):
        _, text = self.run_script()
        self.assertEqual([], [name for name, status in self.statuses(text).items() if status == "SKIP"])

    def test_every_request_is_a_get_except_the_token_refresh_and_each_is_sent_once(self):
        self.run_script()
        others = [(request["method"], request["path"]) for request in self.stand_in.requests if request["method"] != "GET"]
        self.assertEqual([("POST", "/oauth2/token")], others)
        sent = collections.Counter((request["path"], json.dumps(request["query"], sort_keys=True)) for request in self.stand_in.gets())
        self.assertEqual([], [item for item in sent.items() if item[1] > 1])

    def test_the_requests_have_the_headers_and_the_parameters_of_the_app(self):
        self.run_script()
        api = [request for request in self.stand_in.gets() if not request["path"].startswith("/audio/")]
        self.assertGreater(len(api), 40)
        for request in api:
            self.assertEqual("Bearer " + ACCESS_TOKEN, request["headers"]["authorization"])
            self.assertEqual(service.APP_USER_AGENT, request["headers"]["user-agent"])
            if request["path"] != "/v1/sessions":
                self.assertEqual([COUNTRY], request["query"]["countryCode"], request["path"])
                self.assertEqual("application/json", request["headers"]["accept"])
        sessions = next(request for request in api if request["path"] == "/v1/sessions")
        self.assertEqual({}, sessions["query"])
        audio = [request for request in self.stand_in.gets() if request["path"].startswith("/audio/")]
        self.assertEqual(5, len(audio))
        for request in audio:
            self.assertNotIn("authorization", request["headers"], "The audio address is signed, and the token does not go to it")
            self.assertEqual(service.APP_USER_AGENT, request["headers"]["user-agent"])
            self.assertEqual("bytes=0-" + str(service.AUDIO_BYTES - 1), request["headers"]["range"])

    def test_every_quality_that_the_app_can_ask_for_is_asked(self):
        self.run_script()
        qualities = [request["query"]["audioquality"][0] for request in self.stand_in.gets() if "audioquality" in request["query"]]
        self.assertEqual(["LOW", "HIGH", "LOSSLESS", "HI_RES_LOSSLESS"], qualities)
        for request in self.stand_in.gets():
            if request["path"].endswith("/playbackinfopostpaywall"):
                self.assertEqual(["STREAM"], request["query"]["playbackmode"])
                self.assertEqual(["FULL"], request["query"]["assetpresentation"])

    def test_the_token_refresh_sends_what_the_app_sends(self):
        self.run_script()
        refresh = next(request for request in self.stand_in.requests if request["method"] == "POST")
        client_id, client_secret = service.client_identity()
        self.assertEqual(["client_id", "client_secret", "grant_type", "refresh_token"], sorted(refresh["form"]))
        self.assertTrue(refresh["form"]["client_id"] == [client_id] and refresh["form"]["client_secret"] == [client_secret])
        self.assertEqual(["refresh_token"], refresh["form"]["grant_type"])
        self.assertEqual([REFRESH_TOKEN], refresh["form"]["refresh_token"])
        self.assertEqual("application/x-www-form-urlencoded", refresh["headers"]["content-type"])
        if KOTLIN_CLIENT.exists():
            self.assertEqual(form_names_of_the_app()[1], refresh["form_names"])

    def test_no_secret_reaches_the_output_or_the_files(self):
        code, text = self.run_script()
        self.assert_no_secrets(text, self.latest(), (self.out / "history.csv").read_text())
        self.assertEqual(["history.csv", "latest.txt"], sorted(path.name for path in self.out.iterdir()))

    def test_a_second_run_adds_a_line_to_the_history(self):
        self.run_script()
        self.run_script()
        rows = self.history()
        self.assertEqual(["date", "result", "checks", "failed", "failed_checks"], rows[0])
        self.assertEqual(3, len(rows))
        self.assertEqual(str(len(service.CHECKS) + 1), rows[1][2])
        self.assertEqual(["0", ""], rows[1][3:])

    def test_a_new_refresh_token_is_stored_with_the_mode_0600(self):
        self.stand_in.options["rotate"] = True
        self.run_script()
        self.assertEqual(NEW_REFRESH_TOKEN, service.load_session(str(self.session_file))["refreshToken"])
        self.assertEqual(0o600, stat.S_IMODE(os.stat(self.session_file).st_mode))

    def test_the_pause_between_requests_is_kept(self):
        pauses = []
        endpoints = self.stand_in.endpoints()
        endpoints.pause = 0.25
        service.main(["run"], self.environment, endpoints, io.StringIO(), io.StringIO(), sleep=pauses.append)
        self.assertGreater(len(pauses), 40)
        self.assertEqual({0.25}, set(pauses))

    def test_the_run_without_a_folder_only_prints(self):
        stdout = io.StringIO()
        code = service.main(["run"], self.environment, self.stand_in.endpoints(), io.StringIO(), stdout)
        self.assertEqual(0, code)
        self.assertIn("Result: PASS", stdout.getvalue())
        self.assertFalse(self.out.exists())


class FaultTest(ServiceTest):
    def test_an_address_that_answers_404(self):
        self.stand_in.status["pages/album"] = 404
        code, text = self.run_script()
        self.assertEqual(1, code)
        self.assertEqual(["album page"], self.failed(text))
        self.assertIn("      request: GET pages/album albumId=" + service.ALBUM_ID, text)
        self.assertIn("      expected: status 200\n      came: status 404, subStatus 9999", text)
        self.assertIn("Result: FAIL", text)
        self.assertEqual("FAIL", self.history()[1][1])
        self.assertEqual("album page", self.history()[1][4])
        self.assertNotIn("not for the result", text)

    def test_a_field_that_the_app_reads_is_missing(self):
        self.stand_in.mutations["albums/{}"] = lambda album: album.pop("title")
        code, text = self.run_script()
        self.assertEqual(1, code)
        self.assertEqual(["album"], self.failed(text))
        self.assertIn("      expected: answer.title: string\n      came: missing", text)

    def test_a_field_deep_in_a_list_is_missing(self):
        def drop(answer):
            for track in answer["tracks"]["items"]:
                del track["album"]["id"]
        self.stand_in.mutations["search"] = drop
        code, text = self.run_script()
        self.assertEqual(1, code)
        self.assertEqual(["search"], self.failed(text))
        self.assertIn("answer.tracks.items[].album.id: integer or string\n      came: missing (2 times)", text)

    def test_a_field_in_a_page_module_is_missing(self):
        def drop(page):
            for module in modules_of(page):
                if module["type"] == "ARTIST_HEADER":
                    del module["artist"]
        self.stand_in.mutations["pages/artist"] = drop
        code, text = self.run_script()
        self.assertEqual(1, code)
        self.assertEqual(["artist page"], self.failed(text))
        self.assertIn("module ARTIST_HEADER.artist: object\n      came: missing", text)

    def test_a_module_that_the_app_needs_is_gone(self):
        def drop(page):
            page["rows"] = [{"modules": [module for module in row["modules"] if module["type"] != "TRACK_LIST"]} for row in page["rows"]]
        self.stand_in.mutations["pages/artist"] = drop
        code, text = self.run_script()
        self.assertEqual(1, code)
        self.assertIn("a module of the type TRACK_LIST", text)
        self.assertIn("module items of tracks", self.failed(text))

    def test_a_field_has_another_type(self):
        self.stand_in.mutations["tracks/{}"] = lambda track: track.update(duration="182")
        code, text = self.run_script()
        self.assertEqual(1, code)
        self.assertEqual(["track"], self.failed(text))
        self.assertIn("      expected: answer.duration: integer\n      came: string", text)

    def test_a_list_has_become_an_object(self):
        self.stand_in.mutations["artists/{}/toptracks"] = lambda answer: answer.update(items={"unexpected": True})
        code, text = self.run_script()
        self.assertEqual(1, code)
        self.assertEqual(["artist top tracks"], self.failed(text))
        self.assertIn("answer.items: list\n      came: object", text)

    def test_the_token_refresh_is_refused(self):
        self.stand_in.options["token"] = (400, "invalid_grant")
        code, text = self.run_script()
        self.assertEqual(3, code)
        self.assertIn("Result: SIGN-IN REFUSED", text)
        self.assertIn("TIDAL refused the session (invalid_grant), status 400. Make it again with the login command", text)
        self.assertEqual([], self.stand_in.gets(), "No request follows a refused sign-in")
        self.assertEqual("SIGN-IN REFUSED", self.history()[1][1])
        self.assert_no_secrets(text)

    def test_the_client_of_the_app_is_refused(self):
        self.stand_in.options["token"] = (401, "invalid_client")
        code, text = self.run_script()
        self.assertEqual(3, code)
        self.assertIn("TIDAL does not accept the client of the app (invalid_client)", text)

    def test_the_token_address_fails_with_a_server_error(self):
        self.stand_in.options["token"] = (503, "unavailable")
        code, text = self.run_script()
        self.assertEqual(1, code)
        self.assertIn("came: status 503", text)
        self.assertEqual([], self.stand_in.gets())

    def test_the_audio_address_answers_with_an_error(self):
        self.stand_in.status["audio"] = 500
        code, text = self.run_script()
        self.assertEqual(1, code)
        self.assertEqual(["audio bytes HIGH", "audio bytes HI_RES_LOSSLESS", "audio bytes LOSSLESS", "audio bytes LOW", "video stream bytes"], self.failed(text))
        self.assertIn("expected: status 200 or 206 for the audio address\n      came: status 500", text)
        self.assertEqual("PASS", self.statuses(text)["playback information LOW"])

    def test_the_audio_is_no_known_file(self):
        with mock.patch.object(self.stand_in, "audio", lambda name: b"<html>not audio at all, only a page</html>"):
            code, text = self.run_script()
        self.assertEqual(1, code)
        self.assertIn("audio bytes LOW", self.failed(text))
        self.assertIn("came: bytes 3c 68 74 6d 6c", text)

    def test_lossy_audio_for_a_lossless_request(self):
        self.stand_in.options["lossy"] = True
        code, text = self.run_script()
        self.assertEqual(1, code)
        self.assertEqual(["playback information HI_RES_LOSSLESS", "playback information LOSSLESS"], self.failed(text))
        self.assertIn("lossless audio (codec flac or alac) for a track that TIDAL offers in lossless\n      came: codec mp4a.40.2", text)

    def test_a_protected_stream(self):
        self.stand_in.options["encrypted"] = True
        code, text = self.run_script()
        self.assertEqual(1, code)
        self.assertIn("came: an encrypted stream (the app cannot play it)", text)

    def test_the_playlist_answer_has_no_etag(self):
        self.stand_in.options["etag"] = False
        code, text = self.run_script()
        self.assertEqual(1, code)
        self.assertEqual(["ETag of an own playlist"], self.failed(text))
        self.assert_no_secrets(text)

    def test_lyrics_that_no_track_has(self):
        self.stand_in.status["tracks/{}/lyrics"] = 404
        code, text = self.run_script()
        self.assertEqual(1, code)
        self.assertEqual(["lyrics"], self.failed(text))
        self.assertEqual(len(service.LYRICS_TRACK_IDS), len([r for r in self.stand_in.gets() if r["path"].endswith("/lyrics")]))

    def test_lyrics_of_the_first_track_are_enough(self):
        self.run_script()
        self.assertEqual(1, len([r for r in self.stand_in.gets() if r["path"].endswith("/lyrics")]))

    def test_tidal_limits_the_requests(self):
        self.stand_in.status["search"] = 429
        code, text = self.run_script()
        self.assertEqual(2, code)
        self.assertIn("Stopped: TIDAL is limiting requests, so the run stopped", text)
        self.assertEqual(2, len(self.stand_in.gets()), "The session, then the search that was limited")
        self.assertEqual("NOT RUN", self.history()[1][1])

    def test_the_network_is_down(self):
        endpoints = service.Endpoints(api="http://127.0.0.1:" + str(unused_port()) + "/v1/", auth="http://127.0.0.1:" + str(unused_port()) + "/oauth2/",
                                      allow_plain_http=True, pause=0, timeout=2)
        code, text = self.run_script(endpoints=endpoints)
        self.assertEqual(2, code)
        self.assertIn("Result: NOT RUN", text)
        self.assertIn("connection refused", text)
        self.assertEqual("NOT RUN", self.history()[1][1])

    def test_the_network_goes_down_in_the_middle_of_the_run(self):
        original = service.send_request

        def down(endpoints, method, url, headers=None, form=None, max_bytes=service.MAX_JSON_BYTES):
            if method == "GET" and not url.endswith("/v1/sessions") and "countryCode" in url:
                raise service.NetworkProblem("connection refused")
            return original(endpoints, method, url, headers, form, max_bytes)

        with mock.patch.object(service, "send_request", down):
            code, text = self.run_script()
        self.assertEqual(2, code)
        self.assertIn("Stopped: no answer from the service", text)
        self.assertIn("Result: NOT RUN", text)

    def test_one_address_that_does_not_answer_is_a_failure_and_the_run_goes_on(self):
        original = service.send_request

        def slow(endpoints, method, url, headers=None, form=None, max_bytes=service.MAX_JSON_BYTES):
            if "/v1/search" in url:
                raise service.NetworkProblem("no answer in time")
            return original(endpoints, method, url, headers, form, max_bytes)

        with mock.patch.object(service, "send_request", slow):
            code, text = self.run_script()
        self.assertEqual(1, code)
        self.assertEqual(["search"], self.failed(text))
        self.assertIn("came: no answer in time", text)

    def test_no_session(self):
        self.session_file.unlink()
        code, text = self.run_script()
        self.assertEqual(2, code)
        self.assertIn("There is no session file. Make one with the login command.", text)
        self.assertEqual([], self.stand_in.requests)
        self.assertEqual("NOT RUN", self.history()[1][1])

    def test_a_session_that_other_users_can_read_is_refused(self):
        for mode in (0o644, 0o640, 0o604):
            os.chmod(self.session_file, mode)
            code, text = self.run_script()
            self.assertEqual(2, code, oct(mode))
            self.assertIn("can be read by other users", text)
        self.assertEqual([], self.stand_in.requests)
        os.chmod(self.session_file, 0o600)
        self.assertEqual(0, self.run_script()[0])

    def test_a_damaged_session(self):
        self.session_file.write_text("{not json")
        os.chmod(self.session_file, 0o600)
        code, text = self.run_script()
        self.assertEqual(2, code)
        self.assertIn("damaged", text)


class SubscriptionTest(ServiceTest):
    def test_a_preview_answer_is_no_subscription(self):
        self.stand_in.options["preview"] = True
        code, text = self.run_script()
        self.assertEqual(0, code, text)
        self.assertIn("Result: PASS (no subscription)", text)
        self.assertIn("State: no subscription: playback checks skipped", text)
        statuses = self.statuses(text)
        self.assertEqual("SKIP", statuses["playback information LOW"])
        self.assertEqual("SKIP", statuses["video stream bytes"])
        self.assertEqual("PASS", statuses["search"])
        self.assertEqual("PASS", statuses["album page"])
        self.assertEqual(10, list(statuses.values()).count("SKIP"))
        self.assertEqual("PASS (no subscription)", self.history()[1][1])

    def test_a_refusal_of_playback_is_no_subscription_and_playback_is_asked_once(self):
        self.stand_in.options["forbidden_playback"] = True
        code, text = self.run_script()
        self.assertEqual(0, code, text)
        self.assertIn("State: no subscription: playback checks skipped", text)
        asked = [r for r in self.stand_in.gets() if r["path"].endswith("/playbackinfopostpaywall")]
        self.assertEqual(1, len(asked), "After the first refusal the other playback requests are not sent")
        self.assertEqual([], [r for r in self.stand_in.gets() if r["path"].startswith("/audio/")])

    def test_the_option_makes_it_a_failure(self):
        self.stand_in.options["preview"] = True
        code, text = self.run_script("--require-subscription")
        self.assertEqual(1, code)
        self.assertEqual(["subscription"], self.failed(text))

    def test_a_subscription_passes_with_the_option(self):
        self.assertEqual(0, self.run_script("--require-subscription")[0])


class SessionAndLoginTest(OnlyThisComputer):
    def test_the_default_path_and_the_variable(self):
        self.assertEqual(os.path.expanduser("~/.config/opentune-test/tidal-session.json"), service.session_path({}))
        self.assertEqual("/somewhere/else.json", service.session_path({service.SESSION_VARIABLE: "/somewhere/else.json"}))

    def test_the_session_file_is_created_with_the_mode_0600_whatever_the_umask(self):
        old = os.umask(0)
        try:
            self.make_session()
        finally:
            os.umask(old)
        self.assertEqual(0o600, stat.S_IMODE(os.stat(self.session_file).st_mode))
        self.assertEqual({"refreshToken": REFRESH_TOKEN, "userId": USER_ID, "country": COUNTRY}, service.load_session(str(self.session_file)))
        self.assertEqual(["tidal-session.json"], os.listdir(self.session_file.parent), "No temporary file stays")

    def test_the_session_file_holds_nothing_but_the_refresh_token_and_the_account(self):
        self.make_session()
        self.assertEqual({"refreshToken", "userId", "country", "savedAt"}, set(json.loads(self.session_file.read_text())))

    def sign_in(self, stand_in, callback="tidal://login/auth?code=THE-CODE&state={state}"):
        """Runs the login command. [callback] is the address that the browser is sent to, with the state of the sign-in address put in."""
        stdout = io.StringIO()

        class Browser:
            def readline(browser):
                address = re.search(r"https://login\.tidal\.com/authorize\?\S+", stdout.getvalue()).group(0)
                state = urllib.parse.parse_qs(urllib.parse.urlsplit(address).query)["state"][0]
                return callback.format(state=state) + "\n"

        code = service.main(["login"], {service.SESSION_VARIABLE: str(self.session_file)}, stand_in.endpoints(), Browser(), stdout)
        return code, stdout.getvalue()

    def test_login_prints_the_address_of_the_app_and_stores_the_session(self):
        stand_in = StandIn()
        self.addCleanup(stand_in.close)
        code, text = self.sign_in(stand_in)
        self.assertEqual(0, code, text)
        address = urllib.parse.urlsplit(re.search(r"https://login\.tidal\.com/authorize\?\S+", text).group(0))
        self.assertEqual("login.tidal.com", address.netloc)
        query = urllib.parse.parse_qs(address.query)
        client_id, client_secret = service.client_identity()
        self.assertEqual({"response_type": ["code"], "redirect_uri": ["tidal://login/auth"], "client_id": [client_id], "lang": ["EN"], "appMode": ["android"],
                          "restrict_signup": ["true"], "scope": ["r_usr w_usr"], "code_challenge_method": ["S256"]},
                         {key: value for key, value in query.items() if key not in ("client_unique_key", "code_challenge", "state")})
        exchange = next(request for request in stand_in.requests if request["method"] == "POST")
        self.assertEqual(["authorization_code"], exchange["form"]["grant_type"])
        self.assertEqual(["THE-CODE"], exchange["form"]["code"])
        self.assertNotIn("client_secret", exchange["form"], "The app sends no secret with the code")
        if KOTLIN_CLIENT.exists():
            self.assertEqual(form_names_of_the_app()[0], exchange["form_names"])
        verifier = exchange["form"]["code_verifier"][0]
        challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
        self.assertEqual([challenge], query["code_challenge"])
        self.assertEqual(exchange["form"]["client_unique_key"], query["client_unique_key"])
        self.assertEqual(43, len(verifier))
        self.assertEqual({"refreshToken": REFRESH_TOKEN, "userId": USER_ID, "country": COUNTRY}, service.load_session(str(self.session_file)))
        self.assertEqual(0o600, stat.S_IMODE(os.stat(self.session_file).st_mode))
        for secret in (REFRESH_TOKEN, ACCESS_TOKEN, "THE-CODE", USER_ID):
            self.assertNotIn(secret, text)
        self.assertNotIn(client_secret, text)
        sessions = next(request for request in stand_in.requests if request["path"] == "/v1/sessions")
        self.assertEqual("Bearer " + ACCESS_TOKEN, sessions["headers"]["authorization"])

    def test_login_refuses_an_address_that_is_not_the_callback_of_this_sign_in(self):
        stand_in = StandIn()
        self.addCleanup(stand_in.close)
        for callback in ("tidal://login/auth?code=C&state=OTHER", "https://example.test/?code=C&state={state}", "tidal://login/auth?state={state}",
                         "tidal://login/auth?error=access_denied&state={state}", "tidal://login/auth?code=C&code=D&state={state}", "tidal://other/auth?code=C&state={state}"):
            with self.subTest(callback=callback):
                code, text = self.sign_in(stand_in, callback)
                self.assertEqual(1, code, text)
                self.assertFalse(self.session_file.exists())
        self.assertEqual([], [request for request in stand_in.requests if request["method"] == "POST"], "Nothing is sent for an address that is wrong")

    def test_login_when_tidal_refuses_the_code(self):
        stand_in = StandIn()
        self.addCleanup(stand_in.close)
        stand_in.options["token"] = (400, "invalid_grant")
        code, text = self.sign_in(stand_in)
        self.assertEqual(3, code)
        self.assertIn("TIDAL refused the sign-in (invalid_grant)", text)
        self.assertFalse(self.session_file.exists())

    def test_an_expired_sign_in(self):
        pkce = service.begin_pkce("id", now=1000)
        with self.assertRaises(service.SignInProblem):
            service.read_callback("tidal://login/auth?code=C&state=" + pkce.state, pkce, now=1000 + 15 * 60)
        self.assertEqual("C", service.read_callback("tidal://login/auth?code=C&state=" + pkce.state, pkce, now=1000 + 15 * 60 - 1))


class OnlyReadingTest(OnlyThisComputer):
    """The function that sends refuses every request that could change the account."""

    def setUp(self):
        super().setUp()
        self.stand_in = StandIn()
        self.addCleanup(self.stand_in.close)
        self.endpoints = self.stand_in.endpoints()

    def test_it_refuses_every_method_other_than_get(self):
        for method in ("PUT", "DELETE", "PATCH", "HEAD", "OPTIONS", "put", "delete"):
            with self.subTest(method=method):
                with self.assertRaises(service.RefusedRequest):
                    service.send_request(self.endpoints, method, self.stand_in.base + "/v1/users/1/favorites/tracks/2", {"Authorization": "Bearer x"})
        self.assertEqual([], self.stand_in.requests)

    def test_it_refuses_a_post_anywhere_but_the_token_address(self):
        for url in (self.stand_in.base + "/v1/users/1/favorites/tracks", self.stand_in.base + "/v1/playlists/x", self.stand_in.base + "/oauth2/token/other",
                    self.stand_in.base + "/oauth2/", self.stand_in.base + "/v2/my-collection/playlists/folders/create-folder"):
            with self.subTest(url=url):
                with self.assertRaises(service.RefusedRequest):
                    service.send_request(self.endpoints, "POST", url, form={"trackIds": "1"})
        with self.assertRaises(service.RefusedRequest):
            service.send_request(self.endpoints, "POST", self.endpoints.token_url)
        self.assertEqual([], self.stand_in.requests)

    def test_it_sends_the_post_to_the_token_address_and_a_get(self):
        self.assertEqual(400, service.send_request(self.endpoints, "POST", self.endpoints.token_url, form={"grant_type": "refresh_token", "refresh_token": "x"}).status)
        self.assertEqual(401, service.send_request(self.endpoints, "GET", self.stand_in.base + "/v1/search").status)
        self.assertEqual(["POST", "GET"], [request["method"] for request in self.stand_in.requests])

    def test_it_sends_only_over_https_unless_the_test_allows_this_computer(self):
        with self.assertRaises(service.RefusedRequest):
            service.send_request(service.Endpoints(), "GET", "http://example.invalid/")
        with self.assertRaises(service.RefusedRequest):
            service.send_request(service.Endpoints(allow_plain_http=True), "GET", "http://example.invalid/")
        with self.assertRaises(service.RefusedRequest):
            service.send_request(service.Endpoints(), "GET", self.stand_in.base + "/v1/search")

    def test_it_does_not_follow_a_redirect_with_the_token(self):
        self.stand_in.status["search"] = 302
        response = service.send_request(self.endpoints, "GET", self.stand_in.base + "/v1/search", {"Authorization": "Bearer " + ACCESS_TOKEN})
        self.assertEqual(302, response.status)
        self.assertEqual(1, len(self.stand_in.requests))

    def test_a_get_is_sent_once_more_after_a_network_error_and_a_post_is_not(self):
        port = unused_port()
        endpoints = service.Endpoints(api="http://127.0.0.1:" + str(port) + "/v1/", auth="http://127.0.0.1:" + str(port) + "/oauth2/", allow_plain_http=True, timeout=1)
        opened = []
        real = service.urllib.request.OpenerDirector.open

        def counting(opener, *arguments, **keywords):
            opened.append(1)
            return real(opener, *arguments, **keywords)

        with mock.patch.object(service.urllib.request.OpenerDirector, "open", counting):
            with self.assertRaises(service.NetworkProblem):
                service.send_request(endpoints, "GET", endpoints.api + "search")
            self.assertEqual(2, len(opened))
            del opened[:]
            with self.assertRaises(service.NetworkProblem):
                service.send_request(endpoints, "POST", endpoints.token_url, form={"a": "b"})
            self.assertEqual(1, len(opened))

    def test_the_script_has_no_other_way_to_send(self):
        source = pathlib.Path(service.__file__).read_text(encoding="utf-8")
        self.assertEqual(1, len(re.findall(r"\burlopen\(|\.open\(request|\bopener\.open\(", source)))
        self.assertNotIn("http.client.HTTPSConnection", source)

    def test_the_requests_that_change_the_account_are_all_listed_with_their_reason(self):
        for key, reason in service.NOT_CHECKED.items():
            if key.split()[0] != "GET":
                self.assertEqual("changes the account", reason, key)
        self.assertGreaterEqual(len([key for key in service.NOT_CHECKED if key.split()[0] in ("POST", "PUT", "DELETE")]), 18)
        for entry in service.CHECKS:
            for key in entry.covers:
                self.assertIn(key.split()[0], ("GET", "DYNAMIC"), entry.name + " must send a reading request only")


# --- Coverage by construction

def strip_comments(source):
    source = re.sub(r"/\*.*?\*/", "", source, flags=re.S)
    return "\n".join(line for line in source.splitlines() if not line.lstrip().startswith("//"))


def end_of_string(source, index):
    """The index after the Kotlin string that starts at source[index]. It may hold an interpolation with strings of its own."""
    index += 1
    while True:
        sign = source[index]
        if sign == "\\":
            index += 2
        elif sign == '"':
            return index + 1
        elif source.startswith("${", index):
            depth = 0
            index += 1
            while True:
                sign = source[index]
                if sign == '"':
                    index = end_of_string(source, index)
                    continue
                if sign == "{":
                    depth += 1
                elif sign == "}":
                    depth -= 1
                    if depth == 0:
                        index += 1
                        break
                index += 1
        else:
            index += 1


def end_of_call(source, open_index):
    depth = 0
    index = open_index
    while True:
        sign = source[index]
        if sign == '"':
            index = end_of_string(source, index)
            continue
        if sign == "(":
            depth += 1
        elif sign == ")":
            depth -= 1
            if depth == 0:
                return index
        index += 1


def templates(literal):
    """The paths that a Kotlin string stands for. An interpolation with if and two strings stands for two paths."""
    alternative = re.search(r'\$\{if \([^)]*\) "([^"]+)" else "([^"]+)"\}', literal)
    if alternative:
        return [path for option in alternative.groups() for path in templates(literal[:alternative.start()] + option + literal[alternative.end():])]
    return [re.sub(r"\$[A-Za-z_]\w*", "{}", re.sub(r"\$\{[^}]*\}", "{}", literal))]


def find_requests(source):
    """Every request address of a Kotlin client, as "METHOD VERSION path". A request whose address the caller hands in is "DYNAMIC function"."""
    source = strip_comments(source)
    found = {}
    for match in re.finditer(r"\b(request|form)\(", source):
        if re.search(r"fun\s+$", source[:match.start()]):
            continue
        open_index = match.end() - 1
        arguments = source[open_index + 1:end_of_call(source, open_index)]
        first = arguments.lstrip()
        if match.group(1) == "form":
            keys = ["POST auth " + path for path in templates(first[1:first.index('"', 1)])]
        elif first.startswith('"'):
            literal = first[1:end_of_string(first, 0) - 1]
            method = (re.search(r'\bmethod\s*=\s*"(\w+)"', arguments) or [None, "GET"])[1]
            version = "v2" if re.search(r"\bbase\s*=\s*apiBaseV2", arguments) else "v1"
            keys = [method + " " + version + " " + path for path in templates(literal)]
        else:
            name = re.match(r"\w+", first).group(0)
            function = re.findall(r"fun\s+(?:<[^>]+>\s*)?(\w+)", source[:match.start()])[-1]
            start = source.rfind("val " + name + " = when", 0, match.start())
            if start >= 0 and start > source.rfind("fun " + function, 0, match.start()):
                keys = ["GET v1 " + path for literal in re.findall(r'->\s*"((?:[^"\\]|\\.)*)"', source[start:match.start()]) for path in templates(literal)]
            else:
                keys = ["DYNAMIC " + function]
        for key in keys:
            found.setdefault(key, []).append(match.group(1))
    for match in re.finditer(r'\bapiBase\s*\+\s*"([^"]+)"', source):
        found.setdefault("GET v1 " + match.group(1), []).append("sessions")
    for match in re.finditer(r'"https://login\.tidal\.com/(\w+)"', source):
        found.setdefault("GET login " + match.group(1), []).append("browser")
    return found


@unittest.skipUnless(KOTLIN_CLIENT.exists(), "the Kotlin source of the app is not next to this script")
class CoverageTest(unittest.TestCase):
    def setUp(self):
        self.found = set(find_requests(KOTLIN_CLIENT.read_text(encoding="utf-8")))

    def test_every_request_of_the_client_is_checked_or_not_checked_with_a_reason(self):
        decided = service.covered_keys() | set(service.NOT_CHECKED)
        self.assertEqual([], sorted(self.found - decided), "A request of TidalClient.kt that the script neither checks nor lists in NOT_CHECKED. Decide it.")

    def test_the_script_names_no_request_that_the_client_does_not_send(self):
        decided = service.covered_keys() | set(service.NOT_CHECKED)
        self.assertEqual([], sorted(decided - self.found), "A check or an entry of NOT_CHECKED for a request that is no longer in TidalClient.kt")

    def test_a_request_is_either_checked_or_not_checked(self):
        self.assertEqual(set(), service.covered_keys() & set(service.NOT_CHECKED))
        for key, reason in service.NOT_CHECKED.items():
            self.assertTrue(reason.strip(), key)

    def test_the_requests_that_come_from_the_caller_are_all_explained(self):
        self.assertEqual({key for key in self.found if key.startswith("DYNAMIC")}, set(service.CALLER_SUPPLIED))

    def test_the_counts(self):
        checked = self.found & service.covered_keys()
        not_checked = self.found & set(service.NOT_CHECKED)
        self.assertEqual(len(self.found), len(checked) + len(not_checked))
        self.assertGreater(len(checked), 20)
        self.assertGreater(len(not_checked), 18)
        print("\nrequests found in TidalClient.kt: %d = checked %d + not checked %d (checks in the script: %d)" % (len(self.found), len(checked), len(not_checked), len(service.CHECKS) + 1))

    def test_a_new_request_in_the_kotlin_file_fails_the_coverage(self):
        source = KOTLIN_CLIENT.read_text(encoding="utf-8")
        for added, key in (('    suspend fun newThing(id: String) = request("tracks/$id/similar", mapOf("limit" to "5"))\n', "GET v1 tracks/{}/similar"),
                           ('    suspend fun newWrite(id: String) { request("users/${userId()}/blocks/$id", method = "POST") }\n', "POST v1 users/{}/blocks/{}"),
                           ('    suspend fun newTwo(id: String) { request("my-collection/things", method = "DELETE", base = apiBaseV2) }\n', "DELETE v2 my-collection/things"),
                           ('    suspend fun newDynamic(address: String) = request(address)\n', "DYNAMIC newDynamic")):
            changed = source.replace("    fun signOut()", added + "    fun signOut()")
            self.assertNotEqual(source, changed)
            with self.subTest(key=key):
                new = set(find_requests(changed)) - self.found
                self.assertEqual({key}, new)
                self.assertEqual({key}, new - service.covered_keys() - set(service.NOT_CHECKED))

    def test_the_reader_finds_what_it_must(self):
        for key in ("GET v1 albums/{}/credits", "GET v1 tracks/{}/credits", "GET v1 videos/{}", "PUT v2 my-collection/playlists/folders/move",
                    "DELETE v1 users/{}/favorites/playlists/{}", "GET v2 my-collection/playlists/folders", "GET v1 sessions", "POST auth token", "GET v1 albums/{}/tracks",
                    "GET v1 mixes/{}/items"):
            self.assertIn(key, self.found)
        self.assertNotIn("DYNAMIC tracksPage", self.found)
        self.assertNotIn("DYNAMIC release", self.found)


@unittest.skipUnless(KOTLIN_CLIENT.exists() and KOTLIN_IDENTITY.exists(), "the Kotlin source of the app is not next to this script")
class SameAsTheAppTest(unittest.TestCase):
    def test_the_client_of_the_script_is_the_client_of_the_app(self):
        source = KOTLIN_IDENTITY.read_text(encoding="utf-8")
        pieces = re.findall(r'decode\("([A-Za-z0-9+/=]+)"\)', source[source.index("fun identity()"):])
        self.assertEqual(4, len(pieces))

        def decode(value):
            return base64.b64decode(value).decode("utf-8")

        app_id = decode(decode(pieces[0]) + decode(pieces[1]))
        app_secret = decode(decode(pieces[2]) + decode(pieces[3]))
        client_id, client_secret = service.client_identity()
        self.assertTrue(client_id == app_id, "The client id of the script differs from the client id of the app")
        self.assertTrue(client_secret == app_secret, "The client secret of the script differs from the one of the app")
        self.assertEqual(tuple(pieces[:2]), service.CLIENT_ID_PIECES)
        self.assertEqual(tuple(pieces[2:]), service.CLIENT_SECRET_PIECES)

    def test_the_sign_in_address_has_the_parameters_of_the_app_in_the_same_order(self):
        source = KOTLIN_CLIENT.read_text(encoding="utf-8")
        body = source[source.index("fun beginPkce()"):source.index("suspend fun completePkce")]
        names = re.findall(r'"(\w+)" to ', body[body.index("mapOf("):body.index(".forEach")])
        self.assertEqual(names, [name for name, _ in urllib.parse.parse_qsl(urllib.parse.urlsplit(service.begin_pkce("id").address).query)])
        self.assertIn('"https://login.tidal.com/authorize"', body)
        self.assertEqual("https://login.tidal.com/authorize", service.LOGIN_ADDRESS)
        self.assertIn('"scope" to "r_usr w_usr"', body)
        self.assertIn("PKCE_REDIRECT = SignInCallback.NATIVE", source)
        self.assertIn('const val NATIVE = "tidal://login/auth"', (KOTLIN_CORE / "SignInCallback.kt").read_text(encoding="utf-8"))

    def test_the_token_requests_have_the_fields_of_the_app(self):
        exchange, refresh = form_names_of_the_app()
        self.assertEqual(["code", "client_id", "grant_type", "redirect_uri", "scope", "code_verifier", "client_unique_key"], exchange)
        self.assertEqual(["client_id", "client_secret", "grant_type", "refresh_token"], refresh)

    def test_the_api_addresses_are_those_of_the_app(self):
        source = KOTLIN_CLIENT.read_text(encoding="utf-8")
        self.assertIn('apiBase: String = "' + service.API_BASE + '"', source)
        self.assertIn('authBase: String = "' + service.AUTH_BASE + '"', source)
        self.assertIn('apiBaseV2: String = "' + service.API_BASE_V2 + '"', source)

    @unittest.skipUnless(VERSIONS.exists(), "the version file of the app is not next to this script")
    def test_the_user_agent_is_that_of_the_http_library_of_the_app(self):
        version = re.search(r'^okhttp = "([^"]+)"', VERSIONS.read_text(encoding="utf-8"), re.M).group(1)
        self.assertEqual("okhttp/" + version, service.APP_USER_AGENT)
        app = (ROOT / "app" / "src" / "main" / "kotlin" / "io" / "github" / "yyan115" / "opentune" / "OpenTuneApp.kt").read_text(encoding="utf-8")
        self.assertNotIn("useragent", app.lower(), "The app sets a User-Agent of its own, so the script must send that one")

    def test_the_quality_names_are_those_of_the_app(self):
        models = (KOTLIN_CORE / "Models.kt").read_text(encoding="utf-8")
        names = re.search(r"enum class AudioQuality \{([^}]*)\}", models).group(1)
        self.assertEqual(sorted(name.strip() for name in names.split(",")), sorted(service.QUALITIES))

    def test_the_fixed_ids_come_from_the_recorded_answers(self):
        recorded = "".join(path.read_text(encoding="utf-8") for path in (FIXTURES / "live").glob("*.json"))
        for identifier in (service.ARTIST_ID, service.ALBUM_ID, service.TRACK_ID, service.PLAYLIST_ID, service.MIX_ID, service.VIDEO_ID) + service.LYRICS_TRACK_IDS:
            self.assertIn(identifier, recorded)


class PortableTest(unittest.TestCase):
    def test_the_script_uses_the_standard_library_only_and_the_syntax_of_python_3_9(self):
        import ast
        source = pathlib.Path(service.__file__).read_text(encoding="utf-8")
        tree = ast.parse(source, feature_version=(3, 9))
        modules = {alias.name.split(".")[0] for node in ast.walk(tree) if isinstance(node, ast.Import) for alias in node.names}
        modules |= {node.module.split(".")[0] for node in ast.walk(tree) if isinstance(node, ast.ImportFrom)}
        self.assertEqual({"__future__", "argparse", "base64", "csv", "datetime", "gzip", "hashlib", "hmac", "http", "io", "json", "os", "re", "secrets", "socket", "sys", "time",
                          "urllib", "xml"}, modules)

    def test_a_copy_of_the_file_runs_alone(self):
        folder = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, folder, True)
        copy = os.path.join(folder, "tidal_service_check.py")
        shutil.copy(service.__file__, copy)
        result = subprocess.run([sys.executable, "-I", copy, "--help"], capture_output=True, text=True, cwd=folder, timeout=60)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("login", result.stdout)
        missing = subprocess.run([sys.executable, "-I", copy, "run"], capture_output=True, text=True, cwd=folder, timeout=60,
                                 env={service.SESSION_VARIABLE: os.path.join(folder, "none.json"), "PATH": os.environ.get("PATH", "")})
        self.assertEqual(2, missing.returncode)
        self.assertIn("There is no session file", missing.stdout)


if __name__ == "__main__":
    unittest.main()
