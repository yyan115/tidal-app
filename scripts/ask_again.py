#!/usr/bin/env python3
"""Runs a command that asks GitHub, and asks again when it refuses.

GitHub refuses a question now and then, such as with the status 502, and one refused question made a night red although nothing was wrong. The command is
asked up to TRIES times, with a pause that grows. An answer that no second try changes, such as "no artifact matches", is taken at once.

Usage: scripts/ask_again.py COMMAND [ARGUMENT...]
"""
import os
import subprocess
import sys
import time

TRIES = 3
# The seconds of the first pause. A test that plants a refusal sets 0.
PAUSE = float(os.environ.get("ASK_AGAIN_PAUSE") or 5)
# The words of an answer that no second try changes.
FINAL = ("no artifact matches", "no valid artifacts")


def ask(command: list[str], final: tuple[str, ...] = FINAL, tries: int = TRIES, sleep=time.sleep, **options) -> subprocess.CompletedProcess:
    """The result of the command, which is asked up to tries times while it fails. Its output is captured, as text unless text is False."""
    options = {"capture_output": True, "text": True, **options}
    for number in range(1, tries + 1):
        done = subprocess.run(command, **options)
        told = done.stderr + done.stdout
        told = told.decode(errors="replace") if isinstance(told, bytes) else told
        if done.returncode == 0 or number == tries or any(word in told for word in final):
            return done
        print(f"::warning::{command[0]} failed, and is asked again: {told.strip()[:200]}", file=sys.stderr, flush=True)
        sleep(PAUSE * number)
    raise AssertionError("The last try returns.")


def main(arguments: list[str]) -> int:
    if not arguments:
        print("Usage: scripts/ask_again.py COMMAND [ARGUMENT...]", file=sys.stderr)
        return 2
    done = ask(arguments)
    sys.stdout.write(done.stdout)
    sys.stderr.write(done.stderr)
    return done.returncode


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
