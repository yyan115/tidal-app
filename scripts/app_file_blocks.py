#!/usr/bin/env python3
"""Fails when an app file holds a block beside its signatures.

An APK has a block between its files and their list, which holds the signatures. Android ignores every other entry of that block, so an entry can carry
anything without a word from the phone or from apksigner. The Android Gradle plugin puts the list of the libraries of the app there, encrypted with a
key of Google, so that nobody else can read it. The build file of the app switches that off (dependenciesInfo), because the file of an app with open code
holds nothing that its users cannot read. The scanner of F-Droid reports such a block as a problem as well.

An entry with an unknown number fails as well, so that a new kind of entry is noticed. A file without the block is not signed, and it fails too.

The format is described at https://source.android.com/docs/security/features/apksigning/v2.

Usage: scripts/app_file_blocks.py APK [APK...]
The exit code is 0 when every file holds its signatures and nothing else, and 1 when one does not.
"""
import pathlib
import struct
import sys

MAGIC = b"APK Sig Block 42"
END_OF_ZIP = b"PK\5\6"
END_SIZE = 22
SIGNATURES = {0x7109871A: "signature v2", 0xF05368C0: "signature v3", 0x1B93AD61: "signature v3.1"}
# Zeros that bring the block to a full page of the memory.
PADDING = 0x42726577
OTHERS = {
    0x504B4453: "the list of the libraries, encrypted for Google",
    0x2146444E: "data of Google Play",
    0x6DFF800D: "the stamp of a store",
}


class Unreadable(Exception):
    """The file is no signed APK."""


def entries(apk: bytes) -> dict[int, int]:
    """The number and the size of each entry of the block with the signatures."""
    end = apk.rfind(END_OF_ZIP)
    if end < 0 or end + END_SIZE > len(apk):
        raise Unreadable("the file is no APK")
    files = struct.unpack_from("<I", apk, end + 16)[0]
    if files < 32 or files > end or apk[files - 16:files] != MAGIC:
        raise Unreadable("the file has no block with signatures, so it is not signed for Android 7 and later")
    size = struct.unpack_from("<Q", apk, files - 24)[0]
    start, last = files - size - 8, files - 24
    if start < 0 or struct.unpack_from("<Q", apk, start)[0] != size:
        raise Unreadable("the block with the signatures is damaged")
    found, position = {}, start + 8
    while position < last:
        length = struct.unpack_from("<Q", apk, position)[0] if position + 12 <= last else 0
        if length < 4 or position + 8 + length > last:
            raise Unreadable("the block with the signatures is damaged")
        found[struct.unpack_from("<I", apk, position + 8)[0]] = length - 4
        position += 8 + length
    return found


def other_blocks(path: pathlib.Path) -> list[str]:
    """What the file holds beside its signatures, in words. Raises Unreadable when it is no signed APK."""
    found = entries(path.read_bytes())
    if not SIGNATURES.keys() & found.keys():
        raise Unreadable("the block with the signatures holds no signature")
    return [f"{OTHERS.get(number, 'an unknown entry')} (0x{number:08x}, {size:,} bytes)" for number, size in sorted(found.items())
            if number not in SIGNATURES and number != PADDING]


def main(names: list[str]) -> int:
    if not names:
        print(__doc__, file=sys.stderr)
        return 1
    code = 0
    for name in names:
        try:
            others = other_blocks(pathlib.Path(name))
        except (OSError, Unreadable) as error:
            others = [str(error)]
        if others:
            code = 1
            print(f"::error title=Block in the app file::{name}: {'; '.join(others)}")
        else:
            print(f"{name} holds its signatures and no other block.")
    return code


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
