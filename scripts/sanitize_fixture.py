#!/usr/bin/env python3
"""Turns a raw answer of the TIDAL service into a test fixture that keeps the shape and holds no real text.

The answer of the service is the only way to know the real shape of its data: the names of the fields, which ones can be missing, the kinds of module and
the order of the items. A fixture that is written by hand drifts from it. This script keeps every key, every number, every true or false and every value that
names a kind (a type, a layout, a quality), and it replaces the text that names things (titles, names, addresses, pictures) with the same made-up text
each time that text occurs. A list of items is cut to a few items, and the total of a list of the catalogue stays, so that a test can see a list that is not whole.

Answers that belong to an account hold more than text that names things. They name the account itself (the user id, the country, the session), they carry
tokens in addresses (the stream of a song) and they hold the text of lyrics, which belongs to its authors. This script removes all of that too. The user id of
the account is given with --user-id, because a number alone does not tell whether it is a user or an item of the catalogue. A playlist that the account made
loses its identifier as well, because that identifier names the account's library.

A date says when the account made, changed or saved something, so every date becomes a fixed one, also a date in milliseconds and a date in an ETag. Only the
release dates of the catalogue stay. The format of each date stays, and so does the order of the dates in an answer.

An answer that lists what the account saved, followed, made, played or was offered (--of-account) tells what the person listens to. The length, the loudness and the
release date of a song name it as well as its title does. So every item of such an answer gets a made-up identifier and the same facts as every other one, and the
totals of the lists are made up. Only the items that a recording chose itself stay. The answer of the sign-in says the same of every account.

A checksum depends on what an answer holds, and that can depend on the account. So every checksum is made up, and so are the identifiers of pages and of their parts.

An answer that went through this script before comes out as it is, so a recorded file can be cleaned again when the rules change.

usage: sanitize_fixture.py RAW.json OUT.json [--items N] [--user-id ID] [--of-account]
"""
import argparse
import base64
import binascii
import datetime
import json
import re
import sys

# The keys whose text names something. The value is the kind of made-up text.
NAMING = {
    "title": "title", "name": "name", "artistName": "name", "version": "version", "copyright": "copyright", "description": "text", "text": "text",
    "summary": "text", "subTitle": "text", "shortSubtitle": "text", "source": "text", "url": "url", "link": "url", "cover": "image", "picture": "image",
    "image": "image", "imageId": "image", "squareImage": "image", "selectedAlbumCoverFallback": "image", "vibrantColor": "color", "isrc": "code", "upc": "code",
    "copy": "text", "caption": "text", "subtitle": "text", "label": "text", "handle": "name", "videoCover": "image", "preTitle": "text", "header": "text",
    "shortHeader": "text", "shortSubHeader": "text",
}
# The keys whose text names a kind. Their values stay, because a test needs the real kinds.
KEEP_TEXT = {"type", "layout", "audioQuality", "audioModes", "accessType", "assetPresentation", "manifestMimeType", "role", "category", "streamStartDate", "releaseDate",
             "dataApiPath", "apiPath", "id", "uuid", "mixes", "key", "keyScale", "width", "viewAll", "deviceType", "locale"}


# The keys that belong to the account. Their text is always replaced, also where the key is not in NAMING.
PERSONAL = {
    "email": "email", "username": "name", "firstName": "name", "lastName": "name", "fullName": "name", "nickname": "name", "profileName": "name",
    "sessionId": "session", "countryCode": "country", "manifestHash": "code", "itemUuid": "entry", "cursor": "text",
}
# The keys that hold a user, whose id is the number of a person and not of the catalogue. The number 0 stands for TIDAL itself.
PEOPLE = {"creator", "creators", "curator", "curators", "owner", "profile", "profiles", "user", "users"}
# The numbers that say through which shop the account was made. They become 0.
ACCOUNT_NUMBERS = {"channelId", "partnerId"}
# The user id of every answer that names the account. It is no id of the catalogue, and it has more digits than any of them.
ACCOUNT_ID = 1000000001
OTHER_USER_ID = 2000000000
# The made-up text of each kind, with the place of its number. A kind that is not here gets the text "Example KIND NUMBER".
MADE_UP = {
    "image": "00000000-0000-4000-8000-{:012d}", "uuid": "00000000-0000-4000-9000-{:012d}", "entry": "00000000-0000-4000-a000-{:012d}",
    "url": "https://example.invalid/{}", "color": "#808080", "code": "EX{:010d}", "email": "person@example.invalid", "country": "ZZ",
    "session": "example-session-{}", "item": "9{:08d}", "mix": "fff{:027d}", "etag": '"example-etag-{}"', "page": "00000000-0000-4000-b000-{:012d}",
}
KINDS = sorted({*MADE_UP, *NAMING.values(), *PERSONAL.values()})
# The identifiers of a track, an album, an artist or a video, of a mix, and of a playlist or a folder.
IDENTIFIERS = {"item": re.compile(r"[1-9]\d*"), "mix": re.compile(r"[0-9a-f]{30}"), "uuid": re.compile(r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")}
IDENTIFIER_KEY = re.compile(r"id|\w+Ids?")
# The addresses whose answers list what the account saved, made or played, or name the account. A recorded address has a name in braces for a part of the account.
OF_ACCOUNT = re.compile(r"\{(?:user|playlist|folder)\}|my-collection/|sessions|pages/(?:home|for_you|my_collection)")
# The addresses among them that name a playlist or a folder which the recording made itself. What these hold was chosen by the recording, so only the identifiers go.
OF_RECORDING = re.compile(r"\{(?:playlist|folder)\}|create-folder|\{user\}/playlists\b")
# The made-up total of each list of the library. They differ, so that a test sees when a reader takes the total of another list. They are larger than the number of
# items that a file keeps, and they fit on the page that the app asks for. A list of a page gets the number of its items and its place in the answer.
LIST_TOTALS = {"favorites/tracks": 21, "favorites/albums": 22, "favorites/artists": 23, "playlistsAndFavoritePlaylists": 24, "playlists/folders": 25}
# The keys whose value is an entry of a list, or the thing that a list was made from.
ENTRIES = {"items", "header"}
# What every item of the account holds, whatever the service sent for it, also where it sent nothing. Names and pictures get the number 0 of their kind, and a value
# under a key that is in no table is null.
ITEM_FACTS = {
    "duration": 180, "replayGain": -9.0, "peak": 0.9, "bpm": 120, "key": "C", "keyScale": "MAJOR", "popularity": 50, "doublePopularity": 0.5, "trackNumber": 1,
    "volumeNumber": 1, "numberOfTracks": 10, "numberOfVideos": 0, "numberOfVolumes": 1, "totalNumberOfItems": 3, "releaseDate": "2020-01-01",
    "streamStartDate": "2020-01-01T00:00:00.000+0000", "audioQuality": "LOSSLESS", "audioModes": ["STEREO"], "tags": ["LOSSLESS", "HIRES_LOSSLESS"],
    "artistTypes": ["ARTIST"], "artistRoles": [{"categoryId": -1, "category": "Artist"}], "accessType": "PUBLIC", "contentBehavior": "UNRESTRICTED",
    "sharingLevel": "PRIVATE", "status": "READY", "allowStreaming": True, "streamReady": True, "adSupportedStreamReady": True, "djReady": True, "payToStream": False,
    "stemReady": False, "premiumStreamingOnly": False, "editable": False, "explicit": False, "upload": False, "spotlighted": False, "ai": False, "publicPlaylist": False,
    "authorizedForOffline": False, "promotedArtists": [], "curators": [], "creators": [], "version": None, "handle": None, "videoCover": None, "sharingImages": None,
    "contributionLinkUrl": None, "customImageUrl": None, "authorizedForOfflineDate": None, "apiPath": "pages/example",
}
# The names of the kinds of item, which stay. Any other name becomes the first one, such as the type of a single, which is an album here.
ITEM_KINDS = {
    "type": ("ALBUM", "MAIN", "ARTIST", "USER", "EDITORIAL", "USER_CREATED", "USER_FAVORITE", "SQUARES_GRID", "track", "video"),
    "itemType": ("PLAYLIST", "FOLDER"), "mixType": ("DAILY_MIX", "DISCOVERY_MIX", "NEW_RELEASE_MIX", "ARTIST_MIX"),
}
# The sizes in which the service has a picture. They are the same for every item.
PICTURE_SIZES = {"width", "height"}
# The labels of the service for the modules of a page. A label can name what the listener played, so every other label is made up, apart from the forms below.
LABELS = {
    "", "Albums", "Appears On", "Articles", "Biography", "Compilations", "Credits", "Custom mixes", "Decades", "EP & Singles", "Featured", "Featured Albums",
    "From our editors", "Genres", "Influencers", "Live albums", "Moods & Activities", "New Albums", "New Tracks", "Other versions", "Playlists",
    "Radio stations for you", "Related Albums", "Related Artists", "Spotlighted Uploads", "The Hits", "Top Tracks", "Videos",
}
LABEL_FORMS = (
    (re.compile(r"(More Albums) by .+"), r"\1 by Example artist"),
    (re.compile(r"(Because you \w+(?: to)?|Based on|Inspired by|Similar to|More from|Fans of|Suggested for fans of|If you like) .+"), r"\1 Example title"),
)
# The address of a page or of a part of it. The numbers in it are versions, which change when TIDAL edits the page.
PAGE_ADDRESS = re.compile(r"pages/(data|single-module-page)/([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})(?:/\d+/([0-9a-f-]{36})/\d+)?")
PAGE_NAME = re.compile(r"00000000-0000-4000-b000-\d{12}")
# An identifier in the address of a part of a page, such as the album that a row of the page was made from.
ADDRESS_IDENTIFIER = re.compile(r"(?<=[?&])(\w+Id)=([^&]+)")
OWN_NAME = re.compile(r"(?:trn:[a-z]+:)?00000000-0000-4000-9000-\d{12}")
# The dates of the catalogue, which are public facts. Every other date is replaced, whatever its key is.
CATALOGUE_DATES = {"releaseDate", "streamStartDate"}
DATE = re.compile(r"(?<!\d)(\d{4})-(\d\d)-(\d\d)(?:[T ](\d\d):(\d\d)(?::(\d\d)(?:\.(\d+))?)?(?:Z|([+-])(\d\d):?(\d\d))?)?(?!\d)")
# A time in milliseconds since 1970, as the ETag of a list holds it. Under a key that names a date, a number of seconds is a time too.
MILLISECONDS = re.compile(r"(?<!\w)1\d{12}(?!\w)")
SECONDS = re.compile(r"(?<!\w)1\d{9}(?!\w)")
DATE_KEY = re.compile(r"\w*(?:At|[Dd]ate|[Cc]reated|[Uu]pdated|[Mm]odified|[Aa]dded)")
FIRST_DATE = datetime.datetime(2020, 1, 1, tzinfo=datetime.timezone.utc)
# The keys whose text is the text of a song, which is not published here. Each line keeps its time stamps and loses its words.
LYRICS = {"lyrics", "subtitles"}
LYRICS_LINES = 10
AUDIO_ADDRESS = "https://example.invalid/audio"
ADDRESS = re.compile(r"https?://[^\s\"'<>]+")
# The addresses of standards, such as the name spaces of a manifest in XML. They name no audio and carry no token.
STANDARD = re.compile(r"https?://www\.w3\.org/.*")
# The keys that the answer of the token address may keep as they are. Everything else of that answer is made up.
TOKEN_KEPT = {"token_type": "Bearer", "scope": "r_usr w_usr"}
# What that answer says about the person, the same for every account. A field that is filled or empty and a flag say something about the person too.
TOKEN_FACTS = {
    "clientName": "example", "countryCode": "ZZ", "email": "example", "username": "example", "acceptedEULA": False, "accountLinkCreated": False, "emailVerified": False,
    "newUser": False, "birthday": 0, "channelId": 0, "created": 0, "parentId": 0, "updated": 0,
}
TOKEN_REQUEST = "POST auth token"


def made_up_text(kind: str, number: int) -> str:
    """The made-up text of a kind with a number. The number 0 is for the items of the account, which all have the same names."""
    return MADE_UP.get(kind, f"Example {kind} {{}}").format(number)


def page_parts(text: str) -> dict | None:
    """What the identifier of a page or of a module holds: the page, the module, their versions and a checksum, as Base64 of JSON. None for any other text."""
    if not re.fullmatch(r"eyJ[\w+/]+=*", text):
        return None
    try:
        parts = json.loads(base64.b64decode(text, validate=True))
    except ValueError:
        return None
    return parts if isinstance(parts, dict) and isinstance(parts.get("p"), str) else None


def number_of(kind: str, text: str) -> int | None:
    """The number in a text that this script made up for the kind, 0 for a kind without numbers, and None for a text that it did not make up."""
    template = MADE_UP.get(kind, f"Example {kind} {{}}")
    if "{" not in template:
        return 0 if text == template else None
    match = re.fullmatch(re.escape(template[:template.index("{")]) + r"(\d+)" + re.escape(template[template.index("}") + 1:]), text)
    return int(match.group(1)) if match and template.format(int(match.group(1))) == text else None


class Sanitizer:
    """[kept] are the identifiers that a recording chose itself, such as a well-known track that it saved. They stay in the lists of the account."""

    def __init__(self, items: int, user_id: str | None = None, kept=()):
        self.items = items
        # An answer that was cleaned before names the account by the made-up user id.
        self.user_id = str(user_id) if user_id not in (None, "") else str(ACCOUNT_ID)
        self.kept = {str(identifier) for identifier in kept}
        self.seen: dict[tuple[str, str], str] = {}
        self.last: dict[str, int] = {}
        # The identifiers that go wherever they are, each with its kind. One gets its made-up text when it is written, so that what was cut leaves no gap in the numbers.
        self.hidden: dict[str, str] = {}
        self.begin(False)

    def begin(self, lists_account: bool, first_total: int | None = None) -> None:
        """Begins an answer. [lists_account] is for one whose items are what the account saved, followed, made, played or was offered."""
        self.lists_account, self.first_total, self.lists = lists_account, first_total, 0

    def hide(self, value, kind: str = "uuid") -> str:
        """Makes the value go wherever it is, such as the identifier of a playlist that was made for a recording. Returns the made-up value."""
        self.hidden[str(value)] = kind
        return self.made_up(kind, str(value))

    def made_up(self, kind: str, original: str) -> str:
        """The made-up text for a text, the same one each time. A text that is made up already stays."""
        if number_of(kind, original) is not None:
            return original
        key = (kind, original)
        if key not in self.seen:
            self.last[kind] = self.last.get(kind, 0) + 1
            self.seen[key] = made_up_text(kind, self.last[kind])
        return self.seen[key]

    def account_text(self, text: str) -> str:
        """The text without the user id, which an address of the account holds as a path, such as users/ID/favorites, and without the hidden values."""
        for real, kind in self.hidden.items():
            if real not in text:
                continue
            if not real.isdigit():
                text = text.replace(real, self.made_up(kind, real))
            elif len(real) > 3:  # A shorter number in a text is a count or a time.
                text = re.sub(rf"(?<!\w){real}(?!\w)", lambda match: self.made_up(kind, match.group(0)), text)
        return re.sub(rf"(?<!\d){re.escape(self.user_id)}(?!\d)", str(ACCOUNT_ID), text)

    def is_own(self, value: dict) -> bool:
        """A playlist that the account made, which names the account as its creator."""
        creator = value.get("creator")
        return isinstance(creator, dict) and self.user_id in (str(creator.get("id")), str(creator.get("userId")))

    def is_chosen(self, value: dict) -> bool:
        """An item that the recording chose itself, or the entry of a list that holds one."""
        parts = [value] + [value[key] for key in ("item", "playlist", "data") if isinstance(value.get(key), dict)]
        return any(str(part.get(key)) in self.kept for part in parts for key in ("id", "uuid"))

    @staticmethod
    def is_item(value: dict) -> bool:
        return any(form.fullmatch(str(value.get(key))) for key in ("id", "uuid") for form in IDENTIFIERS.values())

    def hide_item(self, value: dict) -> None:
        """Hides the identifiers of an item in an answer that lists what the account saved, made or played, and those of the mixes that are made from the item."""
        names = [str(value.get(key)) for key in ("id", "uuid")]
        if self.kept.intersection(names) or self.user_id in names:
            return
        mixes = value.get("mixes")
        for name in names + [str(mix) for mix in (mixes.values() if isinstance(mixes, dict) else ())]:
            for kind, form in IDENTIFIERS.items():
                if form.fullmatch(name):
                    self.hidden.setdefault(name, kind)

    def prepare(self, value, of_account: bool = False, key: str = "") -> None:
        """Finds what belongs to the account before the answer is read through, so that it goes wherever it occurs: the identifier of a playlist that the account
        made and the identifier of a folder, which the account's library names also in other fields, such as the name of a resource, and with [of_account] the
        identifier of every item. It also finds the numbers that made-up text in the answer has already, so that no other text gets them."""
        if isinstance(value, dict):
            if self.is_own(value) and isinstance(value.get("uuid"), str):
                self.hidden[value["uuid"]] = "uuid"
            name = value.get("trn")
            if isinstance(name, str) and name.startswith("trn:folder:"):
                self.hidden[name.rsplit(":", 1)[-1]] = "uuid"
            if of_account and key not in PEOPLE:
                self.hide_item(value)
            for inner_key, inner in value.items():
                self.prepare(inner, of_account, inner_key)
        elif isinstance(value, list):
            for inner in value:
                self.prepare(inner, of_account, key)
        elif isinstance(value, (str, int)):
            text = str(value)
            for part in [text, *PAGE_NAME.findall(text), *map(str, (page_parts(text) or {}).values())]:
                for kind in KINDS:
                    self.last[kind] = max(self.last.get(kind, 0), number_of(kind, part) or 0)

    def identifier(self, value):
        """The made-up identifier for one that belongs to an item of the account, whatever its key is. It is the same one wherever the item occurs."""
        text = str(value)
        if value in (None, "") or isinstance(value, int) and value <= 0:
            return value
        if text in (self.user_id, str(ACCOUNT_ID)):
            made_up = str(ACCOUNT_ID)
        else:
            made_up = self.made_up(self.hidden.get(text) or next((kind for kind, form in IDENTIFIERS.items() if form.fullmatch(text)), "uuid"), text)
        return int(made_up) if isinstance(value, int) and made_up.isdigit() else made_up

    def page(self, text: str) -> str:
        """The text with made-up names in the address of a page, or the identifier of a page or of a module with made-up names and without its checksum."""
        parts = page_parts(text)
        if parts is not None:
            parts = {key: self.made_up("page", part) if key in ("p", "m") else 1 if isinstance(part, int) else "00000000" for key, part in parts.items()}
            return base64.b64encode(json.dumps(parts, separators=(",", ":")).encode("utf-8")).decode("ascii")

        def replace(match: re.Match) -> str:
            address = f"pages/{match.group(1)}/{self.made_up('page', match.group(2))}"
            return address + (f"/1/{self.made_up('page', match.group(3))}/1" if match.group(3) else "")

        return PAGE_ADDRESS.sub(replace, text)

    def label(self, text: str) -> str:
        """The label of a module. A label of the service stays, and one that names an artist or what the listener played loses the name."""
        if text in LABELS:
            return text
        for form, made_up in LABEL_FORMS:
            if form.fullmatch(text):
                return form.sub(made_up, text)
        return self.made_up("title", text)

    def total(self, items: int) -> int:
        """The made-up total of a list of the account that keeps so many items. An empty list stays empty."""
        self.lists += 1
        return 0 if not items else items + self.lists if self.first_total is None else self.first_total + self.lists - 1

    def item_value(self, value, key: str, owner: str):
        """A value of an item that the account saved, followed, made, played or was offered. [owner] is the key that holds the item. What stays is the kind of item
        and one entry of each list in it. The identifiers get their own made-up ones, and so does the date of an entry, whose order a test can read. Every other
        date is the first one."""
        if key in ITEM_FACTS:
            return fixed_date(value, 0) if key in CATALOGUE_DATES and isinstance(value, str) and DATE.fullmatch(value) else ITEM_FACTS[key]
        if isinstance(value, dict):
            return self.walk(value, key, True)
        if isinstance(value, list):
            return [self.item_value(part, key, owner) for part in value[:1]]
        if key in ITEM_KINDS:
            return value if value in ITEM_KINDS[key] else ITEM_KINDS[key][0]
        if key in PICTURE_SIZES:
            return value
        if key == "userId" or key == "id" and owner in PEOPLE:
            return self.user(value) if owner in PEOPLE else None
        if IDENTIFIER_KEY.fullmatch(key) or key == "uuid" or owner == "mixes":
            return self.identifier(value)
        if key in NAMING or key in PERSONAL:
            return made_up_text({**NAMING, **PERSONAL}[key], 0)
        if DATE_KEY.fullmatch(key) and not isinstance(value, bool):
            if not isinstance(value, (int, str)) or not any(form.fullmatch(str(value)) for form in (DATE, MILLISECONDS, SECONDS)):
                return ITEM_FACTS["streamStartDate"]
            return value if owner in ENTRIES else type(value)(fixed_date(str(value), 0))
        text = self.account_text(value) if isinstance(value, str) else ""
        return text if OWN_NAME.fullmatch(text) else None

    def lyrics(self, text: str) -> str:
        lines = []
        for number, line in enumerate(text.split("\n")[:LYRICS_LINES], 1):
            stamps = re.match(r"(?:\[[^\]]*\])*", line).group(0)
            words = line[len(stamps):]
            lines.append(stamps + (f"Example line {number}" if words.strip() else words))
        return "\n".join(lines)

    def manifest(self, text: str) -> str:
        """The manifest of a stream, which holds the address of the audio with a token in it. The kind of stream and its codec stay."""
        try:
            decoded = base64.b64decode(text, validate=True).decode("utf-8")
        except (binascii.Error, ValueError):
            return base64.b64encode(b"{}").decode("ascii")
        try:
            data = json.loads(decoded)
        except ValueError:
            addresses: dict[str, str] = {}

            def replace(match: re.Match) -> str:
                if STANDARD.fullmatch(match.group(0)):
                    return match.group(0)
                address = addresses.setdefault(match.group(0), f"{AUDIO_ADDRESS}/{len(addresses) + 1}")
                return address + ("/$Number$" if "$Number$" in match.group(0) else "")

            return base64.b64encode(ADDRESS.sub(replace, decoded).encode("utf-8")).decode("ascii")
        if isinstance(data, dict):
            if isinstance(data.get("urls"), list):
                data["urls"] = [f"{AUDIO_ADDRESS}/{number}" for number, _ in enumerate(data["urls"], 1)]
            if isinstance(data.get("keyId"), str) and data["keyId"]:
                data["keyId"] = "example-key-id"
        return base64.b64encode(json.dumps(data, separators=(",", ":")).encode("utf-8")).decode("ascii")

    @staticmethod
    def is_module(value: dict) -> bool:
        """A module of a page. Its title is a label of the service, such as Top Tracks, and not the name of something in the catalogue."""
        return "pagedList" in value or bool(re.fullmatch(r"[A-Z]+(_[A-Z]+)+", str(value.get("type", ""))))

    def walk(self, value, key: str = "", of_item: bool = False):
        """The value without what the tables name. With [of_item] it belongs to an item of the account, and nothing of it stays."""
        if isinstance(value, dict):
            if self.lists_account and not of_item and (key in ENTRIES or self.is_item(value)):
                of_item = not self.is_chosen(value)
            result = {}
            own = self.is_own(value)
            for k, v in value.items():
                if of_item:
                    result[k] = self.item_value(v, k, key)
                elif k == "id" and key in PEOPLE:
                    result[k] = self.user(v)
                elif k == "title" and isinstance(v, str) and self.is_module(value):
                    result[k] = self.label(v)
                elif k == "totalNumberOfItems" and self.lists_account and isinstance(value.get("items"), list):
                    result[k] = self.total(min(len(value["items"]), self.items))
                elif own and k == "uuid" and isinstance(v, str):
                    result[k] = self.made_up("uuid", v)
                else:
                    result[k] = self.walk(v, k)
            return result
        if isinstance(value, list):
            # A list of items is cut. A list of kinds, such as audio modes, stays whole.
            if key in ("items", "rows", "modules", "artists", "roles") and len(value) > self.items and key in ("items", "artists"):
                value = value[:self.items]
            return [self.walk(v, key) for v in value]
        return self.scalar(value, key)

    def user(self, value):
        """The made-up user id for a user id. The account gets its own id and every other user gets one of the same kind, so that no one else looks like the account.
        A user that is missing or that is the service itself stays."""
        if value in (None, "", 0, "0"):
            return value
        if str(value) in (self.user_id, str(ACCOUNT_ID)):
            number = ACCOUNT_ID
        elif str(value).isdigit() and OTHER_USER_ID < int(value) < OTHER_USER_ID + 1000000:  # made up already
            number = int(value)
        else:
            number = OTHER_USER_ID + sum(1 for k in self.seen if k[0] == "user") + 1
            self.seen.setdefault(("user", str(value)), str(number))
            number = int(self.seen[("user", str(value))])
        return number if isinstance(value, int) else str(number)

    def scalar(self, value, key: str):
        if key == "userId":
            return self.user(value)
        if not isinstance(value, bool):
            if isinstance(value, int) and str(value) == self.user_id:
                return ACCOUNT_ID
            if isinstance(value, int) and key in ACCOUNT_NUMBERS:
                return 0
            if isinstance(value, int) and IDENTIFIER_KEY.fullmatch(key) and str(value) in self.hidden:
                return self.identifier(value)
            if isinstance(value, str) and not DATE.fullmatch(value):
                value = self.page(self.account_text(value))
                if self.lists_account:
                    value = ADDRESS_IDENTIFIER.sub(lambda match: f"{match.group(1)}={self.identifier(match.group(2))}", value)
        if not isinstance(value, str) or value in ("", "null"):
            return value
        if key in PERSONAL:
            return self.made_up(PERSONAL[key], value)
        if key in LYRICS:
            return self.lyrics(value)
        if key == "manifest":
            return self.manifest(value)
        if key in NAMING and key not in KEEP_TEXT:
            return self.made_up(NAMING[key], value)
        # An address under any other key, such as the icon of a link, can carry a token or name the account.
        return ADDRESS.sub(lambda match: self.made_up("url", match.group(0)), value)


def instant(text: str) -> int:
    """The time that a date names, in milliseconds since 1970. A date that no calendar has is 0."""
    if text.isdigit():
        return int(text) * (1000 if SECONDS.fullmatch(text) else 1)
    year, month, day, hour, minute, second, fraction, sign, hours, minutes = DATE.fullmatch(text).groups()
    try:
        time = datetime.datetime(int(year), int(month), int(day), int(hour or 0), int(minute or 0), int(second or 0), tzinfo=datetime.timezone.utc)
    except ValueError:
        return 0
    offset = datetime.timedelta(hours=int(hours or 0), minutes=int(minutes or 0)) * (-1 if sign == "-" else 1)
    return int((time - offset).timestamp()) * 1000 + int(((fraction or "") + "000")[:3])


def fixed_date(text: str, number: int) -> str:
    """The fixed date with the number, in the format of the date in the text."""
    date = FIRST_DATE + datetime.timedelta(days=number)
    if text.isdigit():
        return str(int(date.timestamp()) * (1 if SECONDS.fullmatch(text) else 1000))
    return date.strftime("%Y-%m-%d") + re.sub(r"\d", "0", text[10:])


def each_date(value, change, key: str = ""):
    """The value with every date in it changed, apart from the dates of the catalogue."""
    if isinstance(value, dict):
        return {inner_key: each_date(inner, change, inner_key) for inner_key, inner in value.items()}
    if isinstance(value, list):
        return [each_date(inner, change, key) for inner in value]
    if key in CATALOGUE_DATES or isinstance(value, bool) or not isinstance(value, (str, int)):
        return value
    text = str(value)
    for form in (DATE, MILLISECONDS) + ((SECONDS,) if DATE_KEY.fullmatch(key) else ()):
        text = form.sub(lambda match: change(match.group(0)), text)
    return int(text) if isinstance(value, int) else text


def fix_dates(value):
    """The value with fixed dates. The earliest date becomes the first of January 2020 and each later one the day after the one before, so that the dates keep
    their order and two dates that are the same stay the same."""
    times = set()
    each_date(value, lambda text: times.add(instant(text)) or text)
    numbers = {time: number for number, time in enumerate(sorted(times))}
    return each_date(value, lambda text: fixed_date(text, numbers[instant(text)]))


def sanitize(raw, items: int = 3, user_id: str | None = None, sanitizer: Sanitizer | None = None, of_account: bool = False):
    """The answer without text that names things and without anything of the account. A sanitizer that is given in is reused, so that the same text gets the
    same replacement in all the answers that go through it. [of_account] is for an answer that lists what the account saved, followed, made, played or was offered."""
    sanitizer = sanitizer or Sanitizer(items, user_id)
    sanitizer.prepare(raw, of_account)
    sanitizer.begin(of_account)
    return fix_dates(sanitizer.walk(raw))


def sanitize_exchange(exchange: dict, sanitizer: Sanitizer) -> dict:
    """A recorded exchange, which holds the request, the address, the status, the ETag and the answer, without anything of the account. The ETag is part of it,
    because TIDAL gives the time of the last change of a list as its ETag, and a checksum of the answer for the others."""
    result = dict(exchange)
    path = exchange["path"]
    of_account = OF_ACCOUNT.search(path) is not None
    sanitizer.prepare({key: value for key, value in exchange.items() if key != "body"})
    sanitizer.begin(of_account and OF_RECORDING.search(path) is None, next((total for name, total in LIST_TOTALS.items() if name in path), None))
    result["path"] = sanitizer.page(path)
    if exchange["request"] == TOKEN_REQUEST:
        result["body"] = sanitize_token_answer(exchange["body"])
    elif "body" in exchange:
        sanitizer.prepare(exchange["body"], of_account)
        result["body"] = sanitizer.walk(exchange["body"])
    if "etag" in exchange and not MILLISECONDS.search(exchange["etag"]):
        result["etag"] = sanitizer.made_up("etag", exchange["etag"])
    return fix_dates(result)


def sanitize_token_answer(raw):
    """The answer of the token address with the shape and nothing else. The tokens and the user are made up, and what the answer says about the person is the same
    for every account, because even the time at which an account was made names it. Only the time that a token lives stays. Under a key that is not known a flag is
    false, a number is zero and a text is null."""
    def shape(value, key=""):
        if key in TOKEN_FACTS:
            return TOKEN_FACTS[key]
        if isinstance(value, dict):
            return {inner_key: shape(inner, inner_key) for inner_key, inner in value.items()}
        if isinstance(value, list):
            return []
        if isinstance(value, bool):
            return False
        return 0 if isinstance(value, (int, float)) else None

    result = {}
    for key, value in raw.items():
        if key in TOKEN_KEPT:
            result[key] = TOKEN_KEPT[key]
        elif key == "expires_in" and isinstance(value, int) and not isinstance(value, bool):
            result[key] = value
        elif key in ("access_token", "refresh_token"):
            result[key] = "example-" + key.replace("_", "-")
        elif key in ("user_id", "userId"):
            result[key] = ACCOUNT_ID
        else:
            result[key] = shape(value, key)
            if key == "user" and isinstance(result[key], dict) and "userId" in result[key]:
                result[key]["userId"] = ACCOUNT_ID
    return result


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("raw")
    parser.add_argument("out")
    parser.add_argument("--items", type=int, default=3)
    parser.add_argument("--user-id", help="the user id of the account that the answer belongs to")
    parser.add_argument("--of-account", action="store_true", help="the answer lists what the account saved, followed, made, played or was offered, such as its home page")
    args = parser.parse_args(argv)
    with open(args.raw, encoding="utf-8") as handle:
        raw = json.load(handle)
    with open(args.out, "w", encoding="utf-8") as handle:
        json.dump(sanitize(raw, args.items, args.user_id, of_account=args.of_account), handle, indent=1, ensure_ascii=False)
        handle.write("\n")


if __name__ == "__main__":
    main(sys.argv[1:])
