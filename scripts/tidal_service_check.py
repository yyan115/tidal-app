#!/usr/bin/env python3
"""Daily check of the TIDAL service, for OpenTune.

TIDAL changes its service without notice. An address can go away, a field can get another name, and the sign-in can change. This script sends the
reading requests that the app sends, in the same form, and checks that each answer has the status and the fields that the app reads. It needs no emulator
and no other file: it is one file with no packages beyond the Python 3.9 standard library, and it runs as a copy on any computer.

The script never changes the account. Every request goes through the function send_request, which refuses every method other than GET, with one exception:
the POST to the token address, for the refresh of the sign-in and for the exchange of the code at the first sign-in. The requests of the app that change
something are listed in NOT_CHECKED with the reason "changes the account". One request goes to GitHub and carries nothing of the account: the script on the
main branch of the project, which is compared with this copy.

Set up the daily run in one step, on Linux with systemd:

    python3 tidal_service_check.py setup --out ~/opentune-check

The command makes the session when there is none (see below), copies the script to ~/.local/share/opentune-check, writes a service and a timer of systemd for
the user, and enables the timer. The service runs the copy once a day with --require-subscription, and a run that was missed while the computer was off is
made up for. The timer works while the user is signed in to the computer. Run the command again with a newer script to bring the copy up to date. To move the
check, run it on the other computer, and switch the timer off on the old one: systemctl --user disable --now opentune-tidal-check.timer

A run that did not pass can start a command, such as a notice on the desktop or a message. Nothing is started unless "setup" is told so:

    python3 tidal_service_check.py setup --out ~/opentune-check --on-failure 'COMMAND'

COMMAND is a line for the shell. The variable OPENTUNE_TIDAL_RESULT names latest.txt, whose first line says in one sentence what is wrong. systemd starts the
command after every run whose exit code is not 0. That holds also for a run whose script could not start, and latest.txt is then the one of the run before it.
A later "setup" without --on-failure keeps the command, and --on-failure '' removes it.

Make the session once, with a person at a browser. No password passes through the script:

    python3 tidal_service_check.py login

The command prints the sign-in address that the app opens, with the same client and the same PKCE flow. Open it in a browser and sign in. At the end the
browser tries to open an address that starts with tidal://login/auth and fails. Copy that address from the address bar, paste it into the terminal and press
Enter. The script exchanges the code and stores the session. The session file holds the refresh token of the account and nothing else that is secret. It is
created with the mode 0600, and the script refuses to use a session file that other users can read.

The session file is named by the variable OPENTUNE_TIDAL_SESSION. The default is ~/.config/opentune-test/tidal-session.json.

Run the checks once:

    python3 tidal_service_check.py run --out ~/opentune-check

The script refreshes the token in the way of the app, runs the checks one after another with a short pause, and prints the result. With --out it also writes
latest.txt (the result of this run, with the outcome in its first line) and history.csv (one line for each run) into the folder. Without a paid subscription
TIDAL refuses playback or sends a preview of 30 seconds. The script then reports "no subscription: playback checks skipped" and the other checks still count.
The option --require-subscription makes that state a failure, for an account that is meant to have a subscription.

Exit codes of "run":
    0  every check passed (a skipped check is no failure)
    1  at least one check failed
    2  the checks could not run: no session, a session that others can read, or no network
    3  TIDAL refused the sign-in, and the session must be made again with "login"
    4  every check passed, but the result is "stale": this copy of the script is not the one on the main branch, which may ask for something else. When GitHub
       does not answer, the result says that the script was not compared, and the exit code stays the same.

No token, user id, email address or country code of the account appears in the output or in the files of --out. Only the session file holds them.

Example of a daily run with cron, for a computer without systemd, at 06:15:

    15 6 * * * /usr/bin/python3 $HOME/bin/tidal_service_check.py run --require-subscription --out $HOME/opentune-check || COMMAND

How the checks follow the app: the addresses, the parameters and the headers are those of TidalClient.kt, the fields are those that JsonCodec, PageCodec,
StreamManifest, LyricsParser and CreditsParser read, and the User-Agent is the one that the HTTP library of the app sends. A field that the app cannot
work without must be there with its type. A field that the app reads when it is there must have its type when it is there. The ids of the albums, artists,
tracks, playlists, mix and video below are public items of the catalogue that the project's recorded answers already use. When one of them is withdrawn
from the catalogue, the checks that use it fail with the status 404, and the id is to be replaced.
"""
from __future__ import annotations

import argparse
import base64
import csv
import datetime
import gzip
import hashlib
import hmac
import http.client
import io
import json
import os
import re
import secrets
import shutil
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ElementTree

# --- What the app sends

# The HTTP library of the app (OkHttp, version of gradle/libs.versions.toml) sends this User-Agent on every request, because the app sets none of its own.
APP_USER_AGENT = "okhttp/5.4.0"

# The client of the app. The app keeps the two values in four pieces of text, and these are the same pieces, so that a test can compare them.
CLIENT_ID_PIECES = ("TmtKRVUxSmtjRXM=", "NWFIRkZRbFJuVlE9PQ==")
CLIENT_SECRET_PIECES = ("ZUdWMVVHMVpOMjVpY0ZvNVNVbGlURUZqVVQ=", "a3pjMmhyWVRGV1RtaGxWVUZ4VGpaSlkzTjZhbFJIT0QwPQ==")

LOGIN_ADDRESS = "https://login.tidal.com/authorize"
API_BASE = "https://api.tidal.com/v1/"
API_BASE_V2 = "https://api.tidal.com/v2/"
AUTH_BASE = "https://auth.tidal.com/v1/oauth2/"
PKCE_REDIRECT = "tidal://login/auth"
SCOPE = "r_usr w_usr"
LOCALE = "en_US"

# Public items of the catalogue. They come from the recorded answers of the project (core/src/test/resources/fixtures/live).
ARTIST_ID = "10249"
ALBUM_ID = "112706876"
TRACK_ID = "112706877"
LYRICS_TRACK_IDS = ("156230", "112706877", "112706878", "112706881")
PLAYLIST_ID = "80027568-f5ed-4a6c-b32f-f64d8933e4c2"
MIX_ID = "000677013868a58ee74f90daf2dfd6"
VIDEO_ID = "544107832"
SEARCH_QUERY = "Norah Jones"

# The qualities that the app can ask for (AudioQuality in Models.kt). The lowest comes first. Every plan has it, so a refusal there means no subscription.
QUALITIES = ("LOW", "HIGH", "LOSSLESS", "HI_RES_LOSSLESS")
LOSSLESS_QUALITIES = ("LOSSLESS", "HI_RES_LOSSLESS", "HI_RES")
LOSSLESS_TAGS = ("LOSSLESS", "HIRES_LOSSLESS")

EXIT_PASS, EXIT_FAIL, EXIT_NOT_RUN, EXIT_REFUSED, EXIT_STALE = 0, 1, 2, 3, 4

NO_SUBSCRIPTION = "no subscription: playback checks skipped"
DEFAULT_SESSION = "~/.config/opentune-test/tidal-session.json"
SESSION_VARIABLE = "OPENTUNE_TIDAL_SESSION"

# The script on the main branch of the project. A copy that runs somewhere else is compared with it.
SOURCE = "https://raw.githubusercontent.com/yyan115/tidal-app/main/scripts/tidal_service_check.py"
SOURCE_USER_AGENT = "opentune-tidal-check"

MAX_JSON_BYTES = 16 * 1024 * 1024
AUDIO_BYTES = 8192

# The requests of TidalClient.kt that change the account, or that need a person. Each key is "METHOD VERSION path", with {} for an id, as the test of the
# coverage reads them from the Kotlin file. A request of the app that is in neither this list nor a check fails that test.
CHANGES_THE_ACCOUNT = "changes the account"
NOT_CHECKED = {
    "POST v1 users/{}/favorites/tracks": CHANGES_THE_ACCOUNT,
    "DELETE v1 users/{}/favorites/tracks/{}": CHANGES_THE_ACCOUNT,
    "POST v1 users/{}/favorites/albums": CHANGES_THE_ACCOUNT,
    "DELETE v1 users/{}/favorites/albums/{}": CHANGES_THE_ACCOUNT,
    "POST v1 users/{}/favorites/artists": CHANGES_THE_ACCOUNT,
    "DELETE v1 users/{}/favorites/artists/{}": CHANGES_THE_ACCOUNT,
    "POST v1 users/{}/favorites/playlists": CHANGES_THE_ACCOUNT,
    "DELETE v1 users/{}/favorites/playlists/{}": CHANGES_THE_ACCOUNT,
    "POST v1 users/{}/playlists": CHANGES_THE_ACCOUNT,
    "POST v1 playlists/{}": CHANGES_THE_ACCOUNT,
    "DELETE v1 playlists/{}": CHANGES_THE_ACCOUNT,
    "POST v1 playlists/{}/items": CHANGES_THE_ACCOUNT,
    "POST v1 playlists/{}/items/{}": CHANGES_THE_ACCOUNT,
    "DELETE v1 playlists/{}/items/{}": CHANGES_THE_ACCOUNT,
    "PUT v2 my-collection/playlists/folders/create-folder": CHANGES_THE_ACCOUNT,
    "PUT v2 my-collection/playlists/folders/rename": CHANGES_THE_ACCOUNT,
    "PUT v2 my-collection/playlists/folders/remove": CHANGES_THE_ACCOUNT,
    "PUT v2 my-collection/playlists/folders/move": CHANGES_THE_ACCOUNT,
    "GET login authorize": "opens in the browser of the person who signs in, and the login command only prints the address",
}

# The requests of the app that the run itself makes outside the list of checks.
COVERED_BY_RUN = {
    "POST auth token": "the token refresh, which is the first check of every run, and the exchange of the code in the login command",
}

# The requests of the app whose address is not written in TidalClient.kt but handed in by the caller. The checks that send them are named here.
CALLER_SUPPLIED = {
    "DYNAMIC pageJson": "the address of a page comes from the routes of the app and from the links in the answers of the service",
    "DYNAMIC moduleItems": "the address comes from the dataApiPath of a module in a page",
}


# --- Failures and the one function that sends

class CheckFailed(Exception):
    """A check found a difference. Each problem is a pair: what the app expects, and what came."""

    def __init__(self, expected, came, request=None):
        super().__init__(expected)
        self.problems = [(expected, came)]
        self.request = request


class SkipCheck(Exception):
    """A check did not run, for a reason that is no failure of the service."""


class RefusedRequest(Exception):
    """The script was about to send a request that could change the account, or a request to an address that it does not use."""


class NetworkProblem(Exception):
    """No answer came: the connection failed or the time ran out."""

    def __init__(self, reason):
        super().__init__(reason)
        self.reason = reason


class Endpoints:
    """The addresses of the service. A test puts the address of a stand-in server in their place."""

    def __init__(self, api=API_BASE, api_v2=API_BASE_V2, auth=AUTH_BASE, allow_plain_http=False, pause=0.5, timeout=30.0, source=SOURCE):
        self.api, self.api_v2, self.auth, self.source = api, api_v2, auth, source
        self.allow_plain_http = allow_plain_http
        self.pause = pause
        self.timeout = timeout

    @property
    def token_url(self):
        return self.auth + "token"


class Response:
    def __init__(self, status, headers, body):
        self.status, self.headers, self.body = status, headers, body


class _NoRedirects(urllib.request.HTTPRedirectHandler):
    """A redirect would carry the token to another address, so a redirect is an answer like any other."""

    def redirect_request(self, *arguments, **keywords):
        return None


def _network_reason(error):
    if isinstance(error, urllib.error.URLError) and not isinstance(error, urllib.error.HTTPError):
        error = error.reason if isinstance(error.reason, BaseException) else error
    if isinstance(error, (socket.timeout, TimeoutError)):
        return "no answer in time"
    if isinstance(error, ConnectionRefusedError):
        return "connection refused"
    if isinstance(error, socket.gaierror):
        return "the address of the service was not found"
    return "network error (" + type(error).__name__ + ")"


def send_request(endpoints, method, url, headers=None, form=None, max_bytes=MAX_JSON_BYTES):
    """The only function of this script that sends a request.

    It sends GET. It sends POST only to the token address of the service, for the refresh and for the exchange of the code. Any other method, and a POST
    to any other address, raises RefusedRequest before anything is sent. A GET that ends in a network error is sent once more. A POST is not.
    """
    method = str(method).upper()
    if method != "GET" and not (method == "POST" and url == endpoints.token_url and form is not None):
        raise RefusedRequest("This script sends no " + method + " request to " + urllib.parse.urlsplit(url).path)
    parts = urllib.parse.urlsplit(url)
    plain_allowed = endpoints.allow_plain_http and parts.hostname in ("127.0.0.1", "localhost", "::1")
    if parts.scheme != "https" and not plain_allowed:
        raise RefusedRequest("This script sends requests over https only")
    all_headers = {"User-Agent": APP_USER_AGENT}
    all_headers.update(headers or {})
    data = None
    if form is not None:
        data = urllib.parse.urlencode(form, quote_via=urllib.parse.quote).encode("ascii")
        all_headers["Content-Type"] = "application/x-www-form-urlencoded"
    handlers = [_NoRedirects()]
    if endpoints.allow_plain_http:
        handlers.append(urllib.request.ProxyHandler({}))
    opener = urllib.request.build_opener(*handlers)
    last_error = None
    for attempt in range(2 if method == "GET" else 1):
        try:
            request = urllib.request.Request(url, data=data, headers=all_headers, method=method)
            try:
                response = opener.open(request, timeout=endpoints.timeout)
            except urllib.error.HTTPError as error:
                response = error
            try:
                body = response.read(max_bytes + 1)
                lowered = {name.lower(): value for name, value in response.headers.items()}
                status = response.status if hasattr(response, "status") else response.code
            finally:
                response.close()
            if lowered.get("content-encoding", "").lower() == "gzip":
                body = gzip.GzipFile(fileobj=io.BytesIO(body)).read(max_bytes + 1)
            return Response(status, lowered, body[:max_bytes])
        except (urllib.error.URLError, OSError, http.client.HTTPException, EOFError) as error:
            last_error = error
    raise NetworkProblem(_network_reason(last_error))


# --- The client of the app, the sign-in and the session file

def _decode(value):
    return base64.b64decode(value).decode("utf-8")


def client_identity():
    """The client id and the client secret of the app, in the way that SecureSessionStore.identity() puts them together."""
    return (_decode(_decode(CLIENT_ID_PIECES[0]) + _decode(CLIENT_ID_PIECES[1])),
            _decode(_decode(CLIENT_SECRET_PIECES[0]) + _decode(CLIENT_SECRET_PIECES[1])))


def _b64url(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


class Pkce:
    def __init__(self, address, verifier, state, unique_key, expires_at):
        self.address, self.verifier, self.state, self.unique_key, self.expires_at = address, verifier, state, unique_key, expires_at


def begin_pkce(client_id, now=None):
    """The same sign-in address as TidalClient.beginPkce(): same client, same parameters in the same order, S256 challenge."""
    verifier = _b64url(secrets.token_bytes(32))
    state = _b64url(secrets.token_bytes(24))
    unique_key = _b64url(secrets.token_bytes(16))
    challenge = _b64url(hashlib.sha256(verifier.encode("ascii")).digest())
    query = [("response_type", "code"), ("redirect_uri", PKCE_REDIRECT), ("client_id", client_id), ("lang", "EN"), ("appMode", "android"),
             ("client_unique_key", unique_key), ("code_challenge", challenge), ("code_challenge_method", "S256"), ("restrict_signup", "true"),
             ("scope", SCOPE), ("state", state)]
    address = LOGIN_ADDRESS + "?" + urllib.parse.urlencode(query, quote_via=urllib.parse.quote)
    return Pkce(address, verifier, state, unique_key, (time.time() if now is None else now) + 15 * 60)


class SignInProblem(Exception):
    pass


def read_callback(address, pkce, now=None):
    """The code in the address that the browser was sent to, with the checks of SignInCallback and TidalClient.completePkce()."""
    if (time.time() if now is None else now) >= pkce.expires_at:
        raise SignInProblem("This sign-in expired. Start again.")
    parts = urllib.parse.urlsplit(address.strip())
    if parts.scheme != "tidal" or parts.netloc != "login" or parts.path != "/auth" or parts.fragment:
        raise SignInProblem("This is not a TIDAL sign-in callback. It must start with " + PKCE_REDIRECT + ".")
    query = urllib.parse.parse_qs(parts.query, keep_blank_values=True)
    returned_state = (query.get("state") or [""])[0]
    if len(query.get("state") or []) != 1 or not hmac.compare_digest(pkce.state.encode(), returned_state.encode()):
        raise SignInProblem("This response belongs to a different sign-in. Start again.")
    if "error" in query:
        raise SignInProblem("Sign-in was cancelled or declined on TIDAL. Start a new sign-in.")
    codes = query.get("code") or []
    if len(codes) != 1 or not codes[0].strip():
        raise SignInProblem("TIDAL did not return an authorization code.")
    return codes[0]


class SessionProblem(Exception):
    pass


def session_path(environment):
    return os.path.expanduser(environment.get(SESSION_VARIABLE) or DEFAULT_SESSION)


def load_session(path):
    """The stored session, or a SessionProblem. A file that other users can read is refused."""
    try:
        status = os.stat(path)
    except FileNotFoundError:
        raise SessionProblem("There is no session file. Make one with the login command.")
    except OSError as error:
        raise SessionProblem("The session file cannot be read (" + type(error).__name__ + ").")
    if hasattr(os, "getuid"):
        if status.st_uid != os.getuid():
            raise SessionProblem("The session file belongs to another user. Make a new one with the login command.")
        if status.st_mode & 0o077:
            raise SessionProblem("The session file can be read by other users. Run chmod 600 on it, or make a new one with the login command.")
    try:
        with open(path, "r", encoding="utf-8") as handle:
            data = json.load(handle)
        stored = data["refreshToken"]
        if not isinstance(stored, str) or not stored.strip() or not str(data.get("userId", "")).strip():
            raise ValueError
        return {"refreshToken": stored, "userId": str(data["userId"]), "country": str(data.get("country") or "US")}
    except (OSError, ValueError, KeyError, TypeError):
        raise SessionProblem("The session file is damaged. Make a new one with the login command.")


def save_session(path, session):
    """Writes the session with the mode 0600, through a new file, so that the old one is never half written."""
    folder = os.path.dirname(os.path.abspath(path))
    os.makedirs(folder, mode=0o700, exist_ok=True)
    temporary = path + ".new-" + secrets.token_hex(4)
    descriptor = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    try:
        with os.fdopen(descriptor, "w", encoding="utf-8") as handle:
            json.dump({"refreshToken": session["refreshToken"], "userId": session["userId"], "country": session["country"],
                       "savedAt": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")}, handle)
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(temporary, path)
    except BaseException:
        if os.path.exists(temporary):
            os.unlink(temporary)
        raise
    if hasattr(os, "chmod"):
        os.chmod(path, 0o600)


class TokenRefused(Exception):
    """TIDAL refused the sign-in. [code] is the error name of the answer, such as invalid_grant, which names no secret."""

    def __init__(self, status, code):
        super().__init__(code)
        self.status, self.code = status, code


class TokenProblem(Exception):
    """The token address answered in a way that is neither a token nor a refusal, such as a server error."""

    def __init__(self, status, text):
        super().__init__(text)
        self.status, self.text = status, text


def _token_request(endpoints, form):
    response = send_request(endpoints, "POST", endpoints.token_url, form=form)
    try:
        data = json.loads(response.body.decode("utf-8"))
        if not isinstance(data, dict):
            raise ValueError
    except ValueError:
        raise TokenProblem(response.status, "an answer that is no JSON object")
    if not 200 <= response.status < 300:
        if response.status == 429 or response.status >= 500:
            raise TokenProblem(response.status, "status " + str(response.status))
        code = data.get("error")
        raise TokenRefused(response.status, code if isinstance(code, str) and re.fullmatch(r"[A-Za-z0-9_.-]{1,64}", code) else "unknown")
    token = data.get("access_token")
    if not isinstance(token, str) or not token or any(not "!" <= sign <= "~" for sign in token):
        raise TokenProblem(response.status, "an access token that is missing or unreadable")
    refresh = data.get("refresh_token")
    return token, refresh if isinstance(refresh, str) and refresh.strip() else None


def refresh_access_token(endpoints, session):
    """The refresh of the app (TidalClient.accessToken): the client with its secret and the refresh token. Returns the access token and a new refresh token or None."""
    client_id, client_secret = client_identity()
    return _token_request(endpoints, {"client_id": client_id, "client_secret": client_secret, "grant_type": "refresh_token",
                                      "refresh_token": session["refreshToken"]})


def _query_address(base, path, params, country):
    """The address of a request of the app: the query of the path, then countryCode, then the parameters, as TidalClient.request builds it."""
    path_part, _, query = path.partition("?")
    pieces = [query] if query else []
    if country is not None:
        pieces.append("countryCode=" + urllib.parse.quote(country, safe=""))
    pieces += [urllib.parse.quote(key, safe="") + "=" + urllib.parse.quote(str(value), safe="") for key, value in (params or {}).items()]
    return base + path_part + ("?" + "&".join(pieces) if pieces else "")


def login(endpoints, environment, stdin, stdout):
    """The login command. Returns the exit code."""
    client_id, _ = client_identity()
    pkce = begin_pkce(client_id)
    path = session_path(environment)
    print("Open this address in a browser and sign in to TIDAL:\n", file=stdout)
    print(pkce.address + "\n", file=stdout)
    print("At the end the browser tries to open an address that starts with " + PKCE_REDIRECT + " and fails.", file=stdout)
    print("Copy that address from the address bar, paste it here and press Enter. It is valid for 15 minutes.", file=stdout)
    stdout.flush()
    pasted = stdin.readline()
    try:
        code = read_callback(pasted, pkce)
    except SignInProblem as problem:
        print(str(problem), file=stdout)
        return EXIT_FAIL
    try:
        token, refresh = _token_request(endpoints, {"code": code, "client_id": client_id, "grant_type": "authorization_code", "redirect_uri": PKCE_REDIRECT,
                                                    "scope": SCOPE, "code_verifier": pkce.verifier, "client_unique_key": pkce.unique_key})
        if refresh is None:
            raise TokenProblem(200, "an answer without a refresh token")
        profile = send_request(endpoints, "GET", endpoints.api + "sessions", {"Authorization": "Bearer " + token})
    except TokenRefused as refused:
        print("TIDAL refused the sign-in (" + refused.code + "). Start a new sign-in.", file=stdout)
        return EXIT_REFUSED
    except TokenProblem as problem:
        print("TIDAL could not finish the sign-in: " + problem.text + ".", file=stdout)
        return EXIT_NOT_RUN
    except NetworkProblem as problem:
        print("The sign-in could not finish: " + problem.reason + ".", file=stdout)
        return EXIT_NOT_RUN
    try:
        account = json.loads(profile.body.decode("utf-8"))
        if profile.status != 200 or not isinstance(account, dict) or account.get("userId") in (None, ""):
            raise ValueError
    except ValueError:
        print("TIDAL returned an unreadable account response (status " + str(profile.status) + ").", file=stdout)
        return EXIT_NOT_RUN
    country = account.get("countryCode")
    save_session(path, {"refreshToken": refresh, "userId": str(account["userId"]), "country": country if isinstance(country, str) and country else "US"})
    print("The session is stored in " + path + " (mode 0600). Run the checks with the run command.", file=stdout)
    return EXIT_PASS


# --- Reading the answers

_TYPES = {
    "str": (lambda value: isinstance(value, str), "string"),
    "int": (lambda value: isinstance(value, int) and not isinstance(value, bool), "integer"),
    "num": (lambda value: isinstance(value, (int, float)) and not isinstance(value, bool), "number"),
    "bool": (lambda value: isinstance(value, bool), "true or false"),
    "list": (lambda value: isinstance(value, list), "list"),
    "obj": (lambda value: isinstance(value, dict), "object"),
    "id": (lambda value: (isinstance(value, int) and not isinstance(value, bool)) or (isinstance(value, str) and value != ""), "integer or string"),
}


def _kind(value):
    if value is None:
        return "null"
    if isinstance(value, bool):
        return "true or false"
    if isinstance(value, int):
        return "integer"
    if isinstance(value, float):
        return "number"
    return {str: "string", list: "list", dict: "object"}.get(type(value), type(value).__name__)


class Problems:
    """The differences that one answer holds. The same difference in many items counts once, with its number."""

    def __init__(self):
        self.found = {}

    def add(self, path, expected, came):
        key = (re.sub(r"\[\d+\]", "[]", path) + ": " + expected, came)
        self.found[key] = self.found.get(key, 0) + 1

    def raise_if_any(self, limit=8):
        if not self.found:
            return
        failure = CheckFailed("", "")
        failure.problems = []
        for (expected, came), count in list(self.found.items())[:limit]:
            failure.problems.append((expected, came + (" (" + str(count) + " times)" if count > 1 else "")))
        if len(self.found) > limit:
            failure.problems.append(("", str(len(self.found) - limit) + " more differences"))
        raise failure


def fields(value, path, spec, problems):
    """Checks the fields of an object. In [spec] a name with a type that ends in ! must be there and not null. Without ! it is checked when it is there.
    The answer is True when the value is an object that has every field that ends in ! with its type, so that the caller may read those fields."""
    if not isinstance(value, dict):
        problems.add(path, "an object", _kind(value))
        return False
    usable = True
    for name, rule in spec.items():
        required = rule.endswith("!")
        test, label = _TYPES[rule.rstrip("!")]
        if value.get(name) is None:
            if required:
                problems.add(path + "." + name, label, "missing" if name not in value else "null")
                usable = False
        elif not test(value[name]):
            problems.add(path + "." + name, label, _kind(value[name]))
            usable = usable and not required
    return usable


def string_list(value, path, problems):
    if isinstance(value, list):
        for index, entry in enumerate(value):
            if not isinstance(entry, str):
                problems.add(path + "[" + str(index) + "]", "string", _kind(entry))


def unwrap(entry):
    """JsonCodec.entries: an entry such as a saved track holds its item, and a plain item is its own item."""
    return entry["item"] if isinstance(entry, dict) and isinstance(entry.get("item"), dict) else entry


def artists_of(value, path, problems):
    artists = value.get("artists") if isinstance(value, dict) else None
    if not isinstance(artists, list) or not artists:
        problems.add(path + ".artists", "a list with at least one artist", "missing" if artists is None else _kind(artists) + (" without item" if artists == [] else ""))
        return
    for index, artist in enumerate(artists):
        fields(artist, path + ".artists[" + str(index) + "]", {"id": "id", "name": "str!"}, problems)


def validate_track(value, path, problems):
    """JsonCodec.track."""
    fields(value, path, {"id": "id!", "title": "str!", "duration": "int!", "version": "str", "explicit": "bool", "trackNumber": "int", "volumeNumber": "int",
                         "replayGain": "num", "peak": "num", "ai": "bool", "audioQuality": "str", "audioModes": "list", "mediaMetadata": "obj"}, problems)
    if not isinstance(value, dict):
        return
    artists_of(value, path, problems)
    fields(value.get("album"), path + ".album", {"id": "id!", "title": "str!", "cover": "str"}, problems)
    string_list(value.get("audioModes"), path + ".audioModes", problems)
    if isinstance(value.get("mediaMetadata"), dict):
        fields(value["mediaMetadata"], path + ".mediaMetadata", {"tags": "list"}, problems)
        string_list(value["mediaMetadata"].get("tags"), path + ".mediaMetadata.tags", problems)


def validate_album(value, path, problems):
    fields(value, path, {"id": "id!", "title": "str!", "cover": "str", "releaseDate": "str", "explicit": "bool", "ai": "bool", "numberOfTracks": "int",
                         "duration": "int", "copyright": "str", "version": "str", "audioQuality": "str", "audioModes": "list", "mediaMetadata": "obj"}, problems)
    if isinstance(value, dict):
        artists_of(value, path, problems)
        if isinstance(value.get("mediaMetadata"), dict):
            string_list(value["mediaMetadata"].get("tags"), path + ".mediaMetadata.tags", problems)


def validate_artist(value, path, problems):
    fields(value, path, {"id": "id!", "name": "str!", "picture": "str", "selectedAlbumCoverFallback": "str", "mixes": "obj"}, problems)
    if isinstance(value, dict) and isinstance(value.get("mixes"), dict):
        fields(value["mixes"], path + ".mixes", {"ARTIST_MIX": "str"}, problems)


def validate_playlist(value, path, problems):
    if not isinstance(value, dict):
        problems.add(path, "an object", _kind(value))
        return
    fields(value, path, {"uuid" if "uuid" in value or "id" not in value else "id": "str!", "title": "str!", "description": "str", "numberOfTracks": "int",
                         "duration": "int", "lastUpdated": "str", "squareImage": "str", "image": "str", "creator": "obj"}, problems)
    if isinstance(value.get("creator"), dict):
        fields(value["creator"], path + ".creator", {"id": "id"}, problems)


def validate_mix(value, path, problems):
    fields(value, path, {"id": "id!", "title": "str!", "subTitle": "str", "shortSubtitle": "str", "mixType": "str", "images": "obj"}, problems)
    if isinstance(value, dict) and isinstance(value.get("images"), dict):
        for size, image in value["images"].items():
            fields(image, path + ".images." + size, {"url": "str!"}, problems)


def validate_video(value, path, problems):
    fields(value, path, {"id": "id!", "title": "str!", "duration": "int", "imageId": "str", "artists": "list"}, problems)
    if isinstance(value, dict) and isinstance(value.get("artists"), list):
        for index, artist in enumerate(value["artists"]):
            fields(artist, path + ".artists[" + str(index) + "]", {"name": "str!"}, problems)


RELEASES = {"ALBUM": validate_album, "ARTIST": validate_artist, "PLAYLIST": validate_playlist, "MIX": validate_mix, "VIDEO": validate_video}


def items_of(root, path, problems, required=True):
    """The list in the field items of a paged answer, with its total. The total is read by the app, which tells the end of a list by it."""
    if not isinstance(root, dict):
        problems.add(path, "an object", _kind(root))
        return []
    fields(root, path, {"totalNumberOfItems": "int", "limit": "int", "offset": "int"}, problems)
    items = root.get("items")
    if not isinstance(items, list):
        problems.add(path + ".items", "list", "missing" if items is None else _kind(items))
        return []
    return items


def readable_track(item):
    """PageCodec.tracks keeps an item that has an id, a title, and a duration or artists. The app leaves out the others."""
    return isinstance(item, dict) and "id" in item and "title" in item and ("duration" in item or "artists" in item)


# The modules of a page that the app shows, with the kind of release that their items hold (PageCodec.module).
CAROUSELS = {"ALBUM_LIST": "ALBUM", "PLAYLIST_LIST": "PLAYLIST", "MIX_LIST": "MIX", "ARTIST_LIST": "ARTIST", "VIDEO_LIST": "VIDEO", "MIXED_TYPES_LIST": "MIXED"}
TRACK_MODULES = ("TRACK_LIST", "ALBUM_ITEMS")
LINK_MODULES = ("PAGE_LINKS_CLOUD", "PAGE_LINKS")
HANDLED_MODULES = tuple(CAROUSELS) + TRACK_MODULES + LINK_MODULES + ("ARTIST_HEADER", "ALBUM_HEADER", "MIX_HEADER", "TEXT_BLOCK")


def validate_page(root, problems, needs=(), minimum=0):
    """PageCodec.parse. [needs] names the modules that this page must have, and [minimum] the least number of modules that the app can show."""
    if not fields(root, "page", {"id": "str", "title": "str", "rows": "list!"}, problems):
        return []
    modules = []
    for row_index, row in enumerate(root.get("rows") or []):
        row_path = "page.rows[" + str(row_index) + "]"
        if not fields(row, row_path, {"modules": "list!"}, problems):
            continue
        for module in row.get("modules") or []:
            if fields(module, row_path + ".modules[]", {"type": "str!", "id": "str", "title": "str"}, problems):
                modules.append(module)
    shown = 0
    for module in modules:
        kind = module.get("type")
        path = "module " + str(kind)
        if kind in CAROUSELS or kind in TRACK_MODULES or kind in LINK_MODULES:
            paged = module.get("pagedList")
            if not isinstance(paged, dict):
                problems.add(path + ".pagedList", "object", "missing" if paged is None else _kind(paged))
                continue
            fields(paged, path + ".pagedList", {"dataApiPath": "str", "totalNumberOfItems": "int", "limit": "int", "offset": "int"}, problems)
            items = paged.get("items")
            if not isinstance(items, list):
                problems.add(path + ".pagedList.items", "list", "missing" if items is None else _kind(items))
                continue
            shown += 1 if items else 0
            fields(module.get("showMore") if isinstance(module.get("showMore"), dict) else {}, path + ".showMore", {"apiPath": "str"}, problems)
            if kind in CAROUSELS:
                for element in items:
                    body = element.get("item") if isinstance(element, dict) and "item" in element and "type" in element else element
                    release_kind = CAROUSELS[kind]
                    if release_kind == "MIXED":
                        release_kind = {"PLAYLIST": "PLAYLIST", "ALBUM": "ALBUM", "ARTIST": "ARTIST", "MIX": "MIX", "VIDEO": "VIDEO"}.get(
                            element.get("type") if isinstance(element, dict) else None)
                        if release_kind is None:
                            continue
                    RELEASES[release_kind](body, path + ".item", problems)
            elif kind in TRACK_MODULES:
                tracks = [unwrap(element) for element in items if readable_track(unwrap(element))]
                if items and not tracks:
                    problems.add(path + ".pagedList.items", "items with an id, a title and a duration or artists", "no item that the app can read")
                for track in tracks:
                    validate_track(track, path + ".track", problems)
            else:
                for element in items:
                    fields(element, path + ".link", {"apiPath": "str!", "title": "str!"}, problems)
        elif kind == "ARTIST_HEADER":
            shown += 1
            if fields(module, path, {"artist": "obj!", "bio": "obj", "artistMix": "obj", "mixes": "obj"}, problems):
                validate_artist(module["artist"], path + ".artist", problems)
                if isinstance(module.get("bio"), dict):
                    fields(module["bio"], path + ".bio", {"text": "str", "source": "str"}, problems)
        elif kind == "ALBUM_HEADER":
            shown += 1
            if fields(module, path, {"album": "obj!", "review": "obj"}, problems):
                validate_album(module["album"], path + ".album", problems)
                if isinstance(module.get("review"), dict):
                    fields(module["review"], path + ".review", {"text": "str", "source": "str"}, problems)
        elif kind == "MIX_HEADER":
            shown += 1
            if fields(module, path, {"mix": "obj!"}, problems):
                validate_mix(module["mix"], path + ".mix", problems)
        elif kind == "TEXT_BLOCK":
            fields(module, path, {"text": "str"}, problems)
            shown += 1 if module.get("text") else 0
    present = {module.get("type") for module in modules}
    for needed in needs:
        if needed not in present:
            problems.add("page", "a module of the type " + needed, "no such module (the types that came: " + ", ".join(sorted(str(kind) for kind in present)) + ")")
    if shown < minimum:
        problems.add("page", "at least " + str(minimum) + " module that the app can show", str(shown))
    return modules


# --- The stream of a track or a video

class Stream:
    def __init__(self, kind, address, codec, mime):
        self.kind, self.address, self.codec, self.mime = kind, address, codec, mime


def require_https(address, endpoints):
    parts = urllib.parse.urlsplit(address)
    plain_allowed = endpoints.allow_plain_http and parts.scheme == "http" and parts.hostname in ("127.0.0.1", "localhost")
    if (parts.scheme != "https" and not plain_allowed) or not parts.hostname or parts.username is not None:
        raise CheckFailed("an https audio address without a user name", "an address with another scheme, or without a host")


def _local_name(tag):
    return tag.rsplit("}", 1)[-1]


def read_manifest(answer, endpoints, video=False):
    """StreamManifest.parse and parseVideo: the manifest of an answer, as the app reads it. Raises CheckFailed for everything that the app refuses."""
    if not isinstance(answer, dict):
        raise CheckFailed("an object", _kind(answer))
    presentation = answer.get("assetPresentation", "FULL")
    if presentation == "PREVIEW":
        raise SkipCheck(NO_SUBSCRIPTION)
    if presentation != "FULL":
        raise CheckFailed("assetPresentation FULL", "assetPresentation " + str(presentation)[:40])
    manifest = answer.get("manifest")
    if not isinstance(manifest, str):
        raise CheckFailed("manifest: string", "missing" if manifest is None else _kind(manifest))
    try:
        text = base64.b64decode(manifest, validate=True).decode("utf-8")
    except (ValueError, UnicodeDecodeError):
        raise CheckFailed("a manifest in base64", "a manifest that is not valid base64 text")
    mime = answer.get("manifestMimeType")
    if video:
        mime = "application/vnd.tidal.bts"
    if not isinstance(mime, str):
        raise CheckFailed("manifestMimeType: string", "missing" if mime is None else _kind(mime))
    problems = Problems()
    fields(answer, "answer", {"audioQuality": "str", "bitDepth": "int", "sampleRate": "int", "trackReplayGain": "num", "trackPeakAmplitude": "num",
                              "albumReplayGain": "num", "albumPeakAmplitude": "num"}, problems)
    problems.raise_if_any()
    if mime == "application/vnd.tidal.bts":
        try:
            data = json.loads(text)
            if not isinstance(data, dict):
                raise ValueError
        except ValueError:
            raise CheckFailed("a manifest that is a JSON object", "a manifest that is not JSON")
        if data.get("encryptionType", "NONE") != "NONE" or (isinstance(data.get("keyId"), str) and data["keyId"].strip()):
            raise CheckFailed("a stream without encryption", "an encrypted stream (the app cannot play it)")
        urls = data.get("urls")
        address = urls[0] if isinstance(urls, list) and urls and isinstance(urls[0], str) and urls[0].strip() else None
        if address is None:
            raise CheckFailed("urls: a list with an audio address", "no audio address")
        require_https(address, endpoints)
        codec = data.get("codecs", "unknown")
        return Stream("hls" if video else "bts", address, codec if isinstance(codec, str) else "unknown", data.get("mimeType") if isinstance(data.get("mimeType"), str) else "audio/mp4")
    if mime == "application/dash+xml":
        if len(text) > 2_000_000 or "<!doctype" in text.lower() or "<!entity" in text.lower():
            raise CheckFailed("a manifest without XML declarations", "a manifest with a declaration or of an unusual size")
        try:
            root = ElementTree.fromstring(text)
        except ElementTree.ParseError:
            raise CheckFailed("a manifest that is XML", "a manifest that is not valid XML")
        elements = list(root.iter())
        if any(_local_name(element.tag) == "ContentProtection" for element in elements):
            raise CheckFailed("a stream without content protection", "a protected stream (the app cannot play it)")
        representation = next((element for element in elements if _local_name(element.tag) == "Representation"), None)
        adaptation = next((element for element in elements if _local_name(element.tag) == "AdaptationSet"), None)
        codec = (representation.get("codecs") if representation is not None else None) or (adaptation.get("codecs") if adaptation is not None else None) or "unknown"
        base = next((element.text.strip() for element in elements if _local_name(element.tag) == "BaseURL" and element.text and element.text.strip()), "")
        template = next((element for element in elements if _local_name(element.tag) == "SegmentTemplate" and element.get("initialization")), None)
        address = None
        if template is not None:
            address = urllib.parse.urljoin(base, template.get("initialization").replace("$RepresentationID$", (representation.get("id") if representation is not None else "") or ""))
        elif base:
            address = base
        if not address:
            raise CheckFailed("an audio address in the manifest (SegmentTemplate or BaseURL)", "no audio address")
        require_https(address, endpoints)
        return Stream("dash", address, codec, "application/dash+xml")
    raise CheckFailed("manifestMimeType application/vnd.tidal.bts or application/dash+xml", "manifestMimeType " + str(mime)[:60])


def audio_magic(body):
    """Whether the first bytes of a file start a container that the player reads: FLAC, MP4, MP3 with a tag, or MPEG frames."""
    return (body[:4] == b"fLaC" or body[4:8] in (b"ftyp", b"styp", b"moov", b"free") or body[:3] == b"ID3"
            or (len(body) > 1 and body[0] == 0xFF and body[1] & 0xE0 == 0xE0))


# --- The run

class Answer:
    def __init__(self, status, headers, data):
        self.status, self.headers, self.json = status, headers, data


class Context:
    """What the checks share: the account, the token, the pause, the answers that a later check reads, and the state of the subscription."""

    def __init__(self, endpoints, session, access_token, sleep=time.sleep, require_subscription=False):
        self.endpoints, self.session, self.access_token, self.sleep = endpoints, session, access_token, sleep
        self.require_subscription = require_subscription
        self.shared = {}
        self.no_subscription = False
        self.sent = 0
        self.detail = None
        self.last_request = None
        self.network_failures = 0
        self.answered = False

    def _pause(self):
        if self.sent and self.endpoints.pause:
            self.sleep(self.endpoints.pause)
        self.sent += 1

    def _send(self, label, url, headers, max_bytes=MAX_JSON_BYTES):
        self._pause()
        self.last_request = "GET " + label
        try:
            response = send_request(self.endpoints, "GET", url, headers, max_bytes=max_bytes)
        except NetworkProblem as problem:
            self.network_failures += 1
            failure = CheckFailed("an answer", problem.reason, self.last_request)
            failure.network = True
            raise failure
        self.network_failures = 0
        self.answered = True
        return response

    def get(self, path, params=None, version="v1", expect=(200,), country=True, accept=True, label=None):
        """A request of the app to the service. [path] may name the account as {user}, which is never written in the result."""
        base = self.endpoints.api_v2 if version == "v2" else self.endpoints.api
        real = path.replace("{user}", urllib.parse.quote(self.session["userId"], safe=""))
        text = label or path
        if params:
            text += " " + "&".join(key + "=" + str(value) for key, value in params.items() if key not in ("locale", "deviceType"))
        headers = {"Authorization": "Bearer " + self.access_token}
        if accept:
            headers["Accept"] = "application/json"
        headers["Accept-Encoding"] = "gzip"
        response = self._send(text.strip(), _query_address(base, real, params, self.session["country"] if country else None), headers)
        if response.status == 429:
            raise RateLimited()
        data = None
        if response.body.strip():
            try:
                data = json.loads(response.body.decode("utf-8"))
            except ValueError:
                data = None
        if response.status not in expect:
            came = "status " + str(response.status)
            if isinstance(data, dict) and isinstance(data.get("subStatus"), int):
                came += ", subStatus " + str(data["subStatus"])
            raise CheckFailed("status " + " or ".join(str(code) for code in expect), came, self.last_request)
        if data is None and response.body.strip() and 200 <= response.status < 300:
            raise CheckFailed("an answer in JSON", "an answer that is not JSON", self.last_request)
        if isinstance(data, list):
            data = {"items": data}
        return Answer(response.status, response.headers, data if data is not None else {})

    def get_bytes(self, address, label, extra=None):
        """A request of the player: the address that the service gave, without the token, for the first bytes."""
        headers = {"Accept-Encoding": "identity", "Range": "bytes=0-" + str(AUDIO_BYTES - 1)}
        headers.update(extra or {})
        response = self._send(label, address, headers, max_bytes=AUDIO_BYTES)
        return response


class RateLimited(Exception):
    """TIDAL answered 429. The run stops, so that the service is not asked more."""


class Check:
    def __init__(self, name, covers, function):
        self.name, self.covers, self.function = name, tuple(covers), function


CHECKS = []


def covered_keys():
    """Every request of the app that a check of this script sends, or that the run or a stated reason covers."""
    return {key for entry in CHECKS for key in entry.covers} | set(COVERED_BY_RUN)


def check(name, *covers):
    def register(function):
        CHECKS.append(Check(name, covers, function))
        return function
    return register


def finish(problems, context):
    try:
        problems.raise_if_any()
    except CheckFailed as failure:
        failure.request = context.last_request
        raise


# The token refresh is the first check of every run and is made by run_checks, because the others need its answer.
TOKEN_REFRESH = "token refresh"


@check("account session", "GET v1 sessions")
def check_session(context):
    answer = context.get("sessions", country=False, accept=False)
    problems = Problems()
    fields(answer.json, "answer", {"userId": "id!", "countryCode": "str"}, problems)
    finish(problems, context)


@check("search", "GET v1 search")
def check_search(context):
    answer = context.get("search", {"query": SEARCH_QUERY, "types": "TRACKS,ALBUMS,ARTISTS,PLAYLISTS,VIDEOS", "limit": "50"})
    problems = Problems()
    for key, validator, needed in (("tracks", validate_track, True), ("albums", validate_album, True), ("artists", validate_artist, True),
                                   ("playlists", validate_playlist, False), ("videos", validate_video, False)):
        section = answer.json.get(key)
        if not isinstance(section, dict):
            problems.add("answer." + key, "object", "missing" if section is None else _kind(section))
            continue
        items = items_of(section, "answer." + key, problems)
        if needed and not items:
            problems.add("answer." + key + ".items", "at least one item", "none")
        for item in items:
            validator(unwrap(item), "answer." + key + ".items[]", problems)
    top = answer.json.get("topHit")
    if isinstance(top, dict):
        fields(top, "answer.topHit", {"type": "str!", "value": "obj!"}, problems)
    finish(problems, context)


def _page_check(name, path, params=None, needs=(), minimum=1, store=None):
    @check(name, "DYNAMIC pageJson")
    def run(context):
        query = {"locale": LOCALE, "deviceType": "PHONE"}
        query.update(params or {})
        answer = context.get(path, query)
        problems = Problems()
        modules = validate_page(answer.json, problems, needs, minimum)
        if store:
            context.shared[store] = modules
        finish(problems, context)
    return run


_page_check("home page", "pages/home", store="page:home")
_page_check("for you page", "pages/for_you", minimum=0)
_page_check("explore page", "pages/explore", store="page:explore")
_page_check("artist page", "pages/artist", {"artistId": ARTIST_ID}, ("ARTIST_HEADER", "TRACK_LIST"), store="page:artist")
_page_check("album page", "pages/album", {"albumId": ALBUM_ID}, ("ALBUM_HEADER", "ALBUM_ITEMS"), store="page:album")
_page_check("mix page", "pages/mix", {"mixId": MIX_ID}, ("MIX_HEADER", "TRACK_LIST"))
_page_check("my mixes page", "pages/my_collection_my_mixes", minimum=0)


def _module_with(context, page, kinds, key, check_name):
    modules = context.shared.get(page)
    if modules is None:
        raise SkipCheck("the page itself failed, see " + check_name)
    for module in modules:
        if module.get("type") in kinds:
            value = module.get(key) if key == "showMore" else (module.get("pagedList") or {}).get(key)
            value = value.get("apiPath") if isinstance(value, dict) else value
            if isinstance(value, str) and value:
                return value
    raise CheckFailed("a module of the type " + " or ".join(kinds) + " with " + key + " that the app can open", "no such module in the page")


def _module_items_check(name, kinds, validator):
    @check(name, "DYNAMIC moduleItems")
    def run(context):
        path = _module_with(context, "page:artist", kinds, "dataApiPath", "artist page")
        answer = context.get(path, {"locale": LOCALE, "deviceType": "PHONE", "offset": "0", "limit": "50"}, label="pages/data (dataApiPath of a module)")
        problems = Problems()
        items = items_of(answer.json, "answer", problems)
        if not items:
            problems.add("answer.items", "at least one item", "none")
        for item in items:
            validator(unwrap(item), "answer.items[]", problems)
        finish(problems, context)
    return run


_module_items_check("module items of tracks", ("TRACK_LIST",), validate_track)
_module_items_check("module items of albums", ("ALBUM_LIST",), validate_album)


@check("page behind show more", "DYNAMIC pageJson")
def check_show_more(context):
    path = _module_with(context, "page:artist", tuple(CAROUSELS) + TRACK_MODULES, "showMore", "artist page")
    answer = context.get(path, {"locale": LOCALE, "deviceType": "PHONE"}, label="pages/single-module-page (showMore of a module)")
    problems = Problems()
    validate_page(answer.json, problems, (), 1)
    finish(problems, context)


@check("page behind an explore link", "DYNAMIC pageJson")
def check_explore_link(context):
    modules = context.shared.get("page:explore")
    if modules is None:
        raise SkipCheck("the page itself failed, see explore page")
    for module in modules:
        if module.get("type") in LINK_MODULES:
            for link in (module.get("pagedList") or {}).get("items") or []:
                if isinstance(link, dict) and isinstance(link.get("apiPath"), str) and link["apiPath"]:
                    answer = context.get(link["apiPath"], {"locale": LOCALE, "deviceType": "PHONE"}, label="pages (apiPath of a link in the explore page)")
                    problems = Problems()
                    validate_page(answer.json, problems, (), 1)
                    finish(problems, context)
                    return
    raise CheckFailed("a module of the type PAGE_LINKS or PAGE_LINKS_CLOUD with a link", "no such link in the explore page")


def _release_check(name, covers, path, validator, extra=None, params=None):
    @check(name, covers)
    def run(context):
        answer = context.get(path, params)
        problems = Problems()
        validator(answer.json, "answer", problems)
        if extra:
            extra(answer, problems, context)
        finish(problems, context)
    return run


def _track_list_check(name, covers, path, params, validator=validate_track, minimum=1):
    @check(name, covers)
    def run(context):
        answer = context.get(path, params)
        problems = Problems()
        items = items_of(answer.json, "answer", problems)
        if len(items) < minimum:
            problems.add("answer.items", "at least " + str(minimum) + " item", str(len(items)))
        for item in items:
            validator(unwrap(item), "answer.items[]", problems)
        finish(problems, context)
    return run


_release_check("album", "GET v1 albums/{}", "albums/" + ALBUM_ID, validate_album)
_track_list_check("album tracks", "GET v1 albums/{}/tracks", "albums/" + ALBUM_ID + "/tracks", {"limit": "100", "offset": "0"})
_release_check("artist", "GET v1 artists/{}", "artists/" + ARTIST_ID, validate_artist)
_track_list_check("artist top tracks", "GET v1 artists/{}/toptracks", "artists/" + ARTIST_ID + "/toptracks", {"limit": "100"})
_track_list_check("artist radio", "GET v1 artists/{}/radio", "artists/" + ARTIST_ID + "/radio", {"limit": "100"})
_track_list_check("artist albums", "GET v1 artists/{}/albums", "artists/" + ARTIST_ID + "/albums", {"limit": "100", "offset": "0"}, validate_album)
_track_list_check("mix tracks", "GET v1 mixes/{}/items", "mixes/" + MIX_ID + "/items", {"limit": "100"})
_track_list_check("playlist items", "GET v1 playlists/{}/items", "playlists/" + PLAYLIST_ID + "/items", {"limit": "100", "offset": "0"})
_track_list_check("track radio", "GET v1 tracks/{}/radio", "tracks/" + TRACK_ID + "/radio", {"limit": "100"})
_release_check("playlist", "GET v1 playlists/{}", "playlists/" + PLAYLIST_ID, validate_playlist)
_release_check("video", "GET v1 videos/{}", "videos/" + VIDEO_ID, validate_video)


@check("track", "GET v1 tracks/{}")
def check_track(context):
    answer = context.get("tracks/" + TRACK_ID)
    context.shared["track"] = answer.json
    problems = Problems()
    validate_track(answer.json, "answer", problems)
    finish(problems, context)


def _credits_check(name, covers, path):
    @check(name, covers)
    def run(context):
        answer = context.get(path)
        problems = Problems()
        items = items_of(answer.json, "answer", problems)
        if not items:
            problems.add("answer.items", "at least one credit", "none")
        for entry in items:
            if fields(entry, "answer.items[]", {"type": "str!", "contributors": "list!"}, problems):
                for person in entry.get("contributors") or []:
                    fields(person, "answer.items[].contributors[]", {"name": "str!", "id": "id"}, problems)
        finish(problems, context)
    return run


_credits_check("album credits", "GET v1 albums/{}/credits", "albums/" + ALBUM_ID + "/credits")
_credits_check("track credits", "GET v1 tracks/{}/credits", "tracks/" + TRACK_ID + "/credits")

_LRC_LINE = re.compile(r"^\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]", re.MULTILINE)


@check("lyrics", "GET v1 tracks/{}/lyrics")
def check_lyrics(context):
    """The app takes 404 for a song without lyrics. At least one of the well-known tracks must have lyrics, or the address may be gone."""
    for track_id in LYRICS_TRACK_IDS:
        answer = context.get("tracks/" + track_id + "/lyrics", {"locale": LOCALE, "deviceType": "PHONE"}, expect=(200, 404))
        if answer.status == 404:
            continue
        problems = Problems()
        if fields(answer.json, "answer", {"subtitles": "str", "lyrics": "str", "lyricsProvider": "str", "isRightToLeft": "bool"}, problems):
            synced = bool(_LRC_LINE.search(answer.json.get("subtitles") or ""))
            if not synced and not (answer.json.get("lyrics") or "").strip():
                problems.add("answer", "synced lines (subtitles in LRC form) or plain lyrics", "neither")
        finish(problems, context)
        return
    raise CheckFailed("lyrics for at least one of " + str(len(LYRICS_TRACK_IDS)) + " well-known tracks", "status 404 for every one (no lyrics, or the address is gone)", context.last_request)


# The lists of the library of the account.

def _library_list(name, covers, path, params, validator):
    @check(name, covers)
    def run(context):
        answer = context.get(path, params)
        problems = Problems()
        items = items_of(answer.json, "answer", problems)
        if "totalNumberOfItems" not in answer.json:
            problems.add("answer.totalNumberOfItems", "integer", "missing")
        for entry in items:
            validator(entry, "answer.items[]", problems)
        if path.endswith("playlistsAndFavoritePlaylists"):
            context.shared["playlists"] = items
        finish(problems, context)
    return run


def _saved_track(entry, path, problems):
    if fields(entry, path, {"created": "str!", "item": "obj!"}, problems):
        validate_track(entry["item"], path + ".item", problems)


def _album_entry(entry, path, problems):
    validate_album(unwrap(entry), path + ".item", problems)


def _artist_entry(entry, path, problems):
    validate_artist(unwrap(entry), path + ".item", problems)


def _playlist_entry(entry, path, problems):
    validate_playlist(entry.get("playlist") if isinstance(entry, dict) and isinstance(entry.get("playlist"), dict) else entry, path + ".playlist", problems)


_library_list("saved tracks", "GET v1 users/{}/favorites/tracks", "users/{user}/favorites/tracks", {"limit": "100", "offset": "0", "order": "DATE", "orderDirection": "DESC"}, _saved_track)
_library_list("saved albums", "GET v1 users/{}/favorites/albums", "users/{user}/favorites/albums", {"limit": "100", "offset": "0"}, _album_entry)
_library_list("followed artists", "GET v1 users/{}/favorites/artists", "users/{user}/favorites/artists", {"limit": "100", "offset": "0"}, _artist_entry)
_library_list("playlists of the account", "GET v1 users/{}/playlistsAndFavoritePlaylists", "users/{user}/playlistsAndFavoritePlaylists", {"limit": "50", "offset": "0"}, _playlist_entry)


def _probe(name, covers, path, params, playlists=False):
    """LibraryFreshness: the probe asks for one item, and reads the total and the first item, and for playlists the time of the last change."""
    @check(name, covers)
    def run(context):
        answer = context.get(path, params)
        problems = Problems()
        if not isinstance(answer.json.get("totalNumberOfItems"), int) or isinstance(answer.json.get("totalNumberOfItems"), bool):
            problems.add("answer.totalNumberOfItems", "integer", "missing" if answer.json.get("totalNumberOfItems") is None else _kind(answer.json["totalNumberOfItems"]))
        items = items_of(answer.json, "answer", problems)
        if items:
            first = items[0].get("playlist") if playlists and isinstance(items[0], dict) and isinstance(items[0].get("playlist"), dict) else unwrap(items[0])
            if isinstance(first, dict):
                if not (isinstance(first.get("uuid"), str) and first["uuid"]) and not (isinstance(first.get("id"), (int, str)) and not isinstance(first.get("id"), bool)):
                    problems.add("answer.items[0]", "uuid or id", "neither")
                if playlists:
                    fields(first, "answer.items[0]", {"lastUpdated": "str!"}, problems)
            else:
                problems.add("answer.items[0]", "an object", _kind(first))
        finish(problems, context)
    return run


_probe("probe of saved tracks", "GET v1 users/{}/favorites/tracks", "users/{user}/favorites/tracks", {"limit": "1", "order": "DATE", "orderDirection": "DESC"})
_probe("probe of saved albums", "GET v1 users/{}/favorites/albums", "users/{user}/favorites/albums", {"limit": "1"})
_probe("probe of followed artists", "GET v1 users/{}/favorites/artists", "users/{user}/favorites/artists", {"limit": "1"})
_probe("probe of playlists", "GET v1 users/{}/playlistsAndFavoritePlaylists", "users/{user}/playlistsAndFavoritePlaylists", {"limit": "1"}, playlists=True)


@check("playlist folders", "GET v2 my-collection/playlists/folders")
def check_folders(context):
    answer = context.get("my-collection/playlists/folders", {"folderId": "root", "limit": "50", "order": "NAME", "orderDirection": "ASC", "includeOnly": ""}, version="v2")
    problems = Problems()
    if fields(answer.json, "answer", {"items": "list!", "cursor": "str"}, problems):
        for entry in answer.json["items"]:
            if fields(entry, "answer.items[]", {"itemType": "str!", "data": "obj!", "name": "str", "trn": "str"}, problems):
                if entry["itemType"] == "FOLDER":
                    if not (isinstance(entry["data"].get("id"), (int, str)) or isinstance(entry.get("trn"), str)):
                        problems.add("answer.items[]", "a folder with data.id or trn", "neither")
                    fields(entry["data"], "answer.items[].data", {"name": "str", "totalNumberOfItems": "int"}, problems)
                elif entry["itemType"] == "PLAYLIST":
                    validate_playlist(entry["data"], "answer.items[].data", problems)
    finish(problems, context)


@check("ETag of an own playlist", "GET v1 playlists/{}")
def check_etag(context):
    """Editing a playlist needs the ETag of its answer (TidalClient.etags). The check reads it for a playlist of the account, and writes nothing."""
    entries = context.shared.get("playlists")
    if entries is None:
        raise SkipCheck("the list of playlists failed, see playlists of the account")
    for entry in entries:
        playlist = entry.get("playlist") if isinstance(entry, dict) and isinstance(entry.get("playlist"), dict) else entry
        creator = playlist.get("creator") if isinstance(playlist, dict) else None
        if isinstance(creator, dict) and str(creator.get("id")) == context.session["userId"] and isinstance(playlist.get("uuid"), str):
            answer = context.get("playlists/" + playlist["uuid"], label="playlists/{own playlist}")
            if not answer.headers.get("etag"):
                raise CheckFailed("an ETag header in the answer for a playlist of the account", "no ETag header", context.last_request)
            return
    raise SkipCheck("the account has no playlist of its own")


# Playback.

def _playback_answer(context, path, params):
    if context.no_subscription:
        raise SkipCheck(NO_SUBSCRIPTION)
    answer = context.get(path, params, expect=(200, 403))
    if answer.status == 403:
        context.no_subscription = True
        raise SkipCheck(NO_SUBSCRIPTION)
    return answer


def _offers_lossless(track):
    """TidalClient.offersLossless: the best quality that the song names, or its tags. A song that says nothing counts as offered."""
    best = track.get("audioQuality") if isinstance(track, dict) and isinstance(track.get("audioQuality"), str) else ""
    tags = []
    if isinstance(track, dict):
        tags = [tag for tag in ((track.get("mediaMetadata") or {}).get("tags") or []) if isinstance(tag, str)] if isinstance(track.get("mediaMetadata"), dict) else []
        if isinstance(track.get("audioModes"), list) and "DOLBY_ATMOS" in track["audioModes"]:
            tags.append("DOLBY_ATMOS")
    if best in LOSSLESS_QUALITIES or any(tag in LOSSLESS_TAGS for tag in tags):
        return True
    return not best and not tags


def _playback_check(quality):
    @check("playback information " + quality, "GET v1 tracks/{}/playbackinfopostpaywall")
    def run(context):
        try:
            answer = _playback_answer(context, "tracks/" + TRACK_ID + "/playbackinfopostpaywall",
                                      {"audioquality": quality, "playbackmode": "STREAM", "assetpresentation": "FULL"})
            stream = read_manifest(answer.json, context.endpoints)
        except SkipCheck:
            context.no_subscription = True
            raise
        context.shared["stream:" + quality] = stream
        answered = answer.json.get("audioQuality")
        context.detail = (stream.kind + ", " + stream.codec[:20] + ", answered " + answered[:20]) if isinstance(answered, str) else (stream.kind + ", " + stream.codec[:20])
        if quality in ("LOSSLESS", "HI_RES_LOSSLESS") and stream.codec.lower() not in ("flac", "alac") and _offers_lossless(context.shared.get("track")):
            raise CheckFailed("lossless audio (codec flac or alac) for a track that TIDAL offers in lossless", "codec " + stream.codec[:30], context.last_request)
    return run


def _audio_check(quality):
    @check("audio bytes " + quality, "GET v1 tracks/{}/playbackinfopostpaywall")
    def run(context):
        if context.no_subscription:
            raise SkipCheck(NO_SUBSCRIPTION)
        stream = context.shared.get("stream:" + quality)
        if stream is None:
            raise SkipCheck("the playback information failed, see playback information " + quality)
        response = context.get_bytes(stream.address, "audio address of " + quality + " (" + stream.kind + ")")
        if response.status not in (200, 206):
            raise CheckFailed("status 200 or 206 for the audio address", "status " + str(response.status), context.last_request)
        if len(response.body) < 16 or not audio_magic(response.body):
            raise CheckFailed("the first bytes of an FLAC or MP4 file", "bytes " + " ".join("%02x" % byte for byte in response.body[:8]) if response.body else "no bytes", context.last_request)
    return run


for _quality in QUALITIES:
    _playback_check(_quality)
    _audio_check(_quality)


@check("video playback information", "GET v1 videos/{}/playbackinfopostpaywall")
def check_video_playback(context):
    answer = _playback_answer(context, "videos/" + VIDEO_ID + "/playbackinfopostpaywall", {"videoquality": "HIGH", "playbackmode": "STREAM", "assetpresentation": "FULL"})
    try:
        context.shared["stream:video"] = read_manifest(answer.json, context.endpoints, video=True)
    except SkipCheck:
        context.no_subscription = True
        raise


@check("video stream bytes", "GET v1 videos/{}/playbackinfopostpaywall")
def check_video_bytes(context):
    if context.no_subscription:
        raise SkipCheck(NO_SUBSCRIPTION)
    stream = context.shared.get("stream:video")
    if stream is None:
        raise SkipCheck("the video playback information failed")
    response = context.get_bytes(stream.address, "video address (hls)")
    if response.status not in (200, 206):
        raise CheckFailed("status 200 or 206 for the video address", "status " + str(response.status), context.last_request)
    if not response.body.startswith(b"#EXTM3U"):
        raise CheckFailed("a playlist that starts with #EXTM3U", "bytes " + " ".join("%02x" % byte for byte in response.body[:8]) if response.body else "no bytes", context.last_request)


# --- The result

PASS, FAIL, SKIP = "PASS", "FAIL", "SKIP"


class Result:
    def __init__(self, name, status, problems=None, request=None, reason=None):
        self.name, self.status, self.problems, self.request, self.reason = name, status, problems or [], request, reason
        self.detail = None


def run_checks(context, checks=None):
    """Runs the checks one after another. Returns the results and the reason that the run stopped early, or None."""
    results = []
    for entry in (checks if checks is not None else CHECKS):
        try:
            context.detail = None
            entry.function(context)
            passed = Result(entry.name, PASS)
            passed.detail = context.detail
            results.append(passed)
        except SkipCheck as skip:
            results.append(Result(entry.name, SKIP, reason=str(skip)))
        except CheckFailed as failure:
            results.append(Result(entry.name, FAIL, failure.problems, failure.request or context.last_request))
            if getattr(failure, "network", False) and (context.network_failures >= 3 or not context.answered):
                return results, "no answer from the service"
        except RateLimited:
            results.append(Result(entry.name, FAIL, [("status 200", "status 429")], context.last_request))
            return results, "TIDAL is limiting requests, so the run stopped"
        except Exception as error:  # a fault of this script must not hide the other results
            results.append(Result(entry.name, FAIL, [("a check that runs", "the script failed with " + type(error).__name__)], context.last_request))
    return results, None


CURRENT, STALE, NOT_COMPARED = "current", "stale", "not compared"


def compare_with_main(endpoints):
    """Whether this copy of the script is the one on the main branch: CURRENT, STALE or NOT_COMPARED, and a line for the result."""
    try:
        with open(os.path.abspath(__file__), "rb") as handle:
            own = hashlib.sha256(handle.read()).hexdigest()
        response = send_request(endpoints, "GET", endpoints.source, {"User-Agent": SOURCE_USER_AGENT})
    except NetworkProblem as problem:
        return NOT_COMPARED, "not compared with the main branch (" + problem.reason + ")"
    except OSError as error:
        return NOT_COMPARED, "not compared with the main branch (this copy cannot be read, " + type(error).__name__ + ")"
    if response.status != 200 or not response.body.startswith(b"#!"):
        return NOT_COMPARED, "not compared with the main branch (GitHub answered with status " + str(response.status) + " and no script)"
    main = hashlib.sha256(response.body).hexdigest()
    if main == own:
        return CURRENT, "current, the same as on the main branch (SHA-256 " + own[:12] + ")"
    return STALE, ("stale, this copy (SHA-256 " + own[:12] + ") is not the script on the main branch (" + main[:12]
                   + "). Run the setup command of the newer script to bring it up to date")


def headline(outcome, results, stopped, total):
    """The first line of the result: the outcome and its reason in one sentence, for a notice and for a look at the file."""
    failed = [result for result in results if result.status == FAIL]
    if not failed:
        reason = stopped or str(len([result for result in results if result.status == PASS])) + " of " + str(total) + " checks passed"
    elif stopped or len(results) == 1:
        reason = stopped or failed[0].problems[0][1]
    else:
        reason = str(len(failed)) + " of " + str(total) + " checks failed: " + ", ".join(result.name for result in failed)
    return outcome + ": " + reason


def render(date, outcome, results, note=None, stopped=None, total=None, script=None):
    failed = [result for result in results if result.status == FAIL]
    skipped = [result for result in results if result.status == SKIP]
    total = total if total is not None else len(results)
    lines = [headline(outcome, results, stopped, total), "", "OpenTune TIDAL service check", "Date: " + date, "Result: " + outcome,
             "Checks: " + str(total) + " in total, " + str(len(results) - len(failed) - len(skipped)) + " passed, " + str(len(failed)) + " failed, " + str(len(skipped)) + " skipped"]
    if note:
        lines.append("State: " + note)
    if stopped:
        lines.append("Stopped: " + stopped)
    if script:
        lines.append("Script: " + script)
    lines.append("")
    for result in results:
        if result.status == PASS:
            lines.append("PASS  " + result.name + (" (" + result.detail + ")" if result.detail else ""))
        elif result.status == SKIP:
            lines.append("SKIP  " + result.name + " (" + result.reason + ")")
        else:
            lines.append("FAIL  " + result.name)
            if result.request:
                lines.append("      request: " + result.request)
            for expected, came in result.problems:
                if expected:
                    lines.append("      expected: " + expected)
                lines.append("      came: " + came)
    return "\n".join(lines) + "\n"


def scrub(text, secrets_to_hide):
    """A last guard: any secret of the account that reached the text is removed. Tokens by value, the user id and the country code as whole words."""
    for secret in secrets_to_hide.get("tokens", []):
        if secret:
            text = text.replace(secret, "<hidden>")
    for name, label in (("userId", "<user>"), ("country", "<country>")):
        value = secrets_to_hide.get(name)
        if value:
            text = re.sub(r"(?<![A-Za-z0-9])" + re.escape(value) + r"(?![A-Za-z0-9])", label, text)
    return text


def write_file(path, content):
    """Writes the bytes through a new file, so that a reader never sees a part of them. The folder is made when it is not there."""
    os.makedirs(os.path.dirname(path), exist_ok=True)
    temporary = path + ".new-" + secrets.token_hex(4)
    with open(temporary, "wb") as handle:
        handle.write(content)
    os.replace(temporary, path)


def write_outputs(folder, date, outcome, text, results, total):
    write_file(os.path.join(folder, "latest.txt"), text.encode("utf-8"))
    history = os.path.join(folder, "history.csv")
    new = not os.path.exists(history)
    with open(history, "a", newline="", encoding="utf-8") as handle:
        writer = csv.writer(handle, lineterminator="\n")
        if new:
            writer.writerow(["date", "result", "checks", "failed", "failed_checks"])
        failed = [result.name for result in results if result.status == FAIL]
        writer.writerow([date, outcome, total, len(failed), ";".join(failed)])


def run_command(endpoints, environment, stdout, out=None, require_subscription=False, sleep=time.sleep, checks=None, now=None):
    """The run command. Returns the exit code."""
    date = (now or datetime.datetime.now(datetime.timezone.utc)).strftime("%Y-%m-%dT%H:%M:%SZ")
    hidden = {"tokens": [], "userId": None, "country": None}
    total = len(checks if checks is not None else CHECKS) + 1
    script = [None, None]
    if out:
        try:
            # A run that breaks off leaves this line behind, and not the result of the run before it.
            write_file(os.path.join(out, "latest.txt"), ("NOT FINISHED: the run that began at " + date + " has written no result\n").encode("utf-8"))
        except OSError:
            pass  # the report says that the folder cannot be written

    def report(code, outcome, results, note=None, stopped=None, count=None):
        if script[0] == STALE:
            outcome = outcome[:-1] + ", stale)" if outcome.endswith(")") else outcome + " (stale)"
            code = code or EXIT_STALE
        text = scrub(render(date, outcome, results, note, stopped, count if count is not None else total, script[1]), hidden)
        stdout.write(text)
        stdout.flush()
        if out:
            try:
                write_outputs(out, date, outcome, text, results, count if count is not None else total)
            except OSError as error:
                stdout.write("The result could not be written to " + out + " (" + type(error).__name__ + ").\n")
                code = code or EXIT_NOT_RUN
        return code

    try:
        session = load_session(session_path(environment))
    except SessionProblem as problem:
        return report(EXIT_NOT_RUN, "NOT RUN", [Result("session", FAIL, [("a session that this user alone can read", str(problem))])], count=1)
    hidden["userId"], hidden["country"] = session["userId"], session["country"]
    hidden["tokens"] = [session["refreshToken"]]
    script[:] = compare_with_main(endpoints)
    try:
        token, new_refresh = refresh_access_token(endpoints, session)
    except NetworkProblem as problem:
        return report(EXIT_NOT_RUN, "NOT RUN", [Result(TOKEN_REFRESH, FAIL, [("an answer from the token address", problem.reason)], "POST oauth2/token")], count=1)
    except TokenRefused as refused:
        message = ("TIDAL does not accept the client of the app (" + refused.code + ")" if refused.code in ("invalid_client", "unauthorized_client")
                   else "TIDAL refused the session (" + refused.code + "), status " + str(refused.status) + ". Make it again with the login command")
        return report(EXIT_REFUSED, "SIGN-IN REFUSED", [Result(TOKEN_REFRESH, FAIL, [("a new access token", message)], "POST oauth2/token")], count=1)
    except TokenProblem as problem:
        outcome, code = ("NOT RUN", EXIT_NOT_RUN) if problem.status == 429 else ("FAIL", EXIT_FAIL)
        return report(code, outcome, [Result(TOKEN_REFRESH, FAIL, [("a new access token", problem.text)], "POST oauth2/token")], count=1)
    hidden["tokens"] += [token] + ([new_refresh] if new_refresh else [])
    if new_refresh and new_refresh != session["refreshToken"]:
        try:
            save_session(session_path(environment), dict(session, refreshToken=new_refresh))
        except OSError:
            stdout.write("The new refresh token could not be stored. The old one is used again at the next run.\n")
    context = Context(endpoints, session, token, sleep, require_subscription)
    context.answered = True
    results, stopped = run_checks(context, checks)
    results.insert(0, Result(TOKEN_REFRESH, PASS))
    if stopped and stopped.startswith("no answer"):
        return report(EXIT_NOT_RUN, "NOT RUN", results, stopped=stopped)
    if stopped:
        return report(EXIT_NOT_RUN, "NOT RUN", results, stopped=stopped)
    note = NO_SUBSCRIPTION if context.no_subscription else None
    if note and require_subscription:
        results.append(Result("subscription", FAIL, [("a subscription that allows full playback", NO_SUBSCRIPTION)]))
        total += 1
    failed = [result for result in results if result.status == FAIL]
    outcome = "FAIL" if failed else "PASS"
    return report(EXIT_FAIL if failed else EXIT_PASS, outcome + (" (no subscription)" if note and not failed else ""), results, note, count=total)


# --- The setup of the daily run

UNIT = "opentune-tidal-check"
FAILURE_UNIT = UNIT + "-failed"
RESULT_VARIABLE = "OPENTUNE_TIDAL_RESULT"


def unit_word(text, command=True):
    """A word of a unit file in quotes, by the rules of systemd.syntax(7). A dollar sign stands for a variable in the line of a command only."""
    text = text.replace("\\", "\\\\").replace('"', '\\"').replace("\n", "\\n").replace("%", "%%")
    return '"' + (text.replace("$", "$$") if command else text) + '"'


def unit_files(python, program, out, session, hook):
    """The unit files of the daily run by their names. [session] is the session file when it is not the usual one, and [hook] tells whether a command follows a
    run that did not pass."""
    command = [python, "-I", program, "run", "--require-subscription", "--out", out]
    service = ["[Unit]", "Description=Daily check of the TIDAL service for OpenTune"] + (["OnFailure=" + FAILURE_UNIT + ".service"] if hook else [])
    service += ["", "[Service]", "Type=oneshot"] + (["Environment=" + unit_word(SESSION_VARIABLE + "=" + session, False)] if session else [])
    service += ["ExecStart=" + " ".join(unit_word(word) for word in command)]
    timer = ["[Unit]", "Description=Daily check of the TIDAL service for OpenTune", "", "[Timer]", "OnCalendar=daily", "Persistent=true", "RandomizedDelaySec=1h",
             "", "[Install]", "WantedBy=timers.target"]
    return {UNIT + ".service": "\n".join(service) + "\n", UNIT + ".timer": "\n".join(timer) + "\n"}


def failure_unit(out, command):
    return "\n".join(["[Unit]", "Description=Command after a check of the TIDAL service that did not pass", "", "[Service]", "Type=oneshot",
                      "Environment=" + unit_word(RESULT_VARIABLE + "=" + os.path.join(out, "latest.txt"), False), 'ExecStart="/bin/sh" "-c" ' + unit_word(command)]) + "\n"


def setup(endpoints, environment, stdin, stdout, out, on_failure=None):
    """The setup command. Returns the exit code."""
    systemctl = shutil.which("systemctl", path=environment.get("PATH", os.defpath))
    if systemctl is None:
        print("This computer has no systemctl, so there is no timer to set up. The text at the start of the script has an example with cron.", file=stdout)
        return EXIT_NOT_RUN
    try:
        load_session(session_path(environment))
    except SessionProblem as problem:
        print(str(problem) + " The sign-in follows.\n", file=stdout)
        code = login(endpoints, environment, stdin, stdout)
        if code != EXIT_PASS:
            print("Nothing was set up.", file=stdout)
            return code
    home = environment.get("HOME") or os.path.expanduser("~")
    units = os.path.join(environment.get("XDG_CONFIG_HOME") or os.path.join(home, ".config"), "systemd", "user")
    program = os.path.join(environment.get("XDG_DATA_HOME") or os.path.join(home, ".local", "share"), "opentune-check", "tidal_service_check.py")
    out = os.path.abspath(out)
    hook = os.path.join(units, FAILURE_UNIT + ".service")
    try:
        with open(os.path.abspath(__file__), "rb") as handle:
            write_file(program, handle.read())
        os.makedirs(out, exist_ok=True)
        if on_failure:
            write_file(hook, failure_unit(out, on_failure).encode("utf-8"))
        elif on_failure is not None and os.path.exists(hook):
            os.unlink(hook)
        for name, text in unit_files(sys.executable, program, out, environment.get(SESSION_VARIABLE), os.path.exists(hook)).items():
            write_file(os.path.join(units, name), text.encode("utf-8"))
    except OSError as error:
        print("The daily run could not be set up: " + str(error.filename) + " cannot be written (" + type(error).__name__ + ").", file=stdout)
        return EXIT_NOT_RUN
    # The timer is started again, and not only enabled, so that one that runs already follows the new file.
    for arguments in (["daemon-reload"], ["enable", UNIT + ".timer"], ["restart", UNIT + ".timer"]):
        done = subprocess.run([systemctl, "--user"] + arguments, env=environment, stdin=subprocess.DEVNULL, capture_output=True, text=True)
        if done.returncode != 0:
            print("The files are written, but systemctl --user " + " ".join(arguments) + " failed: " + (done.stderr or done.stdout).strip(), file=stdout)
            return EXIT_NOT_RUN
    print("The check runs once a day from " + program + ".", file=stdout)
    print("Result: " + os.path.join(out, "latest.txt") + " and history.csv next to it.", file=stdout)
    print("Command after a run that did not pass: " + (hook if os.path.exists(hook) else "none, see --on-failure") + ".", file=stdout)
    print("Run it now: systemctl --user start " + UNIT + ".service", file=stdout)
    print("Switch it off: systemctl --user disable --now " + UNIT + ".timer", file=stdout)
    return EXIT_PASS


def main(argv=None, environment=None, endpoints=None, stdin=None, stdout=None, sleep=time.sleep):
    parser = argparse.ArgumentParser(description="Checks once whether the TIDAL service still answers the way the OpenTune app expects.")
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("login", help="make the session: print the sign-in address and read the address that the browser is sent to")
    run = commands.add_parser("run", help="run the checks")
    run.add_argument("--out", metavar="FOLDER", help="write latest.txt and history.csv into FOLDER")
    run.add_argument("--require-subscription", action="store_true", help="count a missing subscription as a failure")
    daily = commands.add_parser("setup", help="run the checks once a day on this computer, with a timer of systemd")
    daily.add_argument("--out", metavar="FOLDER", required=True, help="the folder for latest.txt and history.csv")
    daily.add_argument("--on-failure", metavar="COMMAND", help="a line for the shell that is run after a run that did not pass. An empty one removes the command")
    arguments = parser.parse_args(argv)
    environment = os.environ if environment is None else environment
    stdout = sys.stdout if stdout is None else stdout
    endpoints = endpoints or Endpoints()
    if arguments.command == "login":
        return login(endpoints, environment, sys.stdin if stdin is None else stdin, stdout)
    if arguments.command == "setup":
        return setup(endpoints, environment, sys.stdin if stdin is None else stdin, stdout, arguments.out, arguments.on_failure)
    return run_command(endpoints, environment, stdout, arguments.out, arguments.require_subscription, sleep)


if __name__ == "__main__":
    sys.exit(main())
