#!/usr/bin/env python3
"""Prints the inputs that the fuzzer saved for a failure, and makes the files again from what was printed.

The fuzzer writes an input that makes a reader fail into the folder of its test in core/src/test/resources. The run of the night has such a file on a
machine that is gone after the job, so the job prints it, and a log is enough to bring it into the saved inputs.

    fuzz_findings.py print              Print every new input of the fuzzer in this checkout. An input that git holds is not new.
    fuzz_findings.py restore LOG...     Make the files again from the log of a job, or from any text that holds what was printed.

To bring in a finding of the nightly run, save the log of the job, with the number of the job from the address of its page, and restore it:

    gh run view --repo yyan115/tidal-app --job JOB_ID --log > job.log
    python3 scripts/fuzz_findings.py restore job.log
    ./gradlew :core:fuzzRegression

The last command reads the saved inputs, so it fails until the fault is fixed. The input stays with the fix (see FUZZ-INPUTS.txt).

"print" also adds the inputs to the summary of the job when GITHUB_STEP_SUMMARY names it. An input is printed as a block of lines: its path in the
repository, its size, its SHA-256 and its bytes as hexadecimal digits. The time that GitHub writes before each line of a log is left out when the
block is read. "restore" writes nothing when a block is damaged, when its path is not one of a saved input, or when another file has its place.

Exit codes: 0 when all is done, 1 when nothing can be restored, 2 when a file or git cannot be read.
"""
import argparse
import hashlib
import os
import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
RESOURCES = "core/src/test/resources"
# The folder of a fuzz test is FuzzNameInputs/test, below the package of the test, and a finding lies in it under a plain name such as crash-HASH.
PLACE = re.compile(re.escape(RESOURCES) + r"(/[A-Za-z0-9_]+)+/Fuzz[A-Za-z0-9_]*Inputs/[A-Za-z0-9_]+/[A-Za-z0-9_][A-Za-z0-9_.-]*")
BEGIN, END = "===== FUZZ INPUT =====", "===== END OF FUZZ INPUT ====="
BYTES_PER_LINE = 40
# GitHub refuses a summary of more than 1 MiB for a step, and it would show none of it. The log has no such limit.
SUMMARY_LIMIT = 1000 * 1000
# A line of a log begins with its time. The command "gh run view --log" writes the names of the job and of the step before it.
LOG_PREFIX = re.compile(r"^(?:[^\t]*\t[^\t]*\t)?\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)?Z ")


class Unreadable(Exception):
    """A file or the list of git cannot be read."""


class NotRestored(Exception):
    """The text holds no input that can be made again."""


def new_files(root: pathlib.Path) -> list[str]:
    """The paths of the files among the resources that git does not hold, below the root of the repository."""
    command = ["git", "-C", str(root), "ls-files", "-z", "--others", "--exclude-standard", "--", RESOURCES]
    try:
        done = subprocess.run(command, capture_output=True, text=True, errors="surrogateescape")
    except OSError as error:
        raise Unreadable(f"git cannot be started: {error.strerror}.") from None
    if done.returncode:
        raise Unreadable(f"git cannot list the new inputs: {done.stderr.strip()}")
    return sorted(path for path in done.stdout.split("\0") if path)


def block(path: str, content: bytes) -> str:
    digits = content.hex()
    width = BYTES_PER_LINE * 2
    lines = [digits[start:start + width] for start in range(0, len(digits), width)]
    return "\n".join([BEGIN, f"file: {path}", f"bytes: {len(content)}", f"sha256: {hashlib.sha256(content).hexdigest()}", *lines, END])


def print_inputs(root: pathlib.Path) -> None:
    files = new_files(root)
    paths = [path for path in files if PLACE.fullmatch(path)]
    blocks = [block(path, (root / path).read_bytes()) for path in paths]
    for path in files:
        if path not in paths:
            print(f"A new file that is not in the folder of a fuzz test is not printed: {path!a}")
    if not blocks:
        print("The fuzzer saved no new input.")
        return
    head = (f"New inputs that the fuzzer saved: {len(blocks)}. To make the files again, save the log of this job to a file and run "
            "python3 scripts/fuzz_findings.py restore FILE.")
    text = "\n".join(blocks)
    print(head, text, sep="\n")
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        shown = f"```text\n{text}\n```"
        if len(shown) > SUMMARY_LIMIT:
            shown = "The inputs are too long for this page. The log of the job holds them:\n\n" + "\n".join(f"- `{path}`" for path in paths)
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
            summary.write(f"### Inputs that the fuzzer saved\n\n{head}\n\n{shown}\n")


def read_block(lines: list[str]) -> tuple[str, bytes]:
    """The path and the bytes of one block, without its first and its last line."""
    fields = dict(line.split(": ", 1) for line in lines[:3] if ": " in line)
    path = fields.get("file", "")
    if not PLACE.fullmatch(path):
        raise NotRestored(f"The block of {path or 'an input without a path'} names no place of a saved input.")
    try:
        content = bytes.fromhex("".join(lines[3:]))
    except ValueError:
        raise NotRestored(f"The block of {path} holds a line that is not hexadecimal.") from None
    if fields.get("bytes") != str(len(content)) or fields.get("sha256") != hashlib.sha256(content).hexdigest():
        raise NotRestored(f"The block of {path} is damaged: its bytes do not have the size and the SHA-256 that it names.")
    return path, content


def read_inputs(text: str) -> dict[str, bytes]:
    """The inputs of a text by their paths. A text that holds the same input twice, such as a log and a summary, gives it once."""
    found: dict[str, bytes] = {}
    current: list[str] | None = None
    for raw in text.splitlines():
        line = LOG_PREFIX.sub("", raw).strip()
        if line == BEGIN:
            if current is not None:
                raise NotRestored("An input begins before the one above it ends.")
            current = []
        elif line == END and current is not None:
            path, content = read_block(current)
            if found.setdefault(path, content) != content:
                raise NotRestored(f"The text holds two different inputs for {path}.")
            current = None
        elif current is not None:
            current.append(line)
    if current is not None:
        raise NotRestored("The last input has no end, so the text is cut.")
    if not found:
        raise NotRestored("The text holds no input of the fuzzer.")
    return found


def restore(root: pathlib.Path, texts: list[str]) -> None:
    found = read_inputs("\n".join(texts))
    for path, content in found.items():
        target = root / path
        if target.exists() and target.read_bytes() != content:
            raise NotRestored(f"{path} exists with other bytes.")
    for path, content in found.items():
        (root / path).parent.mkdir(parents=True, exist_ok=True)
        (root / path).write_bytes(content)
        print(f"{path} ({len(content)} bytes)")
    print("./gradlew :core:fuzzRegression reads the saved inputs. An input stays with the fix of its fault, see FUZZ-INPUTS.txt.")


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--root", type=pathlib.Path, default=ROOT, help="the checkout to read or to write, by default the one of this script")
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("print", help="print every new input of the fuzzer")
    commands.add_parser("restore", help="make the files again from a log").add_argument("logs", type=pathlib.Path, nargs="+", metavar="LOG")
    arguments = parser.parse_args(argv)
    try:
        if arguments.command == "print":
            print_inputs(arguments.root)
        else:
            restore(arguments.root, [log.read_text(encoding="utf-8", errors="replace") for log in arguments.logs])
    except NotRestored as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    except Unreadable as error:
        print(f"error: {error}", file=sys.stderr)
        return 2
    except OSError as error:
        print(f"error: {error.filename} cannot be read or written: {error.strerror}.", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
