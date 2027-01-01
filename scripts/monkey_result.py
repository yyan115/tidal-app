#!/usr/bin/env python3
"""Judges what the Monkey of Android printed in one run, and writes the result as a test result file and as a summary.

The Monkey sends random touches to an app. It stops at the first crash or the first app that does not answer, and prints both. Its exit status cannot be
trusted alone: when it stops early it returns the number of the event, which is 0 for the first one, and when it ends it returns 0. So the text is read.
Four things fail the run:
  1. the Monkey did not start, for example because the Android version has no key that a percentage asked for (the text starts with "** "),
  2. the app crashed, or any process crashed: the Monkey stops, and the stack is in the result, in the names of the source when a mapping file is given,
  3. a process did not answer within the time of Android (an ANR) or the system watchdog fired,
  4. fewer events were sent than were asked for, or another app held the screen in a sample of the foreground.
The log of the emulator (--logcat) is read as well, so that a crash that the Monkey did not report still fails the run. It also shows whether the app in the
last picture was opened after the Monkey had ended, see opened_after_the_monkey().
With --holder, the output of the test that holds the app on the fake TIDAL, the run is held to the pages that it reached and to the servers that the app asked as
well (see scripts/monkey_holder.py). The checks then have a class name of their own, so that the record of the night keeps the two kinds of run apart.

Usage: scripts/monkey_result.py --log FILE --events N --seed S --package P [--exit-code C] [--focus FILE] [--logcat FILE] [--anr-traces FILE]
                                [--mapping FILE] [--junit FILE] [--summary FILE] [--seconds N] [--holder FILE --network FILE --crash-log FILE --pages N] [--lost]
The result file is written as the files of the device tests are, so that scripts/record_tests.py puts it into the record of the night. The script ends with
1 when a check failed, and with 2 when its arguments or its input are wrong. With --lost, the emulator no longer answers. A run that names no crash and no app that
did not answer says nothing about the app then, writes no result and ends with 3.
"""
import argparse
import collections
import dataclasses
import datetime
import os
import pathlib
import re
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET

import monkey_holder

CLASS = "io.github.yyan115.opentune.Monkey"
# The code of a run whose emulator was lost without a fault of the app.
LOST = 3
# What a touch can reach without starting an app: the windows of the system, such as the status bar and the notification shade, and the home screen, which the
# button Home of a three-button bar brings to the front. The Monkey refuses every start of another app, so it can open nothing from these.
SYSTEM = ("android", "com.android.systemui", "StatusBar", "NotificationShade", "NavigationBar")

SEED = re.compile(r"^:Monkey: seed=(\d+) count=(\d+)")
CRASH = re.compile(r"^// CRASH: (\S+) \(pid (\d+)\)")
NOT_RESPONDING = re.compile(r"^// NOT RESPONDING: (\S+) \(pid (\d+)\)")
INJECTED = re.compile(r"^Events injected: (\d+)")
SENDING = re.compile(r"^\s*// Sending event #(\d+)")
START = re.compile(r"^\s*// (Allowing|Rejecting) start of Intent .* in package (\S+)")
FOCUS = re.compile(r"u0 ([A-Za-z0-9_.]+)[/}]")
# The package that owns the window with the focus. A window that the system server or the system interface owns is a window of the system whatever its title,
# such as SystemUIDialog. Neither the app nor another app can own such a window.
OWNER = re.compile(r" mOwner=([A-Za-z0-9_.]+)\s*$")
SYSTEM_OWNERS = ("android", "com.android.systemui")
# A window of a keyboard that is no activity, such as its question about a translation, and the app that the window lies over.
KEYBOARD = re.compile(r"mCurrentFocus=Window\{\w+ u0 [A-Za-z0-9_.]*\.inputmethod\.[A-Za-z0-9_.]*\}.* mFocusedApp=[^{]*\{.*? u0 ([A-Za-z0-9_.]+)/")
FATAL = re.compile(r"E AndroidRuntime: Process: (\S+), PID: (\d+)")
NATIVE = re.compile(r">>> (\S+) <<<")
LOGCAT_ANR = re.compile(r"ActivityManager: ANR in (\S+)")
# The lines of the log of the emulator that show what was started after the Monkey's last event: a process of an app with its user id, the count that the
# Monkey prints when it has sent its last event, and the start of an activity. A refused start has a result code from 1 to 9 at its start, such as 102, and
# Android 10 writes the start without the result of it.
LOGCAT_PROCESS = re.compile(r"am_proc_start: \[\d+,\d+,(\d+),([^,\]]+),")
LOGCAT_INJECTED = re.compile(r" I Monkey *: Events injected: \d+")
LOGCAT_START = re.compile(r"ActivityTaskManager: START u\d+ \{.*?\bcmp=([A-Za-z0-9_.]+)/.*?\}.*? from uid (\d+)\b(?!.*result code=[1-9])")
# The date and the time at the start of a line of the log, which has no year.
LOGCAT_TIME = re.compile(r"^(\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}) ")


@dataclasses.dataclass
class Failure:
    process: str
    pid: str
    summary: str
    stack: list[str]


@dataclasses.dataclass
class Findings:
    seed: str = ""
    count: int | None = None
    injected: int | None = None
    begun: int = 0
    aborted: bool = False
    crashes: list[Failure] = dataclasses.field(default_factory=list)
    unanswered: list[Failure] = dataclasses.field(default_factory=list)
    errors: list[str] = dataclasses.field(default_factory=list)
    cut_short: bool = False
    started: collections.Counter = dataclasses.field(default_factory=collections.Counter)
    refused: collections.Counter = dataclasses.field(default_factory=collections.Counter)


def comment(line: str) -> str:
    """The text of a line that the Monkey printed as a comment, without the two slashes and the space."""
    return line[3:] if line.startswith("// ") else line[2:]


def read_log(text: str) -> Findings:
    """What the output of the Monkey says."""
    found = Findings()
    lines = text.splitlines()
    # After a crash or an app that did not answer the system brings the launcher to the front, and the Monkey lets it. Those starts are not counted.
    stopped = False
    for number, line in enumerate(lines):
        if match := SEED.match(line):
            found.seed, found.count = match.group(1), int(match.group(2))
        elif match := CRASH.match(line):
            stopped = True
            found.crashes.append(crash_at(lines, number, match))
        elif match := NOT_RESPONDING.match(line):
            stopped = True
            found.unanswered.append(Failure(match.group(1), match.group(2), "did not answer", lines[number + 1:number + 12]))
        elif line.startswith("// WATCHDOG:"):
            stopped = True
            found.unanswered.append(Failure("system", "", comment(line), []))
        elif match := INJECTED.match(line):
            found.injected = int(match.group(1))
        elif match := SENDING.match(line):
            found.begun = int(match.group(1))
        elif line.startswith("** Monkey aborted due to error"):
            found.aborted = True
        elif line.startswith("** System appears to have crashed"):
            found.cut_short = True
        elif line.startswith("** "):
            found.errors.append(line[3:].strip())
        elif (match := START.match(line)) and not stopped:
            (found.started if match.group(1) == "Allowing" else found.refused)[match.group(2)] += 1
    return found


def crash_at(lines: list[str], number: int, match: re.Match) -> Failure:
    """The crash that starts at a line: the short message, then the lines of the stack, which the Monkey prints as comments."""
    short, stack = "", []
    for line in lines[number + 1:]:
        if not line.startswith("//"):
            break
        text = comment(line) if line != "//" else ""
        if text.startswith("Short Msg: "):
            short = text.removeprefix("Short Msg: ")
        elif not text.startswith(("Long Msg: ", "Build Label: ", "Build Changelist: ", "Build Time: ")):
            stack.append(text.replace("\t", "    "))
    stack = [line for line in stack if line.strip()]
    return Failure(match.group(1), match.group(2), stack[0] if stack else short, stack)


def read_logcat(text: str, package: str) -> list[Failure]:
    """The crashes and the unanswered inputs of the app that the log of the emulator shows. The Monkey may have missed one, for example a crash that the
    app handled in its own way before it ended."""
    found = []
    lines = text.splitlines()
    for number, line in enumerate(lines):
        if (match := FATAL.search(line)) and match.group(1).split(":")[0] == package:
            stack = [row.split("E AndroidRuntime: ", 1)[-1] for row in lines[number + 1:number + 30] if "E AndroidRuntime: " in row]
            found.append(Failure(match.group(1), match.group(2), stack[0] if stack else "fatal exception", stack))
        elif (match := NATIVE.search(line)) and match.group(1).split(":")[0] == package:
            found.append(Failure(match.group(1), "", "native crash", [line.strip()]))
        elif (match := LOGCAT_ANR.search(line)) and match.group(1) == package:
            found.append(Failure(match.group(1), "", "did not answer", [row.split(": ", 1)[-1] for row in lines[number:number + 8]]))
    return found


def written_at(line: str) -> datetime.datetime | None:
    """The time of a line of the log, in a leap year so that every date of a log is one."""
    match = LOGCAT_TIME.match(line)
    return datetime.datetime.strptime("2000-" + match.group(1), "%Y-%m-%d %H:%M:%S.%f") if match else None


def not_before(time: datetime.datetime, other: datetime.datetime) -> bool:
    """Whether a time of the log is the other one or a later one. A run can go on over the end of a year, and then January follows December."""
    return (time - other) % datetime.timedelta(days=366) < datetime.timedelta(days=183)


def opened_after_the_monkey(text: str, package: str) -> set[str]:
    """The apps that the app opened after the last event of the Monkey, from the log of the emulator. The Monkey refuses every start of another app, but only
    while it runs. It ends the refusal right after its last event, and the app can handle that touch a moment later, when nothing refuses a picker or a page
    of the browser any more. The app answered a touch there, so this does not count as leaving the app. The log is not written in the order of time, so the
    times of the lines are compared."""
    users, ends, starts = set(), [], []
    for line in text.splitlines():
        if (match := LOGCAT_PROCESS.search(line)) and match.group(2) == package:
            users.add(match.group(1))
        elif LOGCAT_INJECTED.search(line) and (time := written_at(line)):
            ends.append(time)
        elif (match := LOGCAT_START.search(line)) and (time := written_at(line)):
            starts.append((time, match.group(1), match.group(2)))
    return {app for time, app, user in starts if user in users and app != package and ends and all(not_before(time, end) for end in ends)}


def main_thread(traces: str, package: str) -> list[str]:
    """The frames of the main thread of the app in the traces that Android wrote when the app did not answer. The file holds a section for each process, and
    the section of the app starts with its command line."""
    frames, inside, main = [], False, False
    for line in traces.splitlines():
        if line.startswith("----- pid "):
            inside, main = False, False
        elif line.startswith("Cmd line: "):
            inside = line.removeprefix("Cmd line: ").strip() == package
        elif inside and line.startswith('"main" prio='):
            main = True
        elif main and line.startswith("  at "):
            frames.append(line.strip())
        elif main and not line.strip() and frames:
            break
    return frames


def is_system(package: str) -> bool:
    return package in SYSTEM or "launcher" in package.lower()


def foreground(text: str) -> list[tuple[str, str, bool]]:
    """The samples of the foreground as (time, package, whether the system owns the window), from lines such as
    't=60 mCurrentFocus=Window{4f u0 pkg/pkg.Main} mOwner=pkg'. The app stays in front below a window of the keyboard."""
    samples = []
    for line in text.splitlines():
        if line.startswith("t=") and (match := KEYBOARD.search(line) or FOCUS.search(line)):
            owner = OWNER.search(line)
            samples.append((line.split()[0], match.group(1), owner is not None and owner.group(1) in SYSTEM_OWNERS))
    return samples


def retrace(stack: list[str], mapping: pathlib.Path | None) -> list[str]:
    """The stack with the names of the source, when the mapping of the shrinking and the tool that reads it are there. Otherwise the stack as it is."""
    tool = shutil.which("retrace") or next(iter(pathlib.Path(os.environ.get("ANDROID_HOME", "/nonexistent")).glob("cmdline-tools/*/bin/retrace")), None)
    if not stack or mapping is None or not mapping.is_file() or tool is None:
        return stack
    done = subprocess.run([str(tool), str(mapping)], input="\n".join(stack) + "\n", capture_output=True, text=True)
    lines = [line for line in done.stdout.splitlines() if not line.startswith("Waiting for stack-trace input")]
    return lines if done.returncode == 0 and lines else stack


def judge(found: Findings, options: argparse.Namespace, logcat: list[Failure], samples: list[tuple[str, str, bool]],
          threads: list[str], holder: monkey_holder.Holder | None = None, answered: str = "") -> dict[str, tuple[str, list[str]] | None]:
    """Each check by name, with None when it passed, or the one-line reason and the lines of detail. [threads] are the frames of the main thread of the app
    at the time of an ANR, when they are known. [holder] is what the test reported that held the app on the fake TIDAL, when the run had one. [answered] is
    the app that the last picture shows because the app opened it after the Monkey had ended."""
    def mine(failure: Failure) -> bool:
        return failure.process.split(":")[0] == options.package

    app_crashes = [failure for failure in found.crashes if mine(failure)] or [failure for failure in logcat if failure.summary != "did not answer"]
    other_crashes = [failure for failure in found.crashes if not mine(failure)]
    unanswered = found.unanswered + [failure for failure in logcat if failure.summary == "did not answer" and not found.unanswered]
    if holder and holder.frozen:
        unanswered.append(Failure(options.package, "", "did not answer", holder.frozen))
    # A Monkey that was stopped from outside prints no count of its events, and the last number that it printed on the way is a multiple of 100.
    sent = found.injected if found.injected is not None else found.begun
    checks: dict[str, tuple[str, list[str]] | None] = {}
    # A Monkey that sent events has started. One that printed a line with two stars and sent none gives that line as its reason.
    problem = "" if found.injected is not None else found.errors[0] if found.errors else "no report of the Monkey" if found.count is None else ""
    checks["theMonkeyStarts"] = (f"The Monkey did not start: {problem}", found.errors) if problem else None
    if app_crashes:
        first = app_crashes[0]
        checks["theAppDoesNotCrash"] = (f"{first.process} crashed after {sent} of {options.events} events: {first.summary}"[:400], first.stack)
    elif other_crashes:
        first = other_crashes[0]
        checks["theAppDoesNotCrash"] = (f"{first.process}, which is not the app, crashed after {sent} of {options.events} events and stopped the Monkey: {first.summary}"[:400], first.stack)
    else:
        checks["theAppDoesNotCrash"] = None
    if unanswered:
        first = unanswered[0]
        whose = first.process if mine(first) else f"{first.process}, which is not the app,"
        checks["theAppAnswersEveryTouch"] = (f"{whose} did not answer after {sent} of {options.events} events", (threads if mine(first) else []) + first.stack)
    else:
        checks["theAppAnswersEveryTouch"] = None
    if problem:
        checks["everyEventIsSent"] = ("No event was sent", [])
    elif found.injected == options.events:
        checks["everyEventIsSent"] = None
    else:
        reason = "the Monkey stopped on a crash or on an app that did not answer" if found.aborted else f"it ended with status {options.exit_code}"
        checks["everyEventIsSent"] = (f"{sent} of {options.events} events were sent, and {reason}", [])
    # The last picture is taken after the Monkey has ended, at the time that --seconds names.
    others = [(time, package) for time, package, of_system in samples
              if package not in (options.package, "null") and not of_system and not is_system(package) and (time, package) != (f"t={options.seconds}", answered)]
    away = sorted({package for package in found.started if package != options.package and not is_system(package)} | {package for _, package in others})
    checks["theMonkeyStaysInTheApp"] = (f"Another app came to the front: {', '.join(away)}", [f"{time} {package}" for time, package in others]) if away else None
    return checks


def class_name(options: argparse.Namespace) -> str:
    return CLASS + ("WithFakeTidal" if options.holder else "")


def junit(checks: dict, options: argparse.Namespace) -> ET.ElementTree:
    suite = ET.Element("testsuite", name="Monkey", tests=str(len(checks)), failures=str(sum(1 for value in checks.values() if value)))
    for name, failed in checks.items():
        case = ET.SubElement(suite, "testcase", classname=class_name(options), name=name, time=str(options.seconds if name == "everyEventIsSent" else 0))
        if failed:
            ET.SubElement(case, "failure", message=failed[0]).text = "\n".join(failed[1])
    return ET.ElementTree(suite)


def summary(checks: dict, found: Findings, options: argparse.Namespace, stack: list[str], samples: list[tuple[str, str, bool]],
            holder: monkey_holder.Holder | None = None, answered: str = "") -> str:
    rows = [f"| {name} | {'passed' if not failed else 'failed: ' + failed[0].splitlines()[0]} |" for name, failed in checks.items()]
    kind = " with the fake TIDAL" if holder else ""
    text = [f"### Random touches{kind}, {options.package}", "",
            f"Seed {options.seed}, {found.injected if found.injected is not None else found.begun} of {options.events} events, {options.seconds} seconds. "
            f"To repeat the touches, start the nightly run with this seed and only the Monkey{kind}.", "",
            "| Check | Result |", "| --- | --- |", *rows, ""]
    inside, outside = sum(found.started.values()), sum(found.refused.values())
    text += [f"The Monkey started activities {inside} times in the app and refused {outside} starts of other apps"
             + (f": {', '.join(f'{package} {count}' for package, count in found.refused.most_common(5))}" if outside else "") + ".", ""]
    if samples:
        elsewhere = collections.Counter(package for _, package, _ in samples if package != options.package)
        text += [f"The app was in front at {len(samples) - sum(elsewhere.values())} of {len(samples)} samples of the screen"
                 + (f", and the system showed {', '.join(f'{package} {count}' for package, count in elsewhere.most_common())}" if elsewhere else "") + ".", ""]
    if answered:
        text += [f"The Monkey had ended when the app opened {answered} in answer to its last touches.", ""]
    if holder:
        text += monkey_holder.summary(holder, options.pages)
    if stack:
        text += ["Stack, in the names of the source when the mapping was given:", "", "~~~", *stack[:60], "~~~", ""]
    return "\n".join(text)


def read_if_there(name: str | None) -> str:
    return pathlib.Path(name).read_text(encoding="utf-8", errors="replace") if name and pathlib.Path(name).is_file() else ""


def main(arguments: list[str]) -> int:
    parser = argparse.ArgumentParser(description="Judges the output of the Monkey.")
    parser.add_argument("--log", required=True)
    parser.add_argument("--events", type=int, required=True)
    parser.add_argument("--seed", required=True)
    parser.add_argument("--package", required=True)
    parser.add_argument("--exit-code", type=int, default=0)
    parser.add_argument("--focus")
    parser.add_argument("--logcat")
    parser.add_argument("--anr-traces")
    parser.add_argument("--mapping")
    parser.add_argument("--junit")
    parser.add_argument("--summary")
    parser.add_argument("--seconds", type=int, default=0)
    parser.add_argument("--holder")
    parser.add_argument("--network")
    parser.add_argument("--crash-log")
    parser.add_argument("--pages", type=int, default=1)
    parser.add_argument("--lost", action="store_true", help="The emulator no longer answers.")
    options = parser.parse_args(arguments)
    log = pathlib.Path(options.log)
    if not log.is_file():
        print(f"::error::The output of the Monkey, {log}, is missing.")
        return 2
    found = read_log(log.read_text(encoding="utf-8", errors="replace"))
    # The crashes that Android kept are read after the log, because the log ends early when the connection to the emulator breaks.
    logcat = read_logcat(read_if_there(options.logcat) + "\n" + read_if_there(options.crash_log), options.package)
    samples = foreground(pathlib.Path(options.focus).read_text(encoding="utf-8", errors="replace")) if options.focus and pathlib.Path(options.focus).is_file() else []
    traces = pathlib.Path(options.anr_traces) if options.anr_traces else None
    threads = main_thread(traces.read_text(encoding="utf-8", errors="replace"), options.package) if traces and traces.is_file() else []
    holder = monkey_holder.read_holder(read_if_there(options.holder)) if options.holder else None
    if options.lost and not (found.crashes or found.unanswered or logcat or holder and holder.frozen):
        print(f"::warning title=Lost emulator::The emulator was lost during the random touches, after {found.begun} of {options.events} events. Neither the Monkey nor the log "
              "of the emulator names a crash or an app that did not answer.")
        return LOST
    # After a crash or an ANR the app is gone and the launcher is in front, so the last sample says nothing then.
    if found.aborted or found.crashes or found.unanswered or logcat:
        samples = samples[:-1]
    # A Monkey that did not send all its events ended for another reason, and then nothing is excused.
    late = opened_after_the_monkey(read_if_there(options.logcat), options.package) if found.injected == options.events else set()
    answered = next((package for time, package, _ in samples[-1:] if time == f"t={options.seconds}" and package in late), "")
    checks = judge(found, options, logcat, samples, threads, holder, answered)
    if holder:
        cut_short = bool(checks["theAppDoesNotCrash"] or checks["theAppAnswersEveryTouch"])
        checks |= monkey_holder.checks(holder, monkey_holder.read_network(read_if_there(options.network)), options.pages, cut_short)
    failed = [(name, value) for name, value in checks.items() if value]
    stack = retrace(next((value[1] for _, value in failed if value[1]), []), pathlib.Path(options.mapping) if options.mapping else None)
    for name, value in failed:
        print(f"::error::{name}: {value[0]}")
    if stack:
        print("Stack:")
        print("\n".join("  " + line for line in stack[:60]))
    text = summary(checks, found, options, stack, samples, holder, answered)
    print(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as target:
            target.write(text + "\n")
    if options.summary:
        pathlib.Path(options.summary).write_text(text, encoding="utf-8")
    if options.junit:
        pathlib.Path(options.junit).parent.mkdir(parents=True, exist_ok=True)
        junit(checks, options).write(options.junit, encoding="utf-8", xml_declaration=True)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
