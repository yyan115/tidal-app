#!/usr/bin/env python3
"""Release helpers used by the Release workflow.

    release.py prepare VERSION   Update VERSION, CHANGELOG.md and the F-Droid changelog.
    release.py verify VERSION    Check that a merged release pull request prepared VERSION.
    release.py notes VERSION     Print the description of the GitHub release of VERSION: the greeting and the changelog entry.
    release.py checked VERSION [--file APK] [--records FOLDER]
                                 Check that the app file of the release vVERSION passed scripts/check_release_file.py. Only reads.

The command "checked" takes the SHA-256 of opentune-VERSION.apk from the local file APK, or else from the file SHA256SUMS of the release on
GitHub, which may be a draft. It then reads the record of that SHA-256 in FOLDER (by default the folder that check_release_file.py writes to).
The record counts only when it names the same file and the same version and lists every check of check_release_file.py as passed. The exit
code is 0 when the file is checked, 1 when it is not, and 2 when the file or SHA256SUMS cannot be read.
"""

import argparse
import datetime
import hashlib
import json
import pathlib
import re
import subprocess
import sys
import tempfile

import check_release_file

VERSION_PATTERN = re.compile(r"^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$")
UNRELEASED = "## [Unreleased]"
FASTLANE_LIMIT = 500
REPOSITORY = "yyan115/tidal-app"
# The records of passed device checks are written by check_release_file.py. Both scripts use the same folder and the same list of checks.
DEFAULT_RECORDS = check_release_file.DEFAULT_RECORDS
# The first lines of the description of every release on GitHub. They ask for issues and for a star, and they thank the people who use the app.
GREETING = ("Please open an issue at https://github.com/yyan115/tidal-app/issues if you find a problem or have feedback. "
            "If you like OpenTune or find it helpful, please consider starring the repository. Thank you all for the support!")


class ReleaseError(Exception):
    pass


class Unreadable(ReleaseError):
    """The file of the release, or its SHA256SUMS, cannot be read."""


class NotChecked(ReleaseError):
    """The app file of the release has no valid record of a device check."""


def parse_version(text: str) -> tuple[int, int, int]:
    match = VERSION_PATTERN.match(text.strip())
    if not match:
        raise ReleaseError(f"'{text}' is not a version in the form MAJOR.MINOR.PATCH.")
    parts = tuple(int(part) for part in match.groups())
    if any(part > 999 for part in parts):
        raise ReleaseError("Each version component must be 999 or lower.")
    return parts  # type: ignore[return-value]


def version_code(version: str) -> int:
    major, minor, patch = parse_version(version)
    return major * 1_000_000 + minor * 1_000 + patch


def split_unreleased(changelog: str) -> tuple[str, str, str]:
    """Return the text before the Unreleased body, the body, and the text after it."""
    start = changelog.find(UNRELEASED)
    if start < 0:
        raise ReleaseError(f"CHANGELOG.md has no '{UNRELEASED}' heading.")
    body_start = start + len(UNRELEASED)
    following = re.search(r"^## \[", changelog[body_start:], flags=re.MULTILINE)
    body_end = body_start + following.start() if following else len(changelog)
    return changelog[:body_start], changelog[body_start:body_end], changelog[body_end:]


def entry(changelog: str, version: str) -> str:
    parse_version(version)
    match = re.search(rf"^## \[{re.escape(version)}\][^\n]*\n", changelog, flags=re.MULTILINE)
    if not match:
        raise ReleaseError(f"CHANGELOG.md has no entry for {version}.")
    following = re.search(r"^## \[", changelog[match.end():], flags=re.MULTILINE)
    end = match.end() + following.start() if following else len(changelog)
    return changelog[match.end():end].strip() + "\n"


def release_notes(changelog: str, version: str) -> str:
    """The description of the release on GitHub. The greeting is not part of the changelog, so F-Droid and the update dialog do not show it."""
    return f"{GREETING}\n\n{entry(changelog, version)}"


def plain_text(notes: str) -> str:
    """Reduce a changelog entry to the plain text F-Droid shows, within its size limit."""
    lines = [line.rstrip() for line in notes.splitlines() if not line.startswith("#")]
    text = re.sub(r"\n{3,}", "\n\n", "\n".join(lines)).strip()
    text = text.replace("`", "")
    kept: list[str] = []
    size = 0
    for line in text.splitlines():
        size += len(line.encode("utf-8")) + 1
        if size > FASTLANE_LIMIT:
            break
        kept.append(line)
    return "\n".join(kept).strip() + "\n"


def prepare(root: pathlib.Path, version: str, today: datetime.date) -> None:
    new = parse_version(version)
    version_file = root / "VERSION"
    current = parse_version(version_file.read_text())
    if new <= current:
        raise ReleaseError(f"{version} is not newer than the current version {version_file.read_text().strip()}.")
    changelog_file = root / "CHANGELOG.md"
    before, body, after = split_unreleased(changelog_file.read_text())
    if not body.strip():
        raise ReleaseError("The Unreleased section of CHANGELOG.md is empty.")
    heading = f"## [{version}] - {today.isoformat()}"
    updated = f"{before}\n\n{heading}\n\n{body.strip()}\n\n{after.lstrip()}"
    changelog_file.write_text(updated.rstrip() + "\n")
    version_file.write_text(version + "\n")
    changelogs = root / "fastlane" / "metadata" / "android" / "en-US" / "changelogs"
    changelogs.mkdir(parents=True, exist_ok=True)
    (changelogs / f"{version_code(version)}.txt").write_text(plain_text(entry(updated, version)))


def verify(root: pathlib.Path, version: str) -> None:
    """Check that the repository is prepared for releasing [version]. The release pull request does the preparing."""
    parse_version(version)
    recorded = (root / "VERSION").read_text().strip()
    if recorded != version:
        raise ReleaseError(f"VERSION says {recorded}, not {version}. Merge the release pull request first.")
    entry((root / "CHANGELOG.md").read_text(), version)
    changelog = root / "fastlane" / "metadata" / "android" / "en-US" / "changelogs" / f"{version_code(version)}.txt"
    if not changelog.is_file():
        raise ReleaseError(f"The F-Droid changelog {changelog.name} is missing.")


def sha256_of_file(path: pathlib.Path) -> str:
    digest = hashlib.sha256()
    try:
        with open(path, "rb") as handle:
            for block in iter(lambda: handle.read(1 << 20), b""):
                digest.update(block)
    except OSError as error:
        raise Unreadable(f"The file {path} cannot be read: {error.strerror or error}.") from None
    return digest.hexdigest()


def listed_sha256(sums: str, name: str) -> str | None:
    """The SHA-256 that a SHA256SUMS file (the output of sha256sum) lists for [name], or None. The name may have a leading ./ or a * mark."""
    for line in sums.splitlines():
        match = re.fullmatch(r"([0-9a-fA-F]{64}) [ *](?:\./)?(.+?)\s*", line)
        if match and match.group(2) == name:
            return match.group(1).lower()
    return None


def release_sha256(version: str, name: str) -> str:
    """The SHA-256 of the file [name] of the release v[version] on GitHub, from its file SHA256SUMS.

    The release may still be a draft. A draft has no public page, so only a request with the login of gh finds it, and this command downloads
    the one small file SHA256SUMS with gh and does not fetch the app file itself. It only reads."""
    tag = f"v{version}"
    with tempfile.TemporaryDirectory(prefix="release-sums-") as folder:
        command = ["gh", "release", "download", tag, "--repo", REPOSITORY, "--pattern", "SHA256SUMS", "--dir", folder]
        try:
            result = subprocess.run(command, capture_output=True, text=True, timeout=120)
        except FileNotFoundError:
            raise Unreadable("The command gh is not installed, so SHA256SUMS of the release cannot be read. Use --file with the local app file.") from None
        except subprocess.TimeoutExpired:
            raise Unreadable(f"gh did not finish reading SHA256SUMS of {tag} within 120 s.") from None
        if result.returncode != 0:
            raise Unreadable(f"gh cannot read SHA256SUMS of the release {tag}: {(result.stdout + result.stderr).strip()[-300:] or 'no message'}")
        try:
            sums = (pathlib.Path(folder) / "SHA256SUMS").read_text(encoding="utf-8")
        except (OSError, UnicodeDecodeError):
            raise Unreadable(f"The release {tag} has no readable file SHA256SUMS.") from None
    found = listed_sha256(sums, name)
    if found is None:
        raise Unreadable(f"SHA256SUMS of the release {tag} does not list {name}.")
    return found


def describe_device(device: object) -> str:
    """The device of a record in one phrase, for example "Pixel 7, Android 14 (API 34)"."""
    if not isinstance(device, dict):
        return "an unknown device"
    phrase = str(device.get("model") or "an unknown device")
    if device.get("android"):
        phrase += f", Android {device['android']}"
        if device.get("sdk"):
            phrase += f" (API {device['sdk']})"
    return phrase


def checked(version: str, apk: pathlib.Path | None, records: pathlib.Path) -> str:
    """The line that says that the app file of [version] passed the device check. Raises NotChecked, or Unreadable when the file is unknown."""
    parse_version(version)
    name = f"opentune-{version}.apk"
    sha256 = sha256_of_file(apk) if apk is not None else release_sha256(version, name)
    short = sha256[:12]
    folder = f" --record-folder {records}" if records != DEFAULT_RECORDS else ""
    command = f"scripts/check_release_file.py{folder} {apk or name} PREVIOUS_APK"
    fix = f"Run {command} on an emulator, with the file of the release and the file of the previous release."
    path = records / f"{sha256}.json"
    if not path.is_file():
        raise NotChecked(f"{name} (SHA-256 {short}) has no record of a device check in {records}. {fix}")
    try:
        record = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        raise NotChecked(f"The record {path} cannot be read or is not valid JSON. {fix}") from None
    if not isinstance(record, dict):
        raise NotChecked(f"The record {path} is not a JSON object. {fix}")
    recorded = record.get("sha256")
    if not isinstance(recorded, str) or recorded.lower() != sha256:
        raise NotChecked(f"The record {path} is for another file (SHA-256 {str(recorded)[:12]}), not for {short}. {fix}")
    if record.get("newVersion") != version:
        raise NotChecked(f"The record of {short} is for version {record.get('newVersion')}, not {version}. {fix}")
    passed = record.get("checks")
    missing = [check for check in check_release_file.CHECKS if not isinstance(passed, list) or check not in passed]
    if missing:
        raise NotChecked(f"The record of {short} does not list these checks as passed: {'; '.join(missing)}. {fix}")
    return f"{version} is checked: SHA-256 {short}, checked on {record.get('date') or 'an unknown date'} on {describe_device(record.get('device'))}."


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    for name in ("prepare", "verify", "notes"):
        commands.add_parser(name).add_argument("version")
    check = commands.add_parser("checked", help="check that the app file of a release passed the device check")
    check.add_argument("version")
    check.add_argument("--file", type=pathlib.Path, metavar="APK", help="the local app file. Without it SHA256SUMS of the release on GitHub is read")
    check.add_argument("--records", type=pathlib.Path, default=DEFAULT_RECORDS, metavar="FOLDER", help="folder with the records of check_release_file.py")
    args = parser.parse_args(argv)
    root = pathlib.Path(__file__).resolve().parent.parent
    try:
        if args.command == "prepare":
            prepare(root, args.version, datetime.date.today())
        elif args.command == "verify":
            verify(root, args.version)
        elif args.command == "checked":
            print(checked(args.version, args.file, args.records))
        else:
            sys.stdout.write(release_notes((root / "CHANGELOG.md").read_text(), args.version))
    except Unreadable as error:
        print(f"error: {error}", file=sys.stderr)
        return 2
    except ReleaseError as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
