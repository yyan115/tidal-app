#!/usr/bin/env python3
"""Release helpers used by the Release workflow.

    release.py prepare VERSION   Update VERSION, CHANGELOG.md, the list of repaired faults and the F-Droid changelog.
    release.py verify VERSION    Check that a merged release pull request prepared VERSION.
    release.py notes VERSION     Print the description of the GitHub release of VERSION: the greeting and the changelog entry.
    release.py nightly COMMIT    Check that the nightly run of COMMIT is green.
    release.py tidal             Run scripts/tidal_service_check.py against the real TIDAL service and check that it passes.
    release.py checked VERSION [--file APK] [--records FOLDER] [--commit COMMIT]
                                 Check that the release vVERSION may be published: its app file passed scripts/check_release_file.py, the
                                 nightly run of its commit is green, and the check of the TIDAL service passes now.

No command changes the repository on GitHub, a release or the TIDAL account.

The command "nightly" reads the runs of the workflow Nightly on COMMIT, which is the full SHA of the commit that is released. The newest run that
has finished counts, except a night that the schedule left out, and it is green when every one of its jobs passed and each device job of the matrix that the workflow has at the commit is among
them (scripts/nightly_halves.py). A run that was cancelled, and a run of a part of the jobs, such as one of only the download queues, is not
green, because a job that did not run has shown nothing. An older green run does not help when a newer one is
red. When no run has finished, the message names the command that starts one.

The command "tidal" needs the session that "tidal_service_check.py login" stores on this computer. An account without a subscription fails it,
because the checks of the playback are left out then.

The command "checked" takes the SHA-256 of opentune-VERSION.apk from the local file APK, or else from the file SHA256SUMS of the release on
GitHub, which may be a draft. It then reads the record of that SHA-256 in FOLDER (by default the folder that check_release_file.py writes to).
The record counts only when it names the same file and the same version and lists every check of check_release_file.py as passed. The commit is
COMMIT, or else the one that the release on GitHub was built from. TIDAL is asked last, and only when the file and the nightly run passed.

The exit code is 0 when all is well, 1 when a check did not pass, and 2 when an answer of GitHub or a file cannot be read.
"""

import argparse
import base64
import datetime
import hashlib
import json
import pathlib
import re
import subprocess
import sys
import tempfile

import check_release_file
import nightly_halves
from regression_tests import FAULTS

VERSION_PATTERN = re.compile(r"^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$")
UNRELEASED = "## [Unreleased]"
FASTLANE_LIMIT = 500
REPOSITORY = "yyan115/tidal-app"
NIGHTLY = "nightly.yml"
COMMIT_PATTERN = re.compile(r"[0-9a-f]{40}")
# A run of the check takes about a minute. It asks TIDAL some fifty times, and it stops by itself when TIDAL does not answer.
TIDAL_SCRIPT = pathlib.Path(__file__).resolve().parent / "tidal_service_check.py"
TIDAL_SECONDS = 1800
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


class NotPassed(ReleaseError):
    """A run of the tests that a release needs is missing or did not pass."""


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
    # The repaired faults that the file lists as not released come with this version.
    fault_file = root / FAULTS
    fault_list = fault_file.read_text()
    fault_file.write_text(fault_list.replace(f"{UNRELEASED}\n", f"{UNRELEASED}\n\n{heading}\n", 1))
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


def github(path: str) -> dict:
    """The answer of the API of GitHub for an address below the repository. It only reads."""
    try:
        result = subprocess.run(["gh", "api", f"repos/{REPOSITORY}/{path}"], capture_output=True, text=True, timeout=120)
    except FileNotFoundError:
        raise Unreadable("The command gh is not installed, so the runs of the tests on GitHub cannot be read.") from None
    except subprocess.TimeoutExpired:
        raise Unreadable(f"GitHub did not answer {path} within 120 s.") from None
    try:
        answer = json.loads(result.stdout)
    except ValueError:
        answer = None
    if result.returncode != 0 or not isinstance(answer, dict):
        raise Unreadable(f"GitHub gives no usable answer for {path}: {(result.stderr or result.stdout).strip()[-300:] or 'no message'}")
    return answer


def github_list(path: str, name: str) -> list[dict]:
    """Every entry of the list [name], which GitHub gives in pages of fifty with the total."""
    entries: list[dict] = []
    while True:
        answer = github(f"{path}per_page=50&page={len(entries) // 50 + 1}")
        page, total = answer.get(name), answer.get("total_count")
        if not isinstance(page, list) or not all(isinstance(entry, dict) for entry in page) or not isinstance(total, int):
            raise Unreadable(f"The answer of GitHub for {path} has no list {name}.")
        entries += page
        if len(entries) >= total:
            return entries
        if len(page) < 50:
            raise Unreadable(f"GitHub gives {len(entries)} of {total} entries of {name} for {path}.")


def device_jobs(commit: str) -> list[str]:
    """The names of the device jobs that the nightly workflow has at a commit."""
    answer = github(f"contents/{nightly_halves.WORKFLOW}?ref={commit}")
    try:
        return nightly_halves.expected_jobs(base64.b64decode(answer["content"]).decode())
    except (KeyError, TypeError, ValueError) as error:
        raise Unreadable(f"The nightly workflow of {commit[:8]} cannot be read ({type(error).__name__}: {error}).") from None


def nightly(commit: str) -> str:
    """The line that says that the nightly run of [commit] is green. Raises NotPassed when there is none, or Unreadable when that is not known."""
    if not COMMIT_PATTERN.fullmatch(commit):
        raise ReleaseError(f"'{commit}' is not the full SHA of a commit, which has 40 digits.")
    short = commit[:8]
    start = (f"Start a run with: gh workflow run {NIGHTLY} --repo {REPOSITORY} --ref main. It tests the newest commit of main, so main must be at {short}.")
    runs = [run for run in github_list(f"actions/workflows/{NIGHTLY}/runs?head_sha={commit}&", "workflow_runs") if run.get("head_sha") == commit]
    runs.sort(key=lambda run: run.get("run_number", 0))
    finished = [run for run in runs if run.get("status") == "completed"]
    if not finished:
        if runs:
            raise NotPassed(f"The nightly run {runs[-1].get('run_number')} of {short} has not finished: {runs[-1].get('html_url')}. Release when it is green.")
        raise NotPassed(f"{short} has no nightly run. {start} Release when it is green.")
    # A night that the schedule left out ran no test, so the run before it decides.
    for run in reversed(finished):
        jobs = github_list(f"actions/runs/{run.get('id')}/jobs?", "jobs")
        if not nightly_halves.left_out(jobs):
            break
    else:
        raise NotPassed(f"{short} has no nightly run that ran its tests. {start} Release when it is green.")
    name, address = f"The nightly run {run.get('run_number')} of {short}", run.get("html_url")
    others = [job for job in jobs if job.get("conclusion") != "success"]
    if run.get("conclusion") == "success" and jobs and not others:
        if missing := nightly_halves.missing_jobs(jobs, device_jobs(commit)):
            shown = "; ".join(missing[:10]) + (f"; and {len(missing) - 10} more" if len(missing) > 10 else "")
            raise NotPassed(f"{name} is not green, because these device jobs did not run: {shown}. {address}. {start}")
        attempt = f" in attempt {run['run_attempt']}" if run.get("run_attempt", 1) != 1 else ""
        newer = f" The newer run {runs[-1].get('run_number')} has not finished." if runs[-1].get("status") != "completed" else ""
        return f"{name} is green: {len(jobs)} jobs passed{attempt}, {address}.{newer}"
    listed = sorted(f"{job.get('name')} ({job.get('conclusion')})" for job in others)
    if len(listed) > 10:
        listed[10:] = [f"and {len(listed) - 10} more"]
    if {job.get("conclusion") for job in others} <= {"skipped", "cancelled"}:
        cure = "A run counts only when it ran all of its jobs to their end."
    else:
        cure = "Find the cause first. A fix is a new commit of main, which needs a green run of its own."
    raise NotPassed(f"{name} is not green ({run.get('conclusion')}), and it is the newest one that has finished: {address}. "
                    f"Jobs that did not pass: {'; '.join(listed) or 'none is listed'}. {cure} {start}")


def tidal() -> str:
    """Runs the check of the TIDAL service of this checkout and gives the line that says that it passed. Raises NotPassed with its report."""
    command = [sys.executable, "-I", str(TIDAL_SCRIPT), "run", "--require-subscription"]
    try:
        result = subprocess.run(command, stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=TIDAL_SECONDS)
    except subprocess.TimeoutExpired:
        raise NotPassed(f"The check of the TIDAL service did not end within {TIDAL_SECONDS} s. Run it again with: python3 scripts/release.py tidal") from None
    report = (result.stdout + result.stderr).strip()
    if result.returncode != 0:
        raise NotPassed(f"The check of the TIDAL service did not pass (exit code {result.returncode}). A release waits until it does, because the app that is "
                        f"released would meet the same answers. Run it again with: python3 scripts/release.py tidal\n{report}")
    counts = re.search(r"^Checks: (.+)$", report, flags=re.MULTILINE)
    return f"The check of the TIDAL service passed: {counts.group(1) if counts else 'exit code 0'}."


def release_commit(version: str) -> str:
    """The commit that the release v[version] on GitHub was built from. The release may still be a draft, which has no tag yet."""
    command = ["gh", "release", "view", f"v{version}", "--repo", REPOSITORY, "--json", "targetCommitish", "--jq", ".targetCommitish"]
    try:
        result = subprocess.run(command, capture_output=True, text=True, timeout=120)
    except FileNotFoundError:
        raise Unreadable("The command gh is not installed, so the commit of the release cannot be read.") from None
    except subprocess.TimeoutExpired:
        raise Unreadable(f"gh did not finish reading the release v{version} within 120 s.") from None
    commit = result.stdout.strip()
    if result.returncode != 0 or not COMMIT_PATTERN.fullmatch(commit):
        raise Unreadable(f"gh cannot read the commit of the release v{version}: {(result.stdout + result.stderr).strip()[-300:] or 'no message'}. "
                         "Name it with --commit.")
    return commit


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


def may_be_published(version: str, apk: pathlib.Path | None, records: pathlib.Path, commit: str | None) -> int:
    """Runs the checks of a release that is about to be published. Prints the line or the refusal of each, and returns the exit code."""
    parse_version(version)
    code = 0
    for step in (lambda: checked(version, apk, records), lambda: nightly(commit or release_commit(version))):
        try:
            print(step())
        except ReleaseError as error:
            print(f"error: {error}", file=sys.stderr)
            code = max(code, exit_code(error))
    if code:
        print("error: The check of the TIDAL service was not run, because the release is refused already.", file=sys.stderr)
        return code
    print(tidal())
    print(f"{version} may be published.")
    return 0


def exit_code(error: ReleaseError) -> int:
    return 2 if isinstance(error, Unreadable) else 1


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    for name in ("prepare", "verify", "notes"):
        commands.add_parser(name).add_argument("version")
    commands.add_parser("nightly", help="check that the nightly run of a commit is green").add_argument("commit")
    commands.add_parser("tidal", help="run the check of the TIDAL service and check that it passes")
    check = commands.add_parser("checked", help="check that a release may be published: its app file, the nightly run of its commit and TIDAL")
    check.add_argument("version")
    check.add_argument("--file", type=pathlib.Path, metavar="APK", help="the local app file. Without it SHA256SUMS of the release on GitHub is read")
    check.add_argument("--records", type=pathlib.Path, default=DEFAULT_RECORDS, metavar="FOLDER", help="folder with the records of check_release_file.py")
    check.add_argument("--commit", metavar="COMMIT", help="the commit of the release. Without it the release on GitHub is asked")
    args = parser.parse_args(argv)
    root = pathlib.Path(__file__).resolve().parent.parent
    try:
        if args.command == "prepare":
            prepare(root, args.version, datetime.date.today())
        elif args.command == "verify":
            verify(root, args.version)
        elif args.command == "nightly":
            print(nightly(args.commit))
        elif args.command == "tidal":
            print(tidal())
        elif args.command == "checked":
            return may_be_published(args.version, args.file, args.records, args.commit)
        else:
            sys.stdout.write(release_notes((root / "CHANGELOG.md").read_text(), args.version))
    except ReleaseError as error:
        print(f"error: {error}", file=sys.stderr)
        return exit_code(error)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
