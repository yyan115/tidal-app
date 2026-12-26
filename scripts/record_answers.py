#!/usr/bin/env python3
"""Records real answers of the TIDAL service as test fixtures, for the requests of TidalClient.kt.

A test that reads an answer of the service shows what the service sent, and a test that reads an answer that its author made up shows what the author
expected. This script takes the answers from the service, in the form that the app sends each request, and passes each one through
scripts/sanitize_fixture.py before it is written. The raw answer is never written anywhere. Each file holds one exchange: the request as the app sends it,
with a name for each part that belongs to the account, the status, the ETag when there is one, and the answer. The table index.json in the same folder names
the file of every request of the app.

    record_answers.py reads     the requests that read: pages, the catalogue, the streams, and the refresh of the sign-in
    record_answers.py changes   the requests that change the account, on things that the run makes itself
    record_answers.py clean     no request: the files that are there go through the sanitizer again, after a change of its rules

The session is the one that tidal_service_check.py makes, and it is read in the same way (see there). Nothing of it is printed or written.

The rules of a run:
- Each request is sent once, with a pause of at least two seconds before it, and a run sends at most --budget requests (150 at most).
- A request that is answered with 401, 403 or 429 stops the run at once, and nothing more is sent. The run says what it made and could not take back.
- The command changes sends a change only for a thing that the run made itself: a playlist and a folder with a name that starts with opentune-recording-, and a
  favourite that was not a favourite before. Each change is taken back, in the opposite order, also when a step fails in the middle. The account is read before
  the first change and after the last one, and the run says whether the two are the same.
- An answer that still holds something of the account after the sanitizer, such as the user id, a token, an email address, a name or a date of the account, is not
  written.

Exit codes: 0 done, 1 a step failed (in reads the others go on, in changes what the run made was taken back), 2 no session, or the session is refused, 3 stopped by a sign of a block or by the
limit, or something that the run made is still there.
"""
from __future__ import annotations

import argparse
import base64
import gzip
import http.client
import io
import json
import os
import pathlib
import re
import secrets
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

HERE = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import sanitize_fixture  # noqa: E402
import tidal_service_check as service  # noqa: E402

DEFAULT_OUT = HERE.parent / "core" / "src" / "test" / "resources" / "fixtures" / "recorded"
MIN_PAUSE = 2.0
PAUSE = 2.5
MAX_BUDGET = 150
# The items that an answer keeps. The total of the service stays.
ITEMS = 2
PREFIX = "opentune-recording-"
BLOCKED = (401, 403, 429)
PAGE = {"locale": service.LOCALE, "deviceType": "PHONE"}
# The items that the script asks for or saves itself. They are well known and say nothing about the account, so their identifiers stay in its lists.
PLAYLIST_TRACKS = ("112706878", "112706881")
WELL_KNOWN = {service.TRACK_ID, service.ALBUM_ID, service.ARTIST_ID, service.PLAYLIST_ID, service.MIX_ID, service.VIDEO_ID, *service.LYRICS_TRACK_IDS, *PLAYLIST_TRACKS}
# The requests of TidalClient.kt that change the account, as the tests of the service check name them.
CHANGING = {key for key in service.NOT_CHECKED if key.split()[0] in ("POST", "PUT", "DELETE")}
# The requests that make a thing, which the run may send without owning anything yet.
MAKING = {"POST v1 users/{}/playlists", "PUT v2 my-collection/playlists/folders/create-folder"}

EMAIL = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}")
TOKEN_LIKE = re.compile(r"eyJ[A-Za-z0-9_-]{8,}\.")
ADDRESS = re.compile(r"https?://[^\s\"'<>]+")
MADE_UP_ADDRESS = re.compile(r"https?://(example\.invalid|www\.w3\.org)(/.*)?")
# A date in the text of a file: a day, with a time or without one, or a number of milliseconds since 1970.
ANY_DATE = re.compile(r"(?<!\d)(?:19|20)\d\d-\d\d-\d\d[^\s\"]*|(?<!\w)1\d{12}(?!\w)")
FIXED_DATE = re.compile(r"2020-\d\d-\d\d(?:T00:00:00(?:\.0+)?(?:Z|[+-]00:?00)?)?|15[78]\d{5}00000")
CATALOGUE_DATE = re.compile(r'\s*"(?:releaseDate|streamStartDate)": ')


class Stop(Exception):
    """TIDAL showed a sign of a block, or the limit of requests is reached. Nothing more is sent."""


class StepFailed(Exception):
    """A request had a status that the step did not expect, or an answer that cannot be recorded. The run takes back what it made."""


class Refused(Exception):
    """The run was about to send a request that it must not send, or the session is refused."""


def written(exchange):
    """The text of the file of an exchange."""
    return json.dumps(exchange, indent=1, ensure_ascii=False) + "\n"


def recorded_files(folder):
    """The files of recorded answers in the folder, without the table that names them."""
    return [file for file in sorted(pathlib.Path(folder).glob("*.json")) if file.name != "index.json"]


def clean(folder, log):
    """Writes the recorded files again after the sanitizer. All of them are read before the first is written, so that no made-up text is given twice."""
    sanitizer = sanitize_fixture.Sanitizer(ITEMS, kept=WELL_KNOWN)
    exchanges = {file: json.loads(file.read_text(encoding="utf-8")) for file in recorded_files(folder)}
    for exchange in exchanges.values():
        sanitizer.prepare(exchange)
    changed = 0
    for file, exchange in exchanges.items():
        text = written(sanitize_fixture.sanitize_exchange(exchange, sanitizer))
        if text != file.read_text(encoding="utf-8"):
            file.write_text(text, encoding="utf-8")
            log("Cleaned " + file.name)
            changed += 1
    log("Files read: %d. Files changed: %d. Requests sent: 0." % (len(exchanges), changed))
    return 0


class Exchange:
    """One answer, with what is needed to write it down."""

    def __init__(self, status, headers, body):
        self.status, self.headers = status, headers
        self.json = None
        self.readable = True
        if body.strip():
            try:
                self.json = json.loads(body.decode("utf-8"))
            except ValueError:
                self.readable = False
        self.key = self.shown = self.form = None
        self.private = False

    @property
    def etag(self):
        return self.headers.get("etag")


def paths_of(value, matches, path=""):
    """The keys on the way to each value that matches, so that a leak can be named without its value."""
    found = []
    if isinstance(value, dict):
        for key, inner in value.items():
            found += paths_of(inner, matches, path + "." + str(key))
    elif isinstance(value, list):
        for inner in value[:ITEMS + 1]:
            found += paths_of(inner, matches, path + "[]")
    elif matches(value):
        found.append(path or ".")
    return found


def dates_of_account(text):
    """The dates in the text of a file that are neither fixed nor of the catalogue. It reads the lines and not the answer, so that it does not depend on what the
    sanitizer takes for a date."""
    return [date for line in text.splitlines() if not CATALOGUE_DATE.match(line) for date in ANY_DATE.findall(line) if not FIXED_DATE.fullmatch(date)]


def words_of(value, keys):
    """The text that a raw answer holds under the keys that name things."""
    found = set()
    if isinstance(value, dict):
        for key, inner in value.items():
            if key in keys and isinstance(inner, str) and len(inner) >= 4:
                found.add(inner)
            found |= words_of(inner, keys)
    elif isinstance(value, list):
        for inner in value:
            found |= words_of(inner, keys)
    return found


class Recorder:
    def __init__(self, endpoints, session, access_token, out, sleep=time.sleep, pause=PAUSE, budget=MAX_BUDGET, log=print):
        self.endpoints, self.session, self.token, self.out = endpoints, session, access_token, pathlib.Path(out)
        self.sleep, self.pause, self.budget, self.log = sleep, max(pause, MIN_PAUSE), min(budget, MAX_BUDGET), log
        self.sent = 0
        self.blocked = None
        self.values = {"user": session["userId"], "country": session["country"]}
        self.sanitizer = sanitize_fixture.Sanitizer(ITEMS, session["userId"], WELL_KNOWN)
        # Texts that no file may hold: the tokens, and what the answer of the token address says about the person.
        self.secrets = [session["refreshToken"], access_token]
        self.changes_allowed = False
        self.mine = set()
        self.names = []
        self.token_answer = None

    # --- The request

    def fill(self, text):
        for name, value in self.values.items():
            text = text.replace("{" + name + "}", value)
        return text

    @staticmethod
    def method_and_version(key):
        words = key.split()
        return ("GET", "v1") if words[0] == "DYNAMIC" else (words[0], words[1])

    def target(self, version, path, params, country):
        """The address that is sent, and the address as it is written down, with a name for each part that belongs to the account."""
        base = self.endpoints.api_v2 if version == "v2" else self.endpoints.api
        real = service._query_address(base, self.fill(path), {name: self.fill(value) for name, value in (params or {}).items()},
                                      self.values["country"] if country else None)
        shown = service._query_address(version + "/", path, params, "{country}" if country else None)
        return real, re.sub(r"%7B(\w+)%7D", r"{\1}", shown)

    def guard(self, key, thing):
        if not self.changes_allowed:
            raise Refused("This command changes nothing, and it was about to send " + key)
        if key not in CHANGING:
            raise Refused(key + " is no request of the app that changes the account")
        if thing is None and key not in MAKING:
            raise Refused(key + " names no thing that this run made")
        if thing is not None and thing not in self.mine:
            raise Refused(key + " is for a " + thing[0] + " that this run did not make")

    def claim(self, thing):
        self.mine.add(thing)

    def send(self, method, url, headers, data):
        """The only place where this script sends a request to the API. It never sends one after a sign of a block, and never one past the limit."""
        if self.blocked:
            raise Stop(self.blocked)
        if self.sent >= self.budget:
            raise Stop("The limit of %d requests is reached." % self.budget)
        parts = urllib.parse.urlsplit(url)
        plain = self.endpoints.allow_plain_http and parts.hostname in ("127.0.0.1", "localhost", "::1")
        if not url.startswith((self.endpoints.api, self.endpoints.api_v2)) or (parts.scheme != "https" and not plain):
            raise Refused("A request to an address that the app does not use")
        if self.sent:
            self.sleep(self.pause)
        self.sent += 1
        handlers = [service._NoRedirects()] + ([urllib.request.ProxyHandler({})] if self.endpoints.allow_plain_http else [])
        request = urllib.request.Request(url, data=data, headers=dict({"User-Agent": service.APP_USER_AGENT}, **headers), method=method)
        try:
            try:
                response = urllib.request.build_opener(*handlers).open(request, timeout=self.endpoints.timeout)
            except urllib.error.HTTPError as error:
                response = error
            try:
                body = response.read(service.MAX_JSON_BYTES + 1)
                lowered = {name.lower(): value for name, value in response.headers.items()}
                status = response.status if hasattr(response, "status") else response.code
            finally:
                response.close()
        except (urllib.error.URLError, OSError, http.client.HTTPException, EOFError) as error:
            raise StepFailed("No answer came (" + service._network_reason(error) + ").")
        if lowered.get("content-encoding", "").lower() == "gzip":
            body = gzip.GzipFile(fileobj=io.BytesIO(body)).read(service.MAX_JSON_BYTES + 1)
        if status in BLOCKED:
            self.blocked = "TIDAL answered with the status %d." % status
            raise Stop(self.blocked)
        return Exchange(status, lowered, body[:service.MAX_JSON_BYTES])

    def call(self, key, path, params=None, form=None, match=None, name=None, expect=None, tolerate=(), country=True, accept=True, thing=None, private=False):
        """One request of the app. The path may name {user}, {country} and the things of the run, which are never written. A reading request is expected to be answered
        with 200 and a request that changes something with any status of success."""
        method, version = self.method_and_version(key)
        expect = expect or ((200,) if method == "GET" else tuple(range(200, 300)))
        if method != "GET":
            self.guard(key, thing)
        url, shown = self.target(version, path, params, country)
        headers = {"Authorization": "Bearer " + self.token, "Accept-Encoding": "gzip"}
        if accept:
            headers["Accept"] = "application/json"
        if match:
            headers["If-None-Match"] = match
        data = None
        if form is not None:
            data = urllib.parse.urlencode({field: self.fill(value) for field, value in form.items()}).encode("ascii")
            headers["Content-Type"] = "application/x-www-form-urlencoded"
        elif method in ("POST", "PUT"):
            data = b""
        exchange = self.send(method, url, headers, data)
        exchange.key, exchange.shown, exchange.private = key, shown, private
        exchange.form = urllib.parse.urlencode(form) if form else None
        if exchange.status not in expect and exchange.status not in tolerate:
            raise StepFailed("%s was answered with the status %d, and the step expected %s." % (key, exchange.status, " or ".join(map(str, expect[:3]))))
        if not exchange.readable:
            raise StepFailed(key + " was answered with text that is no JSON.")
        self.log("%s -> %d%s" % (key, exchange.status, " (" + name + ".json)" if name else ""))
        if name:
            self.record(name, exchange)
        return exchange

    # --- The file

    def record(self, name, exchange, raw=None):
        """Writes the exchange as it is after the sanitizer. [raw] is the answer, when the exchange does not hold it."""
        envelope = {"request": exchange.key, "path": exchange.shown}
        if exchange.form:
            envelope["form"] = re.sub(r"%7B(\w+)%7D", r"{\1}", exchange.form)
        envelope["status"] = exchange.status
        if exchange.etag:
            envelope["etag"] = exchange.etag
        raw = exchange.json if raw is None else raw
        if raw is not None:
            envelope["body"] = raw
        envelope = sanitize_fixture.sanitize_exchange(envelope, self.sanitizer)
        body = envelope.get("body")
        text = written(envelope)
        problems = self.leaks(text, words_of(raw, sanitize_fixture.NAMING) - sanitize_fixture.LABELS if exchange.private else set())
        if problems:
            where = paths_of(body, lambda value: re.search(r"(?<!\d)" + re.escape(self.values["user"]) + r"(?!\d)", str(value)) is not None
                             or any(secret and secret in str(value) for secret in self.secrets)
                             or any(not MADE_UP_ADDRESS.fullmatch(address) for address in ADDRESS.findall(str(value))))
            raise StepFailed("The answer for %s still holds %s after the sanitizer%s. It is not written."
                             % (name, ", ".join(problems), " (at " + ", ".join(sorted(set(where))) + ")" if where else ""))
        self.out.mkdir(parents=True, exist_ok=True)
        (self.out / (name + ".json")).write_text(text, encoding="utf-8")
        self.names.append(name)

    def leaks(self, text, private_words):
        """What of the account a text still holds. The kinds are named and the values never."""
        found = []
        if any(secret and secret in text for secret in self.secrets):
            found.append("a token or an identifier of the session")
        if re.search(r"(?<!\d)" + re.escape(self.values["user"]) + r"(?!\d)", text):
            found.append("the user id")
        if re.search(r'"' + re.escape(self.values["country"]) + r'"', text):
            found.append("the country of the account")
        if any(address != "person@example.invalid" for address in EMAIL.findall(text)):
            found.append("an email address")
        if TOKEN_LIKE.search(text):
            found.append("text that looks like a token")
        if any(word in text for word in private_words):
            found.append("a name from the library of the account")
        if any(len(real) > 5 and sanitize_fixture.number_of(kind, real) is None and re.search(r"(?<!\w)" + re.escape(real) + r"(?!\w)", text)
               for real, kind in self.sanitizer.hidden.items()):
            found.append("an identifier from the library of the account")
        try:
            decoded = [base64.b64decode(value, validate=True).decode("utf-8") for value in re.findall(r'"manifest": "([^"]+)"', text)]
        except ValueError:
            decoded = ["http://unreadable-manifest.invalid/"]
        if any(not MADE_UP_ADDRESS.fullmatch(address) for address in ADDRESS.findall(text + "\n".join(decoded))):
            found.append("an address that is not made up")
        if dates_of_account(text + "\n".join(decoded)):
            found.append("a date of the account")
        return found

    # --- The token

    def refresh(self):
        """The refresh of the sign-in, as the app makes it. Returns the new refresh token, or None when the service gave none."""
        client_id, client_secret = service.client_identity()
        form = {"client_id": client_id, "client_secret": client_secret, "grant_type": "refresh_token", "refresh_token": self.session["refreshToken"]}
        response = service.send_request(self.endpoints, "POST", self.endpoints.token_url, form=form)
        self.sent += 1
        if response.status in BLOCKED or response.status >= 500:
            self.blocked = "TIDAL answered the token request with the status %d." % response.status
            raise Stop(self.blocked)
        try:
            answer = json.loads(response.body.decode("utf-8"))
            access = answer["access_token"]
            if response.status != 200 or not isinstance(access, str) or any(not "!" <= sign <= "~" for sign in access):
                raise ValueError
        except (ValueError, KeyError, TypeError):
            raise Refused("TIDAL refused the session. Make it again with tidal_service_check.py login.")
        self.token = access
        rotated = answer.get("refresh_token")
        rotated = rotated if isinstance(rotated, str) and rotated.strip() else None
        self.secrets += [access] + ([rotated] if rotated else [])
        # What the answer says about the person must not reach any file, so that a name of the person in another answer is found.
        self.secrets += sorted(words_of(answer.get("user"), sanitize_fixture.PERSONAL))
        exchange = Exchange(response.status, {}, b"")
        exchange.key, exchange.shown = "POST auth token", "v1/oauth2/token"
        exchange.form = "client_id={client_id}&client_secret={client_secret}&grant_type=refresh_token&refresh_token={refresh_token}"
        self.token_answer = (exchange, answer)
        return rotated

    def record_token(self, name):
        exchange, answer = self.token_answer
        self.log("POST auth token -> %d (%s.json)" % (exchange.status, name))
        self.record(name, exchange, answer)


# --- The requests that read

def artist_modules(recorder, state):
    """The page of the artist, read once, for the addresses that its modules name. It is the request that the checks of the service make."""
    if "artist" not in state:
        answer = recorder.call("DYNAMIC pageJson", "pages/artist", dict(PAGE, artistId=service.ARTIST_ID))
        state["artist"] = [module for row in (answer.json or {}).get("rows", []) for module in row.get("modules", [])]
    return state["artist"]


def module_address(recorder, state, kinds, place):
    for module in artist_modules(recorder, state):
        if module.get("type") in kinds:
            value = (module.get("pagedList") or {}).get("dataApiPath") if place == "dataApiPath" else (module.get("showMore") or {}).get("apiPath")
            if isinstance(value, str) and value:
                return value
    raise StepFailed("The page of the artist has no module of the type " + " or ".join(kinds) + " with " + place + ".")


def lyrics(recorder):
    """The first of the well-known tracks that has lyrics. A track without lyrics is answered with 404, which the app takes for no lyrics. That answer is recorded."""
    missing = False
    for track in service.LYRICS_TRACK_IDS:
        exchange = recorder.call("GET v1 tracks/{}/lyrics", "tracks/" + track + "/lyrics", PAGE, expect=(200, 404))
        if exchange.status == 404:
            if not missing:
                recorder.record("track-lyrics-missing", exchange)
                missing = True
            continue
        recorder.record("track-lyrics", exchange)
        return
    raise StepFailed("None of the well-known tracks has lyrics.")


def reading_steps(recorder, state):
    """Each step is a name and a function. The names are those of the files."""
    track, album, artist, paged = service.TRACK_ID, service.ALBUM_ID, service.ARTIST_ID, {"limit": "100", "offset": "0"}
    more = tuple(service.CAROUSELS) + service.TRACK_MODULES
    steps = [("session", lambda: recorder.call("GET v1 sessions", "sessions", country=False, accept=False, name="session", private=True))]
    # The pages for_you and my_collection name what the account played.
    for name, path, query, private in (("page-explore", "pages/explore", {}, False), ("page-for-you", "pages/for_you", {}, True),
                                       ("page-my-mixes", "pages/my_collection_my_mixes", {}, True), ("page-mix", "pages/mix", {"mixId": service.MIX_ID}, False)):
        steps.append((name, lambda path=path, query=query, name=name, private=private: recorder.call(
            "DYNAMIC pageJson", path, dict(PAGE, **query), name=name, private=private)))
    steps += [
        ("page-show-more", lambda: recorder.call("DYNAMIC pageJson", module_address(recorder, state, more, "apiPath"), PAGE, name="page-show-more")),
        ("module-items-tracks", lambda: recorder.call("DYNAMIC moduleItems", module_address(recorder, state, ("TRACK_LIST",), "dataApiPath"),
                                                      dict(PAGE, offset="0", limit="50"), name="module-items-tracks")),
        ("module-items-albums", lambda: recorder.call("DYNAMIC moduleItems", module_address(recorder, state, ("ALBUM_LIST",), "dataApiPath"),
                                                      dict(PAGE, offset="0", limit="50"), name="module-items-albums")),
    ]
    for name, key, path, query in (
            ("album-info", "GET v1 albums/{}", "albums/" + album, None),
            ("album-tracks", "GET v1 albums/{}/tracks", "albums/" + album + "/tracks", paged),
            ("album-credits", "GET v1 albums/{}/credits", "albums/" + album + "/credits", None),
            ("artist-info", "GET v1 artists/{}", "artists/" + artist, None),
            ("artist-albums", "GET v1 artists/{}/albums", "artists/" + artist + "/albums", paged),
            ("artist-radio", "GET v1 artists/{}/radio", "artists/" + artist + "/radio", {"limit": "100"}),
            ("artist-top-tracks", "GET v1 artists/{}/toptracks", "artists/" + artist + "/toptracks", {"limit": "100"}),
            ("mix-items", "GET v1 mixes/{}/items", "mixes/" + service.MIX_ID + "/items", {"limit": "100"}),
            ("playlist-info", "GET v1 playlists/{}", "playlists/" + service.PLAYLIST_ID, None),
            ("playlist-items", "GET v1 playlists/{}/items", "playlists/" + service.PLAYLIST_ID + "/items", paged),
            ("track-info", "GET v1 tracks/{}", "tracks/" + track, None),
            ("track-credits", "GET v1 tracks/{}/credits", "tracks/" + track + "/credits", None),
            ("track-radio", "GET v1 tracks/{}/radio", "tracks/" + track + "/radio", {"limit": "100"}),
            ("video-info", "GET v1 videos/{}", "videos/" + service.VIDEO_ID, None)):
        steps.append((name, lambda key=key, path=path, query=query, name=name: recorder.call(key, path, query, name=name)))
    steps.append(("folders-root", lambda: recorder.call("GET v2 my-collection/playlists/folders", FOLDER_LIST, FOLDER_QUERY, name="folders-root", private=True)))
    steps.append(("track-lyrics", lambda: lyrics(recorder)))
    for quality, name in (("HIGH", "track-playback-high"), ("LOSSLESS", "track-playback-lossless"), ("HI_RES_LOSSLESS", "track-playback-hi-res")):
        steps.append((name, lambda quality=quality, name=name: recorder.call(
            "GET v1 tracks/{}/playbackinfopostpaywall", "tracks/" + track + "/playbackinfopostpaywall",
            {"audioquality": quality, "playbackmode": "STREAM", "assetpresentation": "FULL"}, name=name)))
    steps.append(("video-playback", lambda: recorder.call(
        "GET v1 videos/{}/playbackinfopostpaywall", "videos/" + service.VIDEO_ID + "/playbackinfopostpaywall",
        {"videoquality": "HIGH", "playbackmode": "STREAM", "assetpresentation": "FULL"}, name="video-playback")))
    return steps


# --- The requests that change the account

# The lists of the library: the name of the file, the request, the address, the parameters of a page and the parameters of the look for changes.
LISTS = (
    ("saved-tracks", "GET v1 users/{}/favorites/tracks", "users/{user}/favorites/tracks", {"limit": "100", "offset": "0", "order": "DATE", "orderDirection": "DESC"}, 100,
     {"limit": "1", "order": "DATE", "orderDirection": "DESC"}),
    ("saved-albums", "GET v1 users/{}/favorites/albums", "users/{user}/favorites/albums", {"limit": "100", "offset": "0"}, 100, {"limit": "1"}),
    ("followed-artists", "GET v1 users/{}/favorites/artists", "users/{user}/favorites/artists", {"limit": "100", "offset": "0"}, 100, {"limit": "1"}),
    ("playlists-of-account", "GET v1 users/{}/playlistsAndFavoritePlaylists", "users/{user}/playlistsAndFavoritePlaylists", {"limit": "50", "offset": "0"}, 50,
     {"limit": "1"}),
)
FOLDER_LIST = "my-collection/playlists/folders"
FOLDER_QUERY = {"folderId": "root", "limit": "50", "order": "NAME", "orderDirection": "ASC", "includeOnly": ""}
# What the run saves and takes back. The kind, the name of the form field and the item. Each is a public item of the catalogue.
FAVORITES = (("tracks", "trackIds", "track"), ("albums", "albumIds", "album"), ("artists", "artistIds", "artist"), ("playlists", "uuids", "playlist"))


def identifier(entry):
    item = entry.get("item") or entry.get("playlist") or entry
    return str(item.get("uuid") or item.get("id"))


def title_of(entry):
    return str((entry.get("playlist") or entry.get("item") or entry).get("title"))


def read_all(recorder, key, path, params, size):
    """The entries of a list, page after page, as TidalClient.allPages reads them."""
    entries, offset = [], 0
    while True:
        data = recorder.call(key, path, dict(params, offset=str(offset))).json or {}
        items = [entry for entry in data.get("items", []) if isinstance(entry, dict)]
        entries += items
        total = data.get("totalNumberOfItems", -1)
        if not items or (total >= 0 and total - offset <= size) or (total < 0 and len(items) < size):
            return entries, total
        offset += size


def snapshot(recorder):
    """What the account holds, read in the forms of the app: the number and the identifiers of each list, the names of the playlists and the folders."""
    state = {}
    for name, key, path, params, size, _ in LISTS:
        entries, total = read_all(recorder, key, path, params, size)
        state[name] = {"total": total, "identifiers": sorted(identifier(entry) for entry in entries)}
        if name == "playlists-of-account":
            state[name]["names"] = sorted(title_of(entry) for entry in entries)
    folders = (recorder.call("GET v2 my-collection/playlists/folders", FOLDER_LIST, FOLDER_QUERY).json or {}).get("items", [])
    state["folders"] = {"entries": sorted("%s %s" % (entry.get("itemType"), entry.get("name") or title_of(entry.get("data") or {})) for entry in folders if isinstance(entry, dict))}
    return state


def describe(state):
    return ", ".join("%s %s" % (name, state[name]["total"]) for name in ("saved-tracks", "saved-albums", "followed-artists", "playlists-of-account")) + \
        ", folder entries %d" % len(state["folders"]["entries"])


class Undo:
    """What the run made, to take back in the opposite order."""

    def __init__(self):
        self.steps = []

    def add(self, text, run):
        step = {"text": text, "run": run, "done": False}
        self.steps.append(step)
        return step

    @staticmethod
    def perform(step):
        step["run"]()
        step["done"] = True

    def take_back(self):
        """Returns what could not be taken back."""
        left = []
        for step in reversed(self.steps):
            if step["done"]:
                continue
            try:
                self.perform(step)
            except (StepFailed, Stop, Refused) as problem:
                left.append("%s (%s)" % (step["text"], problem))
        return left


def folder_identifier(entry):
    return str(((entry.get("data") or {}).get("id")) or str(entry.get("trn", "")).rsplit(":", 1)[-1] or "")


def need_etag(exchange):
    if not exchange.etag:
        raise StepFailed("The answer for a playlist of the account has no ETag, and the app edits a playlist only with one.")
    return exchange.etag


def check_item(recorder, index, track):
    """The app looks at the item before it changes it, so that a playlist that changed elsewhere is not edited by mistake."""
    answer = recorder.call("GET v1 playlists/{}/items", "playlists/{playlist}/items", {"limit": "1", "offset": str(index)}, thing=None)
    items = (answer.json or {}).get("items") or []
    if len(items) != 1 or identifier(items[0]) != track:
        raise StepFailed("The playlist does not hold the track that the step expected at its place.")


def sweep(recorder, run, log):
    """Takes back what a step made when the run does not know its identifier, such as a playlist whose answer was not read. The name of the run finds it."""
    _, key, path, params, size, _ = LISTS[3]
    for entry in read_all(recorder, key, path, params, size)[0]:
        playlist = entry.get("playlist") or entry
        if run in str(playlist.get("title")) and str((playlist.get("creator") or {}).get("id")) == recorder.values["user"] and playlist.get("uuid"):
            thing = ("playlist", str(playlist["uuid"]))
            recorder.claim(thing)
            recorder.values["playlist"] = thing[1]
            recorder.call("DELETE v1 playlists/{}", "playlists/{playlist}", thing=thing, tolerate=(404,))
            log("Swept a playlist of this run.")
    for entry in (recorder.call("GET v2 my-collection/playlists/folders", FOLDER_LIST, FOLDER_QUERY).json or {}).get("items", []):
        if isinstance(entry, dict) and entry.get("itemType") == "FOLDER" and run in str(entry.get("name")) and folder_identifier(entry):
            thing = ("folder", folder_identifier(entry))
            recorder.claim(thing)
            recorder.values["folder"] = thing[1]
            recorder.call("PUT v2 my-collection/playlists/folders/remove", FOLDER_LIST + "/remove", {"trns": "trn:folder:{folder}"}, thing=thing, tolerate=(404,))
            log("Swept a folder of this run.")


def make_changes(recorder, picks, undo, run):
    """The changes, each followed at once by what takes it back."""
    title = PREFIX + run
    created = recorder.call("POST v1 users/{}/playlists", "users/{user}/playlists", form={"title": title, "description": ""})
    uuid = (created.json or {}).get("uuid")
    if not isinstance(uuid, str) or not uuid:
        raise StepFailed("The answer for the new playlist holds no identifier, so the playlist cannot be taken back by this run.")
    thing = ("playlist", uuid)
    recorder.claim(thing)
    recorder.values["playlist"] = uuid
    recorder.sanitizer.hide(uuid)
    deleting = undo.add("the playlist " + title, lambda: recorder.call("DELETE v1 playlists/{}", "playlists/{playlist}", thing=thing, tolerate=(404,)))
    recorder.record("playlist-create", created)

    for number, track in enumerate(PLAYLIST_TRACKS):
        info = recorder.call("GET v1 playlists/{}", "playlists/{playlist}", name="playlist-own-info" if number == 0 else None)
        recorder.call("POST v1 playlists/{}/items", "playlists/{playlist}/items", thing=thing, match=need_etag(info),
                      form={"trackIds": track, "toIndex": str(info.json.get("numberOfTracks", 0)), "onDupes": "SKIP", "onArtifactNotFound": "FAIL"},
                      name="playlist-add-track" if number == 0 else None)
    recorder.call("GET v1 playlists/{}/items", "playlists/{playlist}/items", {"limit": "100", "offset": "0"}, name="playlist-own-items", private=True)

    info = recorder.call("GET v1 playlists/{}", "playlists/{playlist}")
    check_item(recorder, 0, PLAYLIST_TRACKS[0])
    recorder.call("POST v1 playlists/{}/items/{}", "playlists/{playlist}/items/0", form={"toIndex": "1"}, match=need_etag(info), thing=thing, name="playlist-move-track")
    info = recorder.call("GET v1 playlists/{}", "playlists/{playlist}")
    check_item(recorder, 1, PLAYLIST_TRACKS[0])
    recorder.call("DELETE v1 playlists/{}/items/{}", "playlists/{playlist}/items/1", match=need_etag(info), thing=thing, name="playlist-remove-track")

    removals = []
    for kind, field, label in FAVORITES:
        item = picks[kind]
        favorite = ("favorite " + label, item)
        recorder.claim(favorite)
        removals.append((kind, label, item, favorite, undo.add(
            "the favourite " + label + " " + item,
            lambda kind=kind, item=item, favorite=favorite: recorder.call("DELETE v1 users/{}/favorites/%s/{}" % kind, "users/{user}/favorites/%s/%s" % (kind, item),
                                                                          thing=favorite, tolerate=(404,)))))
        recorder.call("POST v1 users/{}/favorites/" + kind, "users/{user}/favorites/" + kind, form={field: item}, thing=favorite, name="favorite-%s-add" % label)
    for name, key, path, params, _, probe in LISTS:
        recorder.call(key, path, params, name=name, private=True)
        recorder.call(key, path, probe, name=name + "-probe", private=True)

    folder_name = PREFIX + "folder-" + run
    folder = recorder.call("PUT v2 my-collection/playlists/folders/create-folder", FOLDER_LIST + "/create-folder", {"name": folder_name, "folderId": "root"})
    identifier_of_folder = folder_identifier(folder.json or {})
    if not identifier_of_folder:
        # The folder exists now, so it is looked for by its name, to take it back.
        listing = (recorder.call("GET v2 my-collection/playlists/folders", FOLDER_LIST, FOLDER_QUERY).json or {}).get("items", [])
        identifier_of_folder = next((folder_identifier(entry) for entry in listing if isinstance(entry, dict) and entry.get("name") == folder_name), None)
    if not identifier_of_folder:
        raise StepFailed("The answer for the new folder holds no identifier, so the folder cannot be taken back by this run.")
    place = ("folder", str(identifier_of_folder))
    recorder.claim(place)
    recorder.values["folder"] = str(identifier_of_folder)
    recorder.sanitizer.hide(identifier_of_folder)
    removing = undo.add("the folder " + str(identifier_of_folder)[:8], lambda: recorder.call(
        "PUT v2 my-collection/playlists/folders/remove", FOLDER_LIST + "/remove", {"trns": "trn:folder:{folder}"}, thing=place, tolerate=(404,)))
    recorder.record("folder-create", folder)
    moving_back = undo.add("the playlist back to the top level", lambda: recorder.call(
        "PUT v2 my-collection/playlists/folders/move", FOLDER_LIST + "/move", {"folderId": "root", "trns": "trn:playlist:{playlist}"}, thing=thing, tolerate=(404,)))
    recorder.call("PUT v2 my-collection/playlists/folders/move", FOLDER_LIST + "/move", {"folderId": "{folder}", "trns": "trn:playlist:{playlist}"}, thing=place,
                  name="folder-move-in")
    recorder.call("GET v2 my-collection/playlists/folders", FOLDER_LIST, dict(FOLDER_QUERY, folderId="{folder}"), name="folders-inside", private=True)
    recorder.call("PUT v2 my-collection/playlists/folders/move", FOLDER_LIST + "/move", {"folderId": "root", "trns": "trn:playlist:{playlist}"}, thing=thing,
                  name="folder-move-out")
    moving_back["done"] = True
    recorder.call("PUT v2 my-collection/playlists/folders/rename", FOLDER_LIST + "/rename", {"trn": "trn:folder:{folder}", "name": PREFIX + "renamed-" + secrets.token_hex(3)},
                  thing=place, name="folder-rename")
    recorder.call("PUT v2 my-collection/playlists/folders/remove", FOLDER_LIST + "/remove", {"trns": "trn:folder:{folder}"}, thing=place, name="folder-remove")
    removing["done"] = True

    recorder.call("POST v1 playlists/{}", "playlists/{playlist}", form={"title": title + "-renamed"}, thing=thing, name="playlist-rename")
    for kind, label, item, favorite, step in removals:
        recorder.call("DELETE v1 users/{}/favorites/%s/{}" % kind, "users/{user}/favorites/%s/%s" % (kind, item), thing=favorite, name="favorite-%s-remove" % label)
        step["done"] = True
    recorder.call("DELETE v1 playlists/{}", "playlists/{playlist}", thing=thing, name="playlist-delete")
    deleting["done"] = True


def run_changes(recorder, picks, log, snapshot_file=None):
    """Returns the exit code."""
    recorder.changes_allowed = True
    before = snapshot(recorder)
    log("The account before: " + describe(before))
    taken = {"tracks": "saved-tracks", "albums": "saved-albums", "artists": "followed-artists", "playlists": "playlists-of-account"}
    for kind, _, label in FAVORITES:
        if picks[kind] in before[taken[kind]]["identifiers"]:
            raise StepFailed("The %s %s is a favourite already, so the run does not touch it. Name another with --%s." % (label, picks[kind], label))
    save_snapshot(snapshot_file, {"before": before})
    undo = Undo()
    problem = None
    run = secrets.token_hex(3)
    try:
        make_changes(recorder, picks, undo, run)
    except (StepFailed, Stop, Refused) as error:
        problem = error
        log("A step stopped: %s" % error)
    except Exception as error:  # a fault of this script must not leave what the run made in the account
        problem = error
        log("A step stopped with a fault of the script (%s)." % type(error).__name__)
    left = undo.take_back()
    if problem and not recorder.blocked:
        try:
            sweep(recorder, run, log)
        except (StepFailed, Stop, Refused) as error:
            left.append("what a step made without the run knowing it (%s)" % error)
    if left:
        log("NOT TAKEN BACK: " + "; ".join(left))
    if recorder.blocked:
        log("Stopped: " + recorder.blocked)
        return 3
    after = snapshot(recorder)
    log("The account after: " + describe(after))
    save_snapshot(snapshot_file, {"before": before, "after": after})
    same = before == after
    log("The account after is %s the account before." % ("the same as" if same else "NOT the same as"))
    if not same:
        for name in before:
            if before[name] != after[name]:
                log("Different: " + name)
        return 3
    if problem and not isinstance(problem, (StepFailed, Stop, Refused)):
        raise problem
    return 1 if problem else 0


def save_snapshot(path, state):
    if path:
        descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(descriptor, "w", encoding="utf-8") as handle:
            json.dump(state, handle, indent=1, ensure_ascii=False)


def main(argv=None, environment=None, endpoints=None, sleep=time.sleep, stdout=None):
    parser = argparse.ArgumentParser(description="Records answers of the TIDAL service as test fixtures.")
    parser.add_argument("command", choices=("reads", "changes", "clean"))
    parser.add_argument("--out", default=str(DEFAULT_OUT), help="the folder of the recorded answers")
    parser.add_argument("--budget", type=int, default=MAX_BUDGET, help="the most requests of this run, at most %d" % MAX_BUDGET)
    parser.add_argument("--pause", type=float, default=PAUSE, help="seconds before each request, at least %d" % MIN_PAUSE)
    parser.add_argument("--only", help="reads: record only these files, named with commas")
    parser.add_argument("--snapshot", help="changes: write what the account holds before and after to this file, which only this user can read")
    parser.add_argument("--track", default=service.TRACK_ID, help="changes: the track that is saved and removed")
    parser.add_argument("--album", default=service.ALBUM_ID, help="changes: the album that is saved and removed")
    parser.add_argument("--artist", default=service.ARTIST_ID, help="changes: the artist that is followed and unfollowed")
    parser.add_argument("--playlist", default=service.PLAYLIST_ID, help="changes: the playlist of someone else that is saved and removed")
    arguments = parser.parse_args(argv)
    stdout = sys.stdout if stdout is None else stdout

    def log(text):
        stdout.write(text + "\n")
        stdout.flush()

    if arguments.command == "clean":
        return clean(arguments.out, log)
    environment = os.environ if environment is None else environment
    endpoints = endpoints or service.Endpoints()
    try:
        path = service.session_path(environment)
        session = service.load_session(path)
    except service.SessionProblem as problem:
        log("No session: " + str(problem))
        return 2
    recorder = Recorder(endpoints, session, "", arguments.out, sleep, arguments.pause, arguments.budget, log)
    try:
        try:
            rotated = recorder.refresh()
        except service.NetworkProblem as problem:
            log("No answer from the token address: " + problem.reason)
            return 2
        if rotated and rotated != session["refreshToken"]:
            service.save_session(path, dict(session, refreshToken=rotated))
        if arguments.command == "reads":
            recorder.record_token("token-refresh")
            wanted = set(arguments.only.split(",")) if arguments.only else None
            state = {}
            failed = []
            for name, step in reading_steps(recorder, state):
                if wanted is None or name in wanted:
                    try:
                        step()
                    except StepFailed as problem:
                        # A step that reads changes nothing, so the others go on. A file that was not written is asked for again with --only.
                        log("The step %s failed: %s" % (name, problem))
                        failed.append(name)
            code = 1 if failed else 0
        else:
            picks = {"tracks": arguments.track, "albums": arguments.album, "artists": arguments.artist, "playlists": arguments.playlist}
            recorder.sanitizer.kept.update(picks.values())
            code = run_changes(recorder, picks, log, arguments.snapshot)
    except Stop as stop:
        log("Stopped: " + str(stop))
        code = 3
    except Refused as refused:
        log("Refused: " + str(refused))
        code = 2
    except StepFailed as failed:
        log("A step failed: " + str(failed))
        code = 1
    log("Requests sent: %d. Files written: %d." % (recorder.sent, len(recorder.names)))
    return code


if __name__ == "__main__":
    sys.exit(main())
