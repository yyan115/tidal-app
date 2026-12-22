#!/usr/bin/env python3
"""Checks a release file of OpenTune on a device before it is published, with the real TIDAL login.

The release workflow only installs the new file over the previous release and checks that the app starts. This script goes further. It installs
the previous release, signs in, downloads a song and plays a song. Then it installs the new file over it without removing the data and checks
that the app is still signed in, that the downloaded song is still there, that a song plays, that one more song downloads, and that the app
logged no crash. The run needs the login of a TIDAL account, so it cannot run on GitHub. It runs on a computer of the owner with an emulator or
a device connected. The account is used to play and to download only. Nothing in it is saved, removed, followed or edited.

The login is read from the file that OPENTUNE_TEST_LOGIN names, with the email on line 1 and the password on line 2. The script types it into
the sign-in page of TIDAL and never prints it. When that page asks for a captcha or a robot check, the script stops and says so. It does not try
to get past such a check.

Everything on the screen is found by reading the screen of the device (uiautomator) and by the texts and descriptions that the app shows.
Playback is read from the media session of the device. The songs that the script downloads are removed from the download folder when it ends.

On success the script writes a record in a file that is named after the SHA-256 of the new file. A later step can read it before the release is
published. On a failure it prints the check that failed and the reason, and it writes no record.

The first step removes the app and all its data from the device. For that reason the script runs on an emulator only. It reads the properties
of the device, ro.boot.qemu and ro.kernel.qemu, and stops with exit code 2 before it changes anything when the device is not an emulator. The
flag --real-device allows a phone or tablet. The app, its library, its settings, its sign-in and its list of downloads on that device are then
removed first.

Usage: scripts/check_release_file.py [--real-device] [--certificate-file FILE] [--record-folder FOLDER] [--query TEXT] NEW_APK PREVIOUS_APK
Needs adb, apksigner of the Android build tools (found in PATH or in the Android SDK) and one emulator. ANDROID_SERIAL selects it when more than
one device is connected. The exit code is 0 when all checks passed, 1 when a check failed, 2 when the run could not start, and 3 when the
sign-in page of TIDAL asked for a captcha or a robot check.
"""
import argparse
import datetime
import hashlib
import json
import os
import pathlib
import re
import shlex
import subprocess
import sys
import time
import xml.etree.ElementTree as ElementTree
from contextlib import contextmanager
from dataclasses import dataclass

import app_file_blocks

ROOT = pathlib.Path(__file__).resolve().parent.parent
PACKAGE = "io.github.yyan115.opentune"
LOGIN_VARIABLE = "OPENTUNE_TEST_LOGIN"
DEFAULT_CERTIFICATE = ROOT / ".github" / "signing-certificate.sha256"
DEFAULT_RECORDS = pathlib.Path.home() / ".local" / "state" / "opentune" / "release-checks"
DEFAULT_DOWNLOADS = "/sdcard/Music/OpenTune"
# The checks of a run, in order. A record lists the ones that passed. scripts/release.py accepts a record only when it lists all of them.
CHECK_SIGNED = "the new file is signed with the release certificate"
CHECK_BLOCKS = "the new file holds no block beside its signatures"
CHECK_PREVIOUS_SIGN_IN = "the previous version signs in and its library loads"
CHECK_PREVIOUS_DOWNLOAD = "the previous version downloads a song"
CHECK_PREVIOUS_PLAYS = "the previous version plays a song"
CHECK_INSTALL = "the new file installs over the previous version without removing data"
CHECK_STILL_SIGNED_IN = "the app is still signed in"
CHECK_DOWNLOAD_KEPT = "the downloaded song is still there"
CHECK_PLAYS = "a song plays and its position moves forward"
CHECK_DOWNLOADS = "one more song downloads and its file exists"
CHECK_NO_CRASH = "the app logged no crash and its process is alive"
CHECKS = (
    CHECK_SIGNED, CHECK_BLOCKS, CHECK_PREVIOUS_SIGN_IN, CHECK_PREVIOUS_DOWNLOAD, CHECK_PREVIOUS_PLAYS, CHECK_INSTALL,
    CHECK_STILL_SIGNED_IN, CHECK_DOWNLOAD_KEPT, CHECK_PLAYS, CHECK_DOWNLOADS, CHECK_NO_CRASH,
)
DEFAULT_QUERY = "Daft Punk Get Lucky"

# Seconds that the script waits for each kind of event.
SCREEN_WAIT = 30
SIGN_IN_WAIT = 240
EMPTY_PAGE_WAIT = 25
SEARCH_WAIT = 60
PLAY_WAIT = 90
DOWNLOAD_WAIT = 300
MINIMUM_PROGRESS_MS = 2000
MINIMUM_DOWNLOAD_BYTES = 100_000

# Texts of a sign-in page that stops a person as well. The script reports them and does not go on.
BLOCKED = re.compile(
    r"captcha|not a robot|robot check|verify (that )?you(?:'re| are) (a )?human|human verification|you have been blocked|access denied"
    r"|checking your browser|security check|unusual activity|just a moment",
    re.IGNORECASE,
)

# Everything that the script must never print.
SECRETS: list[str] = []


class CheckFailed(Exception):
    """A check of the release file failed. [check] names it and is set by the step that was running."""

    def __init__(self, reason: str, check: str | None = None):
        super().__init__(reason)
        self.reason = reason
        self.check = check


class Blocked(Exception):
    """The sign-in page of TIDAL asked for a captcha or a robot check."""


class SetupError(Exception):
    """The run could not start or the device did not answer."""


def scrub(text: str) -> str:
    """The text without any of the secrets."""
    for secret in SECRETS:
        if secret:
            text = text.replace(secret, "***")
    return text


def say(message: str) -> None:
    print(scrub(message), flush=True)


# --- The signing certificate -----------------------------------------------------------------------------------------------------------------


def sha256_of_file(path: pathlib.Path) -> str:
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for block in iter(lambda: handle.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def normalize_fingerprint(text: str) -> str:
    """A SHA-256 fingerprint in lower case without separators."""
    return re.sub(r"[^0-9a-f]", "", text.lower())


def compare_certificate(apksigner_output: str, expected: str) -> str:
    """The digest of the certificate, when it is the only one in the file and equals [expected]. Otherwise a CheckFailed."""
    expected = normalize_fingerprint(expected)
    if len(expected) != 64:
        raise CheckFailed("the file with the expected certificate fingerprint does not hold a SHA-256 value")
    digests = {digest.lower() for digest in re.findall(r"certificate SHA-256 digest: ([0-9a-fA-F]{64})", apksigner_output)}
    if not digests:
        raise CheckFailed("apksigner printed no signing certificate for the file")
    if digests != {expected}:
        raise CheckFailed(f"the signing certificate is {', '.join(sorted(digests))}, expected {expected}")
    return expected


def find_apksigner() -> str:
    """The path of apksigner: from APKSIGNER, from PATH, or the newest one of the Android SDK."""
    configured = os.environ.get("APKSIGNER")
    if configured:
        return configured
    for folder in os.environ.get("PATH", "").split(os.pathsep):
        candidate = pathlib.Path(folder) / "apksigner"
        if folder and candidate.is_file() and os.access(candidate, os.X_OK):
            return str(candidate)
    sdks = [os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT"), str(pathlib.Path.home() / "Android" / "Sdk")]
    found = []
    for sdk in filter(None, sdks):
        found += [path for path in (pathlib.Path(sdk) / "build-tools").glob("*/apksigner") if path.is_file()]
    if not found:
        raise SetupError("apksigner was not found. Put the build tools of the Android SDK in PATH or set APKSIGNER.")
    return str(max(found, key=lambda path: [int(part) if part.isdigit() else 0 for part in re.split(r"[.-]", path.parent.name)]))


def check_certificate(apk: pathlib.Path, expected: str) -> str:
    """Checks that the signature of [apk] is valid and that its certificate is the expected one. Returns the digest of the certificate."""
    try:
        result = subprocess.run([find_apksigner(), "verify", "--print-certs", str(apk)], capture_output=True, text=True, timeout=120)
    except subprocess.TimeoutExpired:
        raise SetupError("apksigner did not finish within 120 s") from None
    if result.returncode != 0:
        raise CheckFailed(f"apksigner does not accept the signature of the file: {(result.stdout + result.stderr).strip()[-300:]}")
    return compare_certificate(result.stdout, expected)


def check_blocks(apk: pathlib.Path) -> None:
    """Checks that [apk] holds its signatures and nothing beside them, such as the encrypted list of its libraries (scripts/app_file_blocks.py)."""
    try:
        others = app_file_blocks.other_blocks(apk)
    except app_file_blocks.Unreadable as error:
        raise CheckFailed(str(error)) from None
    if others:
        raise CheckFailed(f"the file also holds {'; '.join(others)}")


# --- The screen ------------------------------------------------------------------------------------------------------------------------------


@dataclass(frozen=True)
class Node:
    """One element of the screen, as uiautomator lists it."""

    text: str
    desc: str
    resource_id: str
    cls: str
    clickable: bool
    enabled: bool
    password: bool
    bounds: tuple[int, int, int, int]

    @property
    def label(self) -> str:
        return self.text or self.desc

    @property
    def center(self) -> tuple[int, int]:
        left, top, right, bottom = self.bounds
        return (left + right) // 2, (top + bottom) // 2

    @property
    def bottom(self) -> int:
        return self.bounds[3]


def parse_screen(dump: str) -> list[Node]:
    """The elements of an uiautomator dump, in screen order."""
    start, end = dump.find("<?xml"), dump.rfind("</hierarchy>")
    if start < 0 or end < 0:
        raise ValueError("the output holds no screen dump")
    root = ElementTree.fromstring(dump[start : end + len("</hierarchy>")])
    nodes = []
    for element in root.iter("node"):
        match = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", element.get("bounds", ""))
        if not match:
            continue
        nodes.append(
            Node(
                text=element.get("text", ""),
                desc=element.get("content-desc", ""),
                resource_id=element.get("resource-id", "").split("/")[-1],
                cls=element.get("class", ""),
                clickable=element.get("clickable") == "true",
                enabled=element.get("enabled", "true") == "true",
                password=element.get("password") == "true",
                bounds=tuple(int(part) for part in match.groups()),
            )
        )
    return nodes


def labelled(nodes: list[Node], pattern: str) -> list[Node]:
    """The elements whose text or description is [pattern] as a whole."""
    expression = re.compile(pattern, re.DOTALL)
    return [node for node in nodes if node.label and expression.fullmatch(node.label)]


def first(nodes: list[Node], pattern: str) -> Node | None:
    found = labelled(nodes, pattern)
    return found[0] if found else None


def bottom_most(nodes: list[Node], pattern: str) -> Node | None:
    """The lowest element on the screen with this label. The tabs of the app are the lowest elements, below the page titles of the same name."""
    found = labelled(nodes, pattern)
    return max(found, key=lambda node: node.bottom) if found else None


def in_browser(nodes: list[Node]) -> bool:
    return any(node.resource_id in ("url_bar", "title_bar") for node in nodes)


def has_tabs(nodes: list[Node]) -> bool:
    """True when the four tabs of the app are on the screen, which is the case after the sign-in."""
    return not in_browser(nodes) and all(bottom_most(nodes, re.escape(tab)) for tab in ("Home", "Search", "Library", "On device"))


def visible_labels(nodes: list[Node], limit: int = 14) -> str:
    """A short list of what the screen shows, for the message of a failure."""
    labels = []
    for node in nodes:
        if node.label and node.label not in labels and not node.password and node.resource_id not in ("email", "password"):
            labels.append(node.label if len(node.label) <= 60 else node.label[:57] + "...")
    return "; ".join(labels[:limit]) or "nothing readable"


def dialog_button(nodes: list[Node]) -> Node | None:
    """The button that closes a dialog or a screen that stands between the script and the page that it wants."""
    if first(nodes, "Update available") and first(nodes, "OpenTune [0-9.]+ is available"):
        return first(nodes, "Later")
    if any(node.resource_id == "permission_message" and "notifications" in node.text for node in nodes):
        return next((node for node in nodes if node.resource_id == "permission_allow_button"), None)
    once = next((node for node in nodes if node.resource_id == "button_once"), None)
    if first(nodes, "Open with OpenTune"):
        return once
    if first(nodes, "Open with") and once is not None:
        # The list of apps without a preferred one: the release app is chosen first, then the button for one time is enabled.
        if once.enabled:
            return once
        return next((node for node in nodes if node.resource_id == "text1" and node.text == "OpenTune"), None)
    if first(nodes, "OpenTune requires the following permissions."):
        return first(nodes, "Continue")
    return None


BROWSER_IDS = {"close_button", "custom_tabs_minimize_button", "security_button", "title_bar", "url_bar", "menu_button"}


def web_content_empty(nodes: list[Node]) -> bool:
    """True when Chrome shows a page but gives uiautomator nothing of it. Chrome sometimes does not expose a page that it has just opened."""
    if not in_browser(nodes):
        return False
    return not any(
        node.label and node.resource_id not in BROWSER_IDS and not node.cls.endswith("WebView")
        and node.desc not in ("Web View", "Customize and control Google Chrome")
        for node in nodes
    )


def blocked_message(nodes: list[Node]) -> str | None:
    """The text of the sign-in page that shows a captcha or a robot check, or None."""
    if not in_browser(nodes):
        return None
    for node in nodes:
        if node.label and BLOCKED.search(node.label):
            return node.label if len(node.label) <= 120 else node.label[:117] + "..."
    return None


def login_action(nodes: list[Node]) -> tuple[str, Node] | None:
    """The next step on a page of the TIDAL sign-in: ('type-password', field), ('type-email', field) or ('tap', button). None when the page
    needs nothing. A session that Chrome holds from an earlier sign-in only asks to continue."""
    password = next((node for node in nodes if node.password or node.resource_id == "password"), None)
    email = next((node for node in nodes if node.resource_id == "email"), None)

    def button(pattern: str) -> Node | None:
        return next((node for node in labelled(nodes, pattern) if node.clickable and node.enabled), None)

    if password is not None:
        if not password.text:
            return "type-password", password
        found = button("Log In")
        return ("tap", found) if found else None
    if email is not None:
        if not email.text:
            return "type-email", email
        found = button("Continue")
        return ("tap", found) if found else None
    found = button("Yes, continue")
    return ("tap", found) if found else None


# --- Playback and files ----------------------------------------------------------------------------------------------------------------------


@dataclass(frozen=True)
class Session:
    """A media session of the device, as 'dumpsys media_session' lists it."""

    state: str
    position: int
    updated: int
    description: str


def parse_media_sessions(dump: str, package: str) -> list[Session]:
    """The media sessions of [package] in the output of 'dumpsys media_session'."""
    sessions: list[Session] = []
    owner, state, description = None, None, ""

    def close() -> None:
        if owner == package and state:
            sessions.append(Session(state[0], int(state[1]), int(state[2]), description))

    for line in dump.splitlines():
        stripped = line.strip()
        if stripped.startswith("package="):
            close()
            owner, state, description = stripped[len("package=") :], None, ""
        elif stripped.startswith("state=PlaybackState"):
            match = re.search(r"state=([A-Z_]+)\(\d+\), position=(\d+),.*?updated=(\d+)", stripped)
            state = (match.group(1), match.group(2), match.group(3)) if match else None
        elif stripped.startswith("metadata:"):
            match = re.search(r"description=(.*)", stripped)
            description = match.group(1) if match else ""
    close()
    return sessions


def parse_file_list(output: str) -> dict[str, tuple[int, int]]:
    """The files that 'stat -c %s|%Y|%n' printed, as {name: (size, modified)}. Hidden files are left out."""
    files = {}
    for line in output.splitlines():
        parts = line.rstrip("\r").split("|", 2)
        if len(parts) == 3 and parts[0].isdigit() and parts[1].isdigit():
            name = parts[2].rsplit("/", 1)[-1]
            if not name.startswith("."):
                files[name] = (int(parts[0]), int(parts[1]))
    return files


def changed_files(before: dict[str, tuple[int, int]], after: dict[str, tuple[int, int]]) -> dict[str, tuple[int, int]]:
    """The files that are new or were written again."""
    return {name: value for name, value in after.items() if before.get(name) != value}


def pick_track(titles: list[str], avoid: set[str], existing: set[str]) -> str | None:
    """The first title that was not used in this run and that has no file in the download folder yet."""
    names = [name.lower() for name in existing]
    for title in titles:
        if title not in avoid and not any(title.lower() in name for name in names):
            return title
    return None


def row_is_offline(nodes: list[Node], title: str) -> bool:
    """True when the row of the track [title] in the list shows that the track is available offline."""
    row = first(nodes, re.escape(title))
    if row is None:
        return False
    return any(node.desc == "Available offline" and row.bounds[1] <= node.bounds[1] <= row.bounds[3] + 150 for node in nodes)


def crash_lines(log: str, package: str) -> list[str]:
    """The lines of a crash log that say that [package] crashed."""
    return [line for line in log.splitlines() if re.search(rf"(Process|Cmdline): {re.escape(package)}(?![\w.])", line)]


def text_chunks(text: str) -> list[str]:
    """The text in pieces for 'input text'. That command turns %s into a space, so a % before an s is sent alone."""
    pieces = re.split(r"%(?=s)", text)
    chunks: list[str] = []
    for index, piece in enumerate(pieces):
        if index:
            chunks.append("%")
        if piece:
            chunks.append(piece)
    return chunks


def read_login(path: pathlib.Path) -> tuple[str, str]:
    """The email on line 1 and the password on line 2 of the login file."""
    try:
        lines = path.read_text(encoding="utf-8").splitlines()
    except OSError:
        raise SetupError(f"the file that {LOGIN_VARIABLE} names cannot be read") from None
    if len(lines) < 2 or not lines[0].strip() or not lines[1].strip():
        raise SetupError(f"the file that {LOGIN_VARIABLE} names must hold the email on line 1 and the password on line 2")
    return lines[0].strip(), lines[1].strip()


def write_record(folder: pathlib.Path, record: dict) -> pathlib.Path:
    """Writes the record of a successful check in a file that is named after the SHA-256 of the new file."""
    folder.mkdir(parents=True, exist_ok=True)
    target = folder / f"{record['sha256']}.json"
    temporary = target.with_suffix(".tmp")
    temporary.write_text(json.dumps(record, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    temporary.replace(target)
    return target


# --- The device ------------------------------------------------------------------------------------------------------------------------------


class Device:
    """One emulator or device that adb talks to."""

    def __init__(self) -> None:
        self.downloads = DEFAULT_DOWNLOADS

    def adb(self, *args: str, timeout: int = 60, check: bool = True) -> str:
        try:
            result = subprocess.run(["adb", *args], capture_output=True, timeout=timeout)
        except FileNotFoundError:
            raise SetupError("adb was not found in PATH") from None
        except subprocess.TimeoutExpired:
            raise SetupError(f"adb {args[0]} did not answer within {timeout} s") from None
        output = (result.stdout + result.stderr).decode("utf-8", "replace").replace("\r\n", "\n")
        if check and result.returncode != 0:
            raise SetupError(f"adb {args[0]} failed: {output.strip()[-300:]}")
        return output

    def shell(self, command: str, timeout: int = 60, check: bool = True) -> str:
        return self.adb("shell", command, timeout=timeout, check=check)

    # Setup and information

    def require_device(self) -> None:
        state = self.adb("get-state", check=False).strip()
        if state != "device":
            raise SetupError("no device is connected. Start an emulator, or set ANDROID_SERIAL when more than one device is connected.")

    def is_emulator(self) -> bool:
        """True when the device says that it is an emulator. The serial name does not decide, the properties of the system do."""
        return any(self.shell(f"getprop {name}").strip() == "1" for name in ("ro.boot.qemu", "ro.kernel.qemu"))

    def describe(self) -> dict:
        def prop(name: str) -> str:
            return self.shell(f"getprop {name}").strip()

        return {
            "model": prop("ro.product.model"),
            "android": prop("ro.build.version.release"),
            "sdk": prop("ro.build.version.sdk"),
            "serial": self.adb("get-serialno").strip(),
        }

    def version_name(self) -> str:
        match = re.search(r"versionName=(\S+)", self.shell(f"dumpsys package {PACKAGE}"))
        if not match:
            raise CheckFailed("the app is not installed, or dumpsys does not show its version")
        return match.group(1)

    def uninstall(self) -> None:
        self.adb("uninstall", PACKAGE, check=False, timeout=120)

    def install(self, apk: pathlib.Path) -> None:
        output = self.adb("install", "-r", str(apk), timeout=300, check=False)
        if "Success" not in output:
            raise CheckFailed(f"adb could not install {apk.name}: {output.strip()[-300:]}")

    def start_app(self) -> None:
        self.shell(f"monkey -p {PACKAGE} -c android.intent.category.LAUNCHER 1")

    def stop_app(self) -> None:
        self.shell(f"am force-stop {PACKAGE}")

    def pidof(self) -> str:
        return self.shell(f"pidof {PACKAGE}", check=False).strip()

    # The screen

    def screen(self) -> list[Node]:
        for attempt in range(4):
            output = self.adb("exec-out", "uiautomator", "dump", "/dev/stdout", check=False, timeout=45)
            try:
                return parse_screen(output)
            except (ValueError, ElementTree.ParseError):
                time.sleep(1 + attempt)
        raise SetupError("uiautomator did not give a dump of the screen")

    def tap(self, node: Node) -> None:
        x, y = node.center
        self.shell(f"input tap {x} {y}")

    def key(self, code: str) -> None:
        self.shell(f"input keyevent {code}")

    def type_text(self, text: str) -> None:
        if not text.isascii():
            raise CheckFailed("the text to type holds characters that adb cannot type")
        for chunk in text_chunks(text):
            self.shell("input text " + shlex.quote(chunk.replace(" ", "%s")))

    def swipe_up(self) -> None:
        size = re.search(r"(\d+)x(\d+)", self.shell("wm size"))
        width, height = (int(size.group(1)), int(size.group(2))) if size else (1080, 2400)
        self.shell(f"input swipe {width // 2} {int(height * 0.7)} {width // 2} {int(height * 0.3)} 300")

    # Waiting

    def wait(self, what: str, seconds: int, probe):
        """Reads the screen until [probe] returns something. Dialogs between the app and the wanted page are closed on the way."""
        deadline = time.monotonic() + seconds
        while True:
            nodes = self.screen()
            found = probe(nodes)
            if found:
                return found
            message = blocked_message(nodes)
            if message:
                raise Blocked(f"the TIDAL sign-in page asks for a check that a person has to pass ({message}).")
            button = dialog_button(nodes)
            if button is not None:
                self.tap(button)
                time.sleep(2)
                continue
            if time.monotonic() > deadline:
                raise CheckFailed(f"{what} did not appear within {seconds} s. The screen shows: {visible_labels(nodes)}")
            time.sleep(1)

    def close_dialogs(self) -> None:
        """Closes a dialog that stands over the app during a wait that reads no screen otherwise."""
        button = dialog_button(self.screen())
        if button is not None:
            self.tap(button)

    def open_tab(self, name: str) -> None:
        node = self.wait(f"the tab {name}", SCREEN_WAIT, lambda nodes: bottom_most(nodes, re.escape(name)) if has_tabs(nodes) else None)
        self.tap(node)
        time.sleep(1.5)

    # Sign-in

    def sign_in(self, email: str, password: str) -> None:
        """Opens the sign-in of the app, goes through the TIDAL page in Chrome and waits until the app shows its tabs."""
        self.start_app()
        deadline = time.monotonic() + SIGN_IN_WAIT
        recent: dict[str, float] = {}
        empty_since: float | None = None

        def due(key: str, seconds: float) -> bool:
            """True when [key] was not done during the last [seconds]."""
            if time.monotonic() - recent.get(key, -1e9) < seconds:
                return False
            recent[key] = time.monotonic()
            return True

        while True:
            nodes = self.screen()
            if has_tabs(nodes):
                return
            message = blocked_message(nodes)
            if message:
                raise Blocked(f"the TIDAL sign-in page asks for a check that a person has to pass ({message}).")
            button = dialog_button(nodes)
            if button is not None:
                self.tap(button)
            elif in_browser(nodes) and web_content_empty(nodes):
                # The page is open but Chrome gives no content of it. The tab is closed after a while and the sign-in is opened again.
                empty_since = empty_since or time.monotonic()
                close = next((node for node in nodes if node.resource_id == "close_button"), None)
                if close is not None and time.monotonic() - empty_since > EMPTY_PAGE_WAIT and due("close tab", EMPTY_PAGE_WAIT):
                    self.tap(close)
            elif in_browser(nodes):
                empty_since = None
                action = login_action(nodes)
                if action and action[0] == "type-email" and due("email", 20):
                    self.tap(action[1])
                    self.type_text(email)
                elif action and action[0] == "type-password" and due("password", 20):
                    self.tap(action[1])
                    self.type_text(password)
                elif action and action[0] == "tap" and due("tap " + action[1].label, 6):
                    self.tap(action[1])
            else:
                empty_since = None
                welcome = first(nodes, "Sign in to TIDAL")
                if welcome is not None and due("welcome", 30):
                    self.tap(welcome)
            if time.monotonic() > deadline:
                reason = " Chrome shows the sign-in page but gives no content of it to uiautomator." if web_content_empty(nodes) else ""
                raise CheckFailed(f"the app did not finish the sign-in within {SIGN_IN_WAIT} s.{reason} The screen shows: {visible_labels(nodes)}")
            time.sleep(2)

    def wait_for_library(self) -> None:
        """Opens the library and waits until it shows its tracks, or says that it has none."""
        self.open_tab("Library")
        self.wait("the library", SCREEN_WAIT * 2, lambda nodes: first(nodes, r"\d+ tracks?") or first(nodes, "Save tracks from the player.*"))

    def check_signed_in(self) -> None:
        """Opens the settings of the app and checks that its account is connected to TIDAL."""
        self.tap(self.wait("the settings button", SCREEN_WAIT, lambda nodes: first(nodes, "Settings")))
        try:
            self.wait("the text 'Connected to TIDAL' in the settings", 20, lambda nodes: first(nodes, "Connected to TIDAL"))
        finally:
            back = first(self.screen(), "Back")
            if back is not None:
                self.tap(back)
                time.sleep(1)

    # Search, playback and downloads

    def search_tracks(self, query: str) -> list[str]:
        """Searches TIDAL for [query] and returns the titles on the Tracks tab of the result, from the top."""
        self.open_tab("Search")
        field = self.wait("the search field", SCREEN_WAIT, lambda nodes: first(nodes, "Clear search") or first(nodes, "Tracks, albums, artists"))
        if field.label == "Clear search":
            self.tap(field)
            field = self.wait("the empty search field", SCREEN_WAIT, lambda nodes: first(nodes, "Tracks, albums, artists"))
        self.tap(field)
        time.sleep(1)
        self.type_text(query)
        self.key("66")
        tab = self.wait(f"the results for {query!r}", SEARCH_WAIT, lambda nodes: first(nodes, "Tracks") if first(nodes, "Albums") else None)
        self.tap(tab)
        time.sleep(2)
        found = self.wait(f"tracks for {query!r}", SEARCH_WAIT, lambda nodes: [n for n in nodes if n.desc.startswith("Options for ")])
        titles: list[str] = []
        for node in found:
            title = node.desc[len("Options for ") :]
            if title not in titles:
                titles.append(title)
        return titles

    def verify_playing(self, title: str) -> None:
        """Checks in the media session of the app that [title] plays and that its position moves forward."""
        deadline = time.monotonic() + PLAY_WAIT
        start = None
        last = "the app has no media session"
        while time.monotonic() < deadline:
            sessions = parse_media_sessions(self.shell("dumpsys media_session"), PACKAGE)
            playing = [s for s in sessions if s.state == "PLAYING" and title in s.description]
            if playing:
                if start is None:
                    start = playing[0].position
                elif playing[0].position - start >= MINIMUM_PROGRESS_MS:
                    return
                last = f"the position is {playing[0].position} ms and does not move forward"
            elif sessions:
                last = "the media session shows " + ", ".join(f"{s.state} ({s.description})" for s in sessions)
            self.close_dialogs()
            time.sleep(2)
        raise CheckFailed(f"{title!r} does not play: {last}")

    def play_first_track(self, query: str) -> str:
        titles = self.search_tracks(query)
        if not titles:
            raise CheckFailed(f"the search for {query!r} lists no track")
        title = titles[0]
        row = first(self.screen(), re.escape(title))
        if row is None:
            raise CheckFailed(f"the track {title!r} left the screen before it could be played")
        self.tap(row)
        self.verify_playing(title)
        return title

    def list_downloads(self) -> dict[str, tuple[int, int]]:
        output = self.shell(f"find {shlex.quote(self.downloads)} -maxdepth 1 -type f -exec stat -c '%s|%Y|%n' {{}} +", check=False)
        return parse_file_list(output)

    def wait_for_download_file(self, before: dict[str, tuple[int, int]], title: str) -> tuple[str, int]:
        """Waits until one file of the download folder is new and has stopped growing. Returns its name and size."""
        deadline = time.monotonic() + DOWNLOAD_WAIT
        sizes: dict[str, list[int]] = {}
        while time.monotonic() < deadline:
            for name, value in changed_files(before, self.list_downloads()).items():
                history = sizes.setdefault(name, [])
                history.append(value[0])
                if len(history) >= 3 and len(set(history[-3:])) == 1 and value[0] >= MINIMUM_DOWNLOAD_BYTES:
                    return name, value[0]
            self.close_dialogs()
            time.sleep(2)
        raise CheckFailed(f"the download of {title!r} made no finished file in {self.downloads} within {DOWNLOAD_WAIT} s")

    def download_track(self, query: str, avoid: set[str]) -> tuple[str, str, int]:
        """Downloads one song of the search result. Returns its title, the name of its file and the size of the file."""
        titles = self.search_tracks(query)
        before = self.list_downloads()
        title = pick_track(titles, avoid, set(before))
        if title is None:
            raise CheckFailed(f"the search for {query!r} lists no track that is not downloaded yet")
        self.tap(self.wait("the options of the track", SCREEN_WAIT, lambda nodes: first(nodes, re.escape("Options for " + title))))
        self.tap(self.wait("the Download entry of the track menu", SCREEN_WAIT, lambda nodes: first(nodes, "Download")))
        name, size = self.wait_for_download_file(before, title)
        return title, name, size

    def check_offline_row(self, title: str) -> None:
        """Opens the list of the tracks on the device and checks that [title] is in it and marked as available offline."""
        self.open_tab("On device")
        self.wait("the list of tracks on the device", SCREEN_WAIT, lambda nodes: first(nodes, r"\d+ tracks?"))
        for _ in range(6):
            if row_is_offline(self.screen(), title):
                return
            self.swipe_up()
            time.sleep(1)
        raise CheckFailed(f"{title!r} is not in the list of tracks on the device, or it is not marked as available offline")

    # The log

    def crash_log(self) -> list[str]:
        return crash_lines(self.adb("logcat", "-d", "-b", "crash", check=False, timeout=120), PACKAGE)

    def anr_count(self) -> int:
        return len(re.findall(rf"ANR in {re.escape(PACKAGE)}(?![\w.])", self.adb("logcat", "-d", "-b", "all", check=False, timeout=120)))


# --- The run ---------------------------------------------------------------------------------------------------------------------------------


@contextmanager
def step(passed: list[str], name: str):
    """Runs one check. A failure inside it is named after the check, and a success is listed."""
    say(f"Check: {name}")
    try:
        yield
    except CheckFailed as error:
        if error.check is None:
            error.check = name
        raise
    passed.append(name)
    say(f"  passed: {name}")


def run(args: argparse.Namespace, email: str, password: str) -> pathlib.Path:
    new_apk, previous_apk = pathlib.Path(args.new_apk), pathlib.Path(args.previous_apk)
    for path in (new_apk, previous_apk):
        if not path.is_file():
            raise SetupError(f"the file {path} does not exist")
    try:
        expected = pathlib.Path(args.certificate_file).read_text(encoding="utf-8")
    except OSError:
        raise SetupError(f"the certificate fingerprint file {args.certificate_file} cannot be read") from None

    device = Device()
    device.require_device()
    if not args.real_device and not device.is_emulator():
        raise SetupError(
            "the device is not an emulator, and this check first removes the app and all its data from the device. Nothing was changed. "
            "Use an emulator, or add --real-device to remove the app and its data from this device."
        )
    sha256 = sha256_of_file(new_apk)
    passed: list[str] = []
    created: list[str] = []
    say(f"New file: {new_apk.name}, SHA-256 {sha256}")

    try:
        with step(passed, CHECK_SIGNED):
            say(f"  certificate {check_certificate(new_apk, expected)}")

        with step(passed, CHECK_BLOCKS):
            check_blocks(new_apk)

        info = device.describe()
        say(f"Device: {info['model']}, Android {info['android']} (API {info['sdk']}), {info['serial']}")

        with step(passed, CHECK_PREVIOUS_SIGN_IN):
            device.uninstall()
            device.install(previous_apk)
            previous_version = device.version_name()
            say(f"  previous version {previous_version}")
            device.sign_in(email, password)
            device.wait_for_library()
            device.check_signed_in()

        with step(passed, CHECK_PREVIOUS_DOWNLOAD):
            title, file_name, size = device.download_track(args.query, set())
            created.append(file_name)
            device.check_offline_row(title)
            say(f"  downloaded {title!r} as {file_name!r}, {size} bytes")

        with step(passed, CHECK_PREVIOUS_PLAYS):
            say(f"  played {device.play_first_track(args.query)!r}")
            time.sleep(3)

        with step(passed, CHECK_INSTALL):
            device.stop_app()
            device.adb("logcat", "-b", "all", "-c", check=False)
            crashes_before, anrs_before = len(device.crash_log()), device.anr_count()
            device.install(new_apk)
            new_version = device.version_name()
            say(f"  installed {new_version} over {previous_version}")
            device.start_app()
            time.sleep(8)

        with step(passed, CHECK_STILL_SIGNED_IN):
            device.wait("the tabs of the app", SCREEN_WAIT * 2, has_tabs)
            device.check_signed_in()

        with step(passed, CHECK_DOWNLOAD_KEPT):
            now = device.list_downloads().get(file_name)
            if now is None or now[0] != size:
                raise CheckFailed(f"the file {file_name!r} is missing or changed in {device.downloads}")
            device.check_offline_row(title)

        with step(passed, CHECK_PLAYS):
            say(f"  played {device.play_first_track(args.query)!r}")

        with step(passed, CHECK_DOWNLOADS):
            title2, file_name2, size2 = device.download_track(args.query, {title})
            created.append(file_name2)
            device.check_offline_row(title2)
            say(f"  downloaded {title2!r} as {file_name2!r}, {size2} bytes")

        with step(passed, CHECK_NO_CRASH):
            if not device.pidof():
                raise CheckFailed("the app is not running")
            crashes = device.crash_log()
            if len(crashes) > crashes_before:
                raise CheckFailed("the crash log holds a crash of the app: " + " | ".join(crashes[-3:]))
            if device.anr_count() > anrs_before:
                raise CheckFailed("the app did not respond (ANR)")

        record = {
            "file": new_apk.name,
            "sha256": sha256,
            "date": datetime.datetime.now(datetime.timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z"),
            "newVersion": new_version,
            "previousVersion": previous_version,
            "previousFile": previous_apk.name,
            "previousSha256": sha256_of_file(previous_apk),
            "device": info,
            "checks": passed,
        }
        return write_record(pathlib.Path(args.record_folder), record)
    finally:
        # Playback stops, and the songs of this run leave the download folder.
        try:
            device.key("KEYCODE_MEDIA_PAUSE")
            for name in created:
                device.shell(f"rm -f {shlex.quote(device.downloads + '/' + name)}", check=False)
        except SetupError:
            pass


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description="Checks a release file of OpenTune on a device before it is published.")
    parser.add_argument("new_apk", metavar="NEW_APK")
    parser.add_argument("previous_apk", metavar="PREVIOUS_APK")
    parser.add_argument(
        "--real-device",
        action="store_true",
        help="allow a device that is not an emulator. The app and all its data on that device (library, settings, sign-in, downloads) are removed first",
    )
    parser.add_argument("--certificate-file", default=str(DEFAULT_CERTIFICATE), help="file with the expected SHA-256 of the signing certificate")
    parser.add_argument("--record-folder", default=str(DEFAULT_RECORDS), help="folder for the record of a successful check")
    parser.add_argument("--query", default=DEFAULT_QUERY, help="search text whose first tracks are played and downloaded")
    args = parser.parse_args(argv)

    login_file = os.environ.get(LOGIN_VARIABLE)
    if not login_file:
        print(f"{LOGIN_VARIABLE} must name the file with the TIDAL login: the email on line 1 and the password on line 2.", file=sys.stderr)
        return 2
    try:
        email, password = read_login(pathlib.Path(login_file))
        SECRETS.extend([email, password])
        record = run(args, email, password)
    except Blocked as error:
        print(scrub(f"Stopped: {error} The script does not try to get past it. No record was written."), file=sys.stderr)
        return 3
    except CheckFailed as error:
        print(scrub(f"FAILED: {error.check or 'a check'}\n  {error.reason}\nNo record was written."), file=sys.stderr)
        return 1
    except SetupError as error:
        print(scrub(f"The run could not go on: {error}"), file=sys.stderr)
        return 2
    say(f"All checks passed. Record: {record}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
