#!/usr/bin/env python3
"""Installs the Android emulator and the system image of an Android version, both at the same time.

A device job needs both before anything else can start. sdkmanager starts Java for each question and each package, installs one package after the other, and
unpacks an image with 4 to 8 GB in 20 to 50 seconds, which came to a minute for each device job. The download itself takes some seconds. This script asks the
same lists of Google for the newest stable package that sdkmanager would take, compares the file with the checksum of the list, unpacks the two packages side by
side, and writes the description package.xml that the tools of the SDK look for.

When this way fails, for example because Google changed the form of the lists, sdkmanager installs what is missing, and the log says so.

Usage: scripts/install_emulator.py API
API is the version in the name of the image, such as 29 or 37.0. ANDROID_HOME is the folder of the SDK. A package that is there is left as it is.
"""
import concurrent.futures
import hashlib
import os
import pathlib
import re
import subprocess
import sys
import tempfile
import time
import typing
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

SERVER = os.environ.get("ANDROID_REPOSITORY", "https://dl.google.com/android/repository")
# The lists of the packages, in the form that this script reads. Google adds new forms beside the old ones.
TOOLS, IMAGES = f"{SERVER}/repository2-3.xml", f"{SERVER}/sys-img/google_apis/sys-img2-3.xml"
STABLE = "channel-0"
LOCAL = "http://schemas.android.com/repository/android/common/02"


class Package(typing.NamedTuple):
    url: str
    checksum: str
    description: str


def find(listed: str, address: str, path: str) -> Package:
    """The newest stable package of this path in a list, for a Linux computer with an x86-64 processor."""
    # The prefixes of the first tag, which the type of a package uses in an attribute.
    prefixes = " ".join(re.findall(r'xmlns:[\w-]+="[^"]*"', listed.partition("<remotePackage")[0]))
    found: list[tuple[list[int], Package]] = []
    for block in re.findall(rf'<remotePackage path="{re.escape(path)}".*?</remotePackage>', listed, re.DOTALL):
        package = ET.fromstring(f"<list {prefixes}>{block}</list>")[0]
        channel, terms = package.find("channelRef"), package.find("uses-license")
        if channel is None or channel.get("ref") != STABLE:
            continue
        revision = [int(package.findtext(f"revision/{part}") or 0) for part in ("major", "minor", "micro")]
        for archive in package.iter("archive"):
            if archive.findtext("host-os") in (None, "linux") and archive.findtext("host-arch") in (None, "x64"):
                url, checksum = archive.findtext("complete/url"), archive.findtext("complete/checksum")
                if url and checksum:
                    text = describe(block, listed, prefixes, "" if terms is None else terms.get("ref", ""))
                    found.append((revision, Package(f"{address.rsplit('/', 1)[0]}/{url}", checksum, text)))
    if not found:
        raise LookupError(f"{address} lists no stable package {path}")
    return max(found, key=lambda item: item[0])[1]


def describe(block: str, listed: str, prefixes: str, terms: str) -> str:
    """The description of an installed package, as sdkmanager writes it: the entry of the list without its files, and the licence that the entry names."""
    inside = re.sub(r"<channelRef [^>]*/>|<archives>.*?</archives>", "", block, flags=re.DOTALL)
    inside = inside.replace("<remotePackage ", '<localPackage obsolete="false" ', 1).replace("</remotePackage>", "</localPackage>")
    licence = re.search(rf'<license id="{re.escape(terms)}".*?</license>', listed, re.DOTALL)
    return (f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?><local:repository xmlns:local="{LOCAL}" {prefixes}>'
            f"{licence.group(0) if licence else ''}{inside}</local:repository>")


def read(address: str) -> str:
    with urllib.request.urlopen(address, timeout=30) as answer:
        return answer.read().decode("utf-8")


def unpack(archive: pathlib.Path, folder: pathlib.Path) -> None:
    """Unpacks an archive and keeps the links and the rights of its files, which zipfile leaves out. The pictures of a system hold gigabytes of zeros, and a block of
    zeros is left out of the file on the disk, which reads the same."""
    nothing = bytes(1 << 20)
    with zipfile.ZipFile(archive) as opened:
        for entry in opened.infolist():
            path = pathlib.Path(opened.extract(entry, folder)) if entry.is_dir() else folder / entry.filename
            if folder.resolve() not in path.resolve().parents and path != folder:
                raise ValueError(f"{entry.filename} is outside of the folder")
            if entry.is_dir():
                continue
            path.parent.mkdir(parents=True, exist_ok=True)
            mode = entry.external_attr >> 16
            if mode & 0o170000 == 0o120000:
                path.symlink_to(opened.read(entry).decode("utf-8"))
                continue
            with opened.open(entry) as source, path.open("wb") as target:
                while block := source.read(len(nothing)):
                    if block == nothing:
                        target.seek(len(block), os.SEEK_CUR)
                    else:
                        target.write(block)
                target.truncate()
            if mode & 0o777:
                path.chmod(mode & 0o777)


def install(address: str, path: str, target: pathlib.Path) -> None:
    """Downloads and unpacks the package and moves its only folder to the target, so that the target is there only when it is complete."""
    if target.exists():
        print(f"{path} is there.", flush=True)
        return
    began = time.monotonic()
    package = find(read(address), address, path)
    target.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=target.parent, prefix=".download-") as name:
        archive, folder = pathlib.Path(name) / "package.zip", pathlib.Path(name) / "package"
        subprocess.run(["curl", "--fail", "--silent", "--show-error", "--location", "--retry", "3", "--output", str(archive), package.url], check=True)
        downloaded = time.monotonic()
        with archive.open("rb") as opened:
            checksum = hashlib.file_digest(opened, "sha1").hexdigest()
        if checksum != package.checksum:
            raise ValueError(f"{package.url} has the checksum {checksum}, and the list says {package.checksum}")
        unpack(archive, folder)
        inside = [entry for entry in folder.iterdir() if entry.is_dir()]
        if len(inside) != 1:
            raise ValueError(f"{package.url} holds {len(inside)} folders and not one")
        (inside[0] / "package.xml").write_text(package.description, encoding="utf-8")
        inside[0].rename(target)
    print(f"Installed {path} from {package.url}: {downloaded - began:.0f} s for the download, {time.monotonic() - downloaded:.0f} s to unpack it.", flush=True)


def main(arguments: list[str]) -> int:
    if len(arguments) != 1 or not arguments[0].replace(".", "", 1).isdigit():
        print("Usage: scripts/install_emulator.py API", file=sys.stderr)
        return 2
    sdk = pathlib.Path(os.environ["ANDROID_HOME"])
    tools = sdk / "cmdline-tools" / "latest" / "bin"
    image = f"system-images;android-{arguments[0]};google_apis;x86_64"
    packages = {"emulator": (TOOLS, sdk / "emulator"), image: (IMAGES, sdk.joinpath(*image.split(";")))}
    with concurrent.futures.ThreadPoolExecutor() as together:
        waiting = {path: together.submit(install, address, path, target) for path, (address, target) in packages.items()}
        # The first start of the tools of the SDK takes five seconds, because nothing of Java is in the memory yet. The next step needs avdmanager.
        together.submit(subprocess.run, [str(tools / "avdmanager"), "list", "device", "--compact"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=False)
    missing = [path for path, one in waiting.items() if one.exception()]
    for path in missing:
        print(f"::warning::{path} was not installed directly, so sdkmanager installs it: {waiting[path].exception()}", flush=True)
    if missing:
        return subprocess.run([str(tools / "sdkmanager"), "--install", *missing, "--channel=0"], input=b"y\n" * 20).returncode
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
