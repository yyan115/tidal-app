#!/usr/bin/env python3
"""Installs the app and the test app on the emulator, runs the device tests and writes their results as the Android plugin of Gradle writes them.

The checks build both apps once, in a job of their own, and many jobs run the tests. With Gradle, each of these jobs restored the libraries of the build, about three
gigabytes, and started Gradle twice, only to install two files and to start one command. This script does on the device what the task connectedDebugAndroidTest does:

  1. It removes what an earlier run left, turns the check of installed files off, and marks the app as the one that is debugged from Android 15 on.
  2. It installs the app, and the test app with its permissions granted, and waits until Android has read the storage of the device after its start,
     has delivered the broadcasts that wait, and the device is at rest and its storage takes what is written.
  3. It starts "am instrument" and reads the state of each test from its output. The time of a test is the time between its start and its end in that output.
  4. It fetches the files that the tests wrote into the folder additionalTestOutputDir, such as pictures.
  5. It uninstalls both apps, so that the next run starts without data.

The arguments of every run, such as the time limit of a test and the listener for the debug log, are in app/device-tests.properties, which the build file of the app reads
as well.

The run passes only when Android says that it ended, every test that was announced has a result, there is at least one, and none failed. When the process of the app ends
in the middle, the test that ran then gets the failure. A run that is stopped at its time limit writes the results that it has.

A device that is lost is no failure of a test. Android always says how a run ended, also after a crash of the app. When it says nothing, and a second connection to the
device broke as well or the device does not answer, the device is lost. In a job of .github/actions/run-on-emulator, whose EMULATOR_ATTEMPT is 1, the script then takes the
marker of the ready emulator back and ends with the code 3, and the job starts the emulator again. The second call leaves out the tests that have a result and writes all
results into one file. It fails when the numbers of the tests do not add up, and when the device is lost again. A test that failed before the loss fails the job at once.
Each loss is written down with the test that ran (scripts/lost_emulators.py).

Usage: scripts/run_tests_with_adb.py [NAME=VALUE...]
Each NAME=VALUE is an argument of the test runner, such as class=io.github.yyan115.opentune.HomeTopTest, and takes the place of the one in app/device-tests.properties.
The app and the test app are built before, with ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest. The data of the debug app on the device are lost.
A device that is lost after every test has a result, while the files of the tests are copied, fails nothing and runs no test again. The script says which files are
missing and writes the loss down as well. NEEDED_FILE names a file that the job judges afterwards. When a run without a failure loses it with its first device, the script
ends with the code 3, and all tests run again on the new one.

SCREEN_AFTER names a file for the size and the density of the display, as they are after the last test.
DEVICE_LOG_FOLDER is the folder with the log of the device that the job writes, logcat when it is not set. The part of each failed test is cut out of it.
STORAGE_SECONDS limits the wait for the end of the reading of the storage, and the one for a storage that takes what is written, 90 when it is not set.
BROADCAST_SECONDS limits the wait for the delivery of the broadcasts, 150 when it is not set.
REST_SECONDS limits the wait for a device at rest, 45 when it is not set.
EMULATOR_READY_FILE is the marker of the ready emulator, build-log/emulator-ready when it is not set. EARLIER_FAILURE is 1 when an earlier run of the job had a failed test.
The system interface, the process of the bars and the notices, can crash as soon as it has started, again and again. Android then takes the screen of the app away for a
moment each time, and tests without a fault fail. The script ends such a run and names the reason, because no result after it says anything about the app.
QUIET_SECONDS is the time without a word of the tests after which the device is asked twice for an answer, 30 when it is not set, and ALIVE_SECONDS limits the wait for each
answer, 15 when it is not set. INTERFACE_SECONDS is the time between two looks at the process of the system interface, 5 when it is not set.
"""
import datetime
import os
import pathlib
import re
import shlex
import shutil
import signal
import subprocess
import sys
import threading
import time
import xml.etree.ElementTree as ET

import failed_tests
import lost_emulators

ROOT = pathlib.Path(__file__).resolve().parent.parent
ARGUMENTS = pathlib.Path("app/device-tests.properties")
APKS = pathlib.Path("app/build/outputs/apk")
APP = APKS / "debug" / "app-debug.apk"
TESTS = APKS / "androidTest" / "debug" / "app-debug-androidTest.apk"
RESULTS = pathlib.Path("app/build/outputs/androidTest-results/connected/debug")
FILES = pathlib.Path("app/build/outputs/connected_android_test_additional_output/debugAndroidTest/connected")
PACKAGE = "io.github.yyan115.opentune."

# The states of a test in the output of "am instrument -r", as android.app.Instrumentation and the test runner of AndroidX name them.
STARTED = 1
OUTCOMES = {0: "passed", -1: "failed", -2: "failed", -3: "skipped", -4: "skipped"}
# The code of an instrumentation that ran to its end, Activity.RESULT_OK.
ENDED = -1
# How Android begins the line about a test app that it did not start or that ended with the system. A connection that breaks can cut any line, so a number is looked at
# before it is read.
NEVER_RAN, NUMBER = ("INSTRUMENTATION_FAILED", "INSTRUMENTATION_ABORTED"), re.compile(r"-?\d+")

# The code of this script when the device was lost and the job starts the emulator again.
LOST = 3
# What adb says when it has no connection to the device.
GONE = re.compile(r"device offline|device '[^']*' not found|no devices/emulators found")
# The filter of the test app that leaves out the tests named in a file, and the file on the device.
LEAVE_OUT, FINISHED = f"{PACKAGE}FinishedTests", "/data/local/tmp/finished-tests.txt"
# Writes one block to the storage of the device and ends when the storage has it.
WRITE = "dd if=/dev/zero of=/data/local/tmp/written bs=4096 count=1 conv=fsync"
# How long the second connection may take to end after the one of the tests, and how long a lost device is asked whether it is back.
LOSS_SECONDS = float(os.environ.get("LOSS_SECONDS", 5))
# The system interface of Android, and how many looks in a row have to find a new process of it before it counts as one that does not stay.
SYSTEM_INTERFACE, NEW_ONES = "com.android.systemui", 6

# Android reads the storage once after each start, in its own time, and puts its list of the media files in order. A file that an app adds in that moment loses its entry,
# and the app cannot open it any more. On the emulators this ended up to 40 seconds after the first test had started. The media provider writes the end into the log:
# Android 10 and 11 the end of the message that asked for it, the later versions what was found.
STORAGE_READ = re.compile(r"MediaProvider: (?:Scanned external_primary due to REASON_MOUNTED|End Intent \{ act=android\.intent\.action\.MEDIA_MOUNTED)")


# The first line of /proc/stat holds the time that all processors together spent in each way since the start.
PROCESSORS = re.compile(r"cpu +(\d+(?: \d+){4,})")


def say(text: str) -> None:
    print(text, flush=True)


class Case:
    """A test with its result. The outcome is empty while the test runs."""

    def __init__(self, name: str, method: str, began: float):
        self.name, self.method, self.began = name, method, began
        self.outcome, self.text, self.seconds = "", "", 0.0

    def end(self, outcome: str, text: str, now: float) -> None:
        self.outcome, self.text, self.seconds = outcome, text.strip(), now - self.began

    @property
    def full_name(self) -> str:
        return f"{self.name}#{self.method}"

    def record(self) -> list:
        return [self.name, self.method, self.outcome, round(self.seconds, 3), self.text]

    @classmethod
    def of(cls, record: list) -> "Case":
        case = cls(record[0], record[1], 0.0)
        case.end(record[2], record[4], record[3])
        return case


class Run:
    """Reads the output of "am instrument -r" line by line and keeps the result of each test."""

    def __init__(self, clock=time.monotonic, ended=lambda case: None):
        self.clock, self.ended = clock, ended
        self.cases: list[Case] = []
        self.open: Case | None = None
        self.announced: int | None = None
        self.code: int | None = None
        self.result: dict[str, str] = {}
        self.status: dict[str, str] = {}
        # What adb and Android print when they do not start the tests or lose the device.
        self.complaints: list[str] = []
        self.last: tuple[dict[str, str], str] | None = None

    def read(self, line: str) -> None:
        line = line.rstrip("\r\n")
        head, _, rest = line.partition(": ")
        if head == "INSTRUMENTATION_STATUS":
            self.keep(self.status, rest)
        elif head == "INSTRUMENTATION_STATUS_CODE" and NUMBER.fullmatch(rest):
            self.state(int(rest))
        elif head == "INSTRUMENTATION_RESULT":
            self.keep(self.result, rest)
        elif head == "INSTRUMENTATION_CODE" and NUMBER.fullmatch(rest):
            self.code, self.last = int(rest), None
        elif line.startswith(NEVER_RAN):
            self.complaints.append(line)
            self.last = None
        elif self.last:
            # A value such as a stack goes on over the next lines.
            values, key = self.last
            values[key] += "\n" + line
        elif line.strip():
            self.complaints.append(line)

    def keep(self, values: dict[str, str], text: str) -> None:
        key, _, value = text.partition("=")
        values[key] = value
        self.last = (values, key)

    def state(self, code: int) -> None:
        status, self.status, self.last = self.status, {}, None
        if status.get("numtests", "").isdigit():
            self.announced = int(status["numtests"])
        name, method = status.get("class"), status.get("test")
        if not name or not method:
            return
        if code == STARTED:
            self.open = Case(name, method, self.clock())
            self.cases.append(self.open)
        elif code in OUTCOMES:
            case, self.open = self.open, None
            if case is None or (case.name, case.method) != (name, method):
                case = Case(name, method, self.clock())
                self.cases.append(case)
            case.end(OUTCOMES[code], status.get("stack", ""), self.clock())
            self.ended(case)

    def stop(self, reason: str) -> None:
        """Gives each test without a result the failure, which is the one that ran when the run ended."""
        for case in self.cases:
            if not case.outcome:
                case.end("failed", f"The run of the tests ended during this test. {reason}", self.clock())
                self.ended(case)
        self.open = None

    def told(self) -> bool:
        """Whether Android said how the run ended. It does so also when the app crashed, when the system crashed, and when the test app did not start."""
        return self.code is not None or "shortMsg" in self.result or any(words.startswith(NEVER_RAN) for words in self.complaints)

    def reason(self) -> str:
        """What Android and adb said about the end of the run."""
        words = dict.fromkeys(word for word in (self.result.get("shortMsg"), self.result.get("longMsg"), *self.complaints) if word)
        return f"Android says: {' '.join(words)}" if words else "Android gives no reason."

    def fault(self) -> str:
        """Why the run as a whole did not succeed, apart from failed tests. Empty when it ran to its end."""
        done = sum(1 for case in self.cases if case.outcome)
        if self.code != ENDED or self.result.get("shortMsg"):
            of = "an unknown number of" if self.announced is None else self.announced
            return f"The run of the tests did not come to its end, and {done} of {of} tests have a result. {self.reason()}"
        if not done:
            return "The run of the tests ended without a single test."
        if self.announced is not None and done < self.announced:
            return f"The run of the tests ended, and only {done} of {self.announced} tests have a result."
        return ""


def printable(text: str) -> str:
    """The text without the characters that XML does not allow, which the message of a failed test can hold."""
    def allowed(letter: str) -> bool:
        number = ord(letter)
        return letter in "\t\n\r" or 0x20 <= number <= 0xD7FF or 0xE000 <= number <= 0xFFFD or number >= 0x10000
    return "".join(letter if allowed(letter) else "?" for letter in text)


def as_xml(cases: list[Case], device: str, notes: dict[str, str]) -> bytes:
    """The results in the form of the Android plugin: a test suite for each class, with the time of each test. The notes are properties of every suite."""
    now = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%S")

    def counts(of: list[Case]) -> dict[str, str]:
        outcomes = [case.outcome for case in of]
        return {"tests": str(len(of)), "failures": str(outcomes.count("failed")), "errors": "0", "skipped": str(outcomes.count("skipped")),
                "time": f"{sum(case.seconds for case in of):.3f}", "timestamp": now, "hostname": "localhost"}

    root = ET.Element("testsuites", counts(cases))
    for name in sorted({case.name for case in cases}):
        of = [case for case in cases if case.name == name]
        suite = ET.SubElement(root, "testsuite", {"name": name, **counts(of)})
        properties = ET.SubElement(suite, "properties")
        for key, value in {"device": device, **notes}.items():
            ET.SubElement(properties, "property", {"name": key, "value": value})
        for case in of:
            element = ET.SubElement(suite, "testcase", {"name": case.method, "classname": name, "time": f"{case.seconds:.3f}"})
            if case.outcome == "failed":
                ET.SubElement(element, "failure").text = printable(case.text)
            elif case.outcome == "skipped":
                ET.SubElement(element, "skipped").text = printable(case.text)
    ET.indent(root)
    return ET.tostring(root, encoding="utf-8", xml_declaration=True)


def read_arguments(path: pathlib.Path) -> dict[str, str]:
    """The arguments of a file with a name, an equals sign and a value on each line. A line that starts with # is a comment."""
    lines = [line.strip() for line in path.read_text(encoding="utf-8").splitlines()]
    pairs = [line.partition("=") for line in lines if line and not line.startswith("#")]
    return {name.strip(): value.strip() for name, _, value in pairs}


def log_of(case: Case, folder: pathlib.Path) -> str:
    """What the device wrote while the test ran, from the newest log of the job that has it. The test runner writes the start and the end of each test."""
    begin, end = (f"TestRunner: {what}: {case.method}({case.name})" for what in ("started", "finished"))
    for path in sorted(folder.glob("*.txt"), key=lambda path: path.stat().st_mtime, reverse=True):
        kept: list[str] = []
        with path.open(encoding="utf-8", errors="replace") as lines:
            for line in lines:
                if kept or begin in line:
                    kept.append(line)
                    if end in line:
                        break
        if kept:
            return "".join(kept)
    return ""


class AdbError(Exception):
    """A command of adb that had to succeed and failed."""


def wait_for_storage(folder: pathlib.Path, limit: float) -> None:
    """Waits until the log of the device says that Android has read its storage. The newest file is the log of the emulator that runs now. A run without such a file, as
    by hand on a device that started long ago, does not wait."""
    began = time.monotonic()
    logs = sorted(folder.glob("*.txt"), key=lambda path: path.stat().st_mtime)
    if not logs:
        return
    with logs[-1].open(encoding="utf-8", errors="replace") as log:
        line = ""
        while True:
            # The end of a line can still be missing, because the log is being written.
            line += log.readline()
            if STORAGE_READ.search(line):
                break
            if line.endswith("\n"):
                line = ""
                continue
            if time.monotonic() - began >= limit:
                say(f"::warning::The log of the device does not say within {limit:.0f} seconds that Android has read its storage. A test that adds a file can fail for it.")
                return
            time.sleep(0.2)
    waited = time.monotonic() - began
    if waited >= 1:
        say(f"Waited {waited:.0f} seconds until Android had read its storage.")


def wait_for_broadcasts(device: "Device", limit: float) -> None:
    """Waits until Android has delivered the broadcasts that wait. After a start, Android tells every app that the device has started, and one app that does not answer
    holds all the others for a minute, as the app for maps did on Android 13. A test that sends a broadcast then waits behind them, inside its own time. A device that is
    not done within the limit gets its tests all the same, and the output says so."""
    began = time.monotonic()
    done = device.ask("shell", "am wait-for-broadcast-idle", seconds=limit)
    if done.returncode == 124:
        say(f"::warning::Android did not deliver its broadcasts within {limit:.0f} seconds. A test that sends one can wait behind them.")
    elif time.monotonic() - began >= 1:
        say(f"Waited {time.monotonic() - began:.0f} seconds until Android had delivered its broadcasts.")


def busy_share(before: str, after: str) -> float | None:
    """The share of the processors that the device used between two readings of /proc/stat, from 0 to 1. None when a reading holds no numbers."""
    readings = [PROCESSORS.match(text) for text in (before, after)]
    if None in readings:
        return None
    first, last = ([int(number) for number in reading.group(1).split()] for reading in readings)
    spent = [end - begin for begin, end in zip(first, last)]
    # The fourth and the fifth number are the time at rest and the time that waits for the storage.
    return 1 - sum(spent[3:5]) / sum(spent) if sum(spent) > 0 else None


def wait_for_rest(device: "Device", limit: float, storage_limit: float) -> None:
    """Waits until the device has used less than a third of its processors for three seconds in a row. After a start, Android and the apps of its image go on with work of
    their own, and the first test then measures that work: the screen of the app stood still for two seconds while the app for messages started. A device that does not
    come to rest within the limit gets its tests all the same, and the output says so. One that gives no numbers does not wait.

    A device whose storage stands still looks as if it was at rest, because its work waits for the storage. On one machine the storage of the emulator took nothing for 45
    seconds, the tests began in these seconds, and neither the app nor the system could write a file or open a database. So each of the three seconds counts only when the
    storage takes a small write in it. The time in which it takes none has a limit of its own."""
    began, quiet, stood = time.monotonic(), 0, 0.0
    before = device.shell("cat /proc/stat")
    while quiet < 3:
        if not PROCESSORS.match(before):
            return
        if time.monotonic() - began - stood >= limit:
            say(f"The device did not come to rest within {limit:.0f} seconds after its start.")
            return
        time.sleep(1)
        wrote = device.write(storage_limit - stood)
        if wrote is None:
            say(f"::warning::The storage of the device took no write within {storage_limit:.0f} seconds. A test that writes a file can fail for it.")
            return
        after = device.shell("cat /proc/stat")
        busy = busy_share(before, after)
        quiet = quiet + 1 if busy is not None and busy < 1 / 3 and wrote < 1 else 0
        stood += wrote if wrote >= 1 else 0
        before = after
    if stood:
        say(f"Waited {stood:.0f} seconds for the storage of the device, which took no write.")
    say(f"The device came to rest after {time.monotonic() - began:.0f} seconds.")


class Device:
    """The emulator with the app and the test app, through adb."""

    def __init__(self) -> None:
        self.app = self.tests = self.serial = ""

    def adb(self, *command: str) -> str:
        """The output of a command that has to succeed, within three minutes: an installation takes some seconds, and one on a device that stands still never ends."""
        done = self.ask(*command, seconds=180)
        if done.returncode != 0:
            raise AdbError(f"adb {' '.join(command)} failed: {done.stdout.strip()}")
        return done.stdout

    def ask(self, *command: str, seconds: float | None = None) -> subprocess.CompletedProcess:
        """The result of a command. One that does not end within the seconds has the code 124."""
        try:
            return subprocess.run(["adb", *command], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL, text=True, errors="replace", timeout=seconds)
        except subprocess.TimeoutExpired:
            return subprocess.CompletedProcess(command, 124, f"no answer within {seconds:.0f} seconds")

    def answers(self) -> bool:
        return self.ask("shell", "echo alive", seconds=float(os.environ.get("ALIVE_SECONDS", 15))).stdout.strip() == "alive"

    def comes_back(self, ended: float) -> tuple[float, float] | None:
        """How many seconds after the end of the run the device answers again, and how long Android has been running then, which tells a broken connection from a new
        start of Android. None when it does not answer in time."""
        while time.monotonic() - ended < LOSS_SECONDS:
            uptime = re.match(r"(\d+\.\d+) ", self.ask("shell", "cat /proc/uptime", seconds=LOSS_SECONDS).stdout)
            if uptime:
                return round(time.monotonic() - ended, 1), float(uptime.group(1))
            time.sleep(0.2)
        return None

    def shell(self, command: str) -> str:
        """The output of a command on the device, which may fail."""
        return self.ask("shell", command).stdout.replace("\r", "").strip()

    def write(self, limit: float) -> float | None:
        """How many seconds the storage of the device needed for a small write. None when it did not take it within the limit."""
        began = time.monotonic()
        done = self.ask("shell", WRITE, seconds=max(limit, 0))
        return None if done.returncode == 124 else time.monotonic() - began

    def install(self) -> None:
        self.serial = self.adb("get-serialno").strip()
        self.uninstall()
        self.shell("settings put global verifier_verify_adb_installs 0")
        self.adb("install", "-t", str(APP))
        self.adb("install", "-t", "-g", str(TESTS))
        # A line of the list is instrumentation:TEST_APP/RUNNER (target=APP).
        found = re.search(rf"^instrumentation:({re.escape(PACKAGE)}\S+) \(target=(\S+)\)$", self.shell("pm list instrumentation"), re.MULTILINE)
        if not found:
            raise AdbError("Android lists no test app after the installation.")
        self.tests, self.app = found.groups()
        if int(self.shell("getprop ro.build.version.sdk")) >= 35:
            self.shell(f"am set-debug-app {self.app}")

    def uninstall(self) -> None:
        packages = [line.removeprefix("package:") for line in self.shell("pm list packages").splitlines()]
        for package in packages:
            if package in (f"{PACKAGE}debug", f"{PACKAGE}debug.test"):
                self.ask("uninstall", package)
        self.shell("am clear-debug-app")

    @property
    def folder(self) -> str:
        return f"/sdcard/Android/media/{self.app}/additional_test_output"

    def start(self, arguments: dict[str, str]) -> subprocess.Popen:
        self.shell(f"rm -rf {self.folder}; mkdir -p {self.folder}")
        given = " ".join(f"-e {shlex.quote(name)} {shlex.quote(value)}" for name, value in {**arguments, "additionalTestOutputDir": self.folder}.items())
        return subprocess.Popen(["adb", "shell", f"am instrument -r -w {given} {self.tests}"], stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                stdin=subprocess.DEVNULL, text=True, errors="replace")

    def fetch(self, target: pathlib.Path, seconds: float | None = None) -> bool:
        """Copies the files that the tests wrote. False when they did not all arrive."""
        listed = self.ask("shell", f"ls {self.folder} 2> /dev/null", seconds=seconds)
        if listed.returncode == 124 or GONE.search(listed.stdout):
            return False
        if not listed.stdout.strip():
            return True
        target.mkdir(parents=True, exist_ok=True)
        pulled = self.ask("pull", f"{self.folder}/.", str(target), seconds=seconds)
        say(pulled.stdout.strip())
        return pulled.returncode == 0

    def screen(self) -> str:
        """The size and the density of the display, as "1080x2400@420". Empty when the device gives no answer."""
        answers = [self.ask("shell", f"wm {what}", seconds=30) for what in ("size", "density")]
        if any(answer.returncode != 0 or not answer.stdout.split() for answer in answers):
            return ""
        return "@".join(answer.stdout.split()[-1] for answer in answers)


class Connection:
    """Tells a device that was lost from a run that ended on the device.

    It holds a second connection to the device open, on which nothing happens. That one ends only when adb loses the device, also when the device is back a moment later:
    on Android 15 the connection has broken for less than a second in the middle of the tests (scripts/quiet_emulator_log.sh). A device that stands still does not end a
    connection, so it is asked for an answer when the tests have said nothing for a while."""

    def __init__(self, device: Device) -> None:
        self.device, self.heard, self.still = device, time.monotonic(), False
        # Why the run was ended here, in the words for its results. Empty when it was not.
        self.ended = ""
        self.interval, self.looked, self.process, self.new_ones = float(os.environ.get("INTERFACE_SECONDS", 5)), 0.0, "", 0
        self.quiet = float(os.environ.get("QUIET_SECONDS", 30))
        self.second = subprocess.Popen(["adb", "shell", "cat"], stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    def watch(self, run: subprocess.Popen) -> None:
        """Ends the run when the device stands still, and when its system interface crashes again and again."""
        while run.poll() is None:
            time.sleep(min(1.0, self.quiet, self.interval))
            if self.interface_does_not_stay():
                self.ended = f"The system interface of Android crashes again and again, and {self.new_ones} looks in a row found no process of it that stays."
                run.kill()
                return
            if time.monotonic() - self.heard < self.quiet:
                continue
            if self.device.answers() or self.device.answers():
                self.heard = time.monotonic()
            else:
                self.still = True
                run.kill()

    def interface_does_not_stay(self) -> bool:
        """Looks at the process of the system interface now and then. One that starts again by itself has a new process once and keeps it."""
        if time.monotonic() - self.looked < self.interval:
            return False
        self.looked = time.monotonic()
        process = self.device.ask("shell", f"pidof {SYSTEM_INTERFACE}", seconds=15)
        if process.returncode == 124 or GONE.search(process.stdout):
            return False
        # A look between two processes finds none, which is no sign of one that stays.
        found = process.stdout.strip()
        self.new_ones = self.new_ones + 1 if found != self.process or not found else 0
        self.process = found
        return self.new_ones >= NEW_ONES

    def lost(self) -> bool:
        """Whether adb lost the device, for a run that has ended without a word of Android."""
        if self.still:
            return True
        if self.ended:
            return False
        try:
            self.second.wait(LOSS_SECONDS)
            return True
        except subprocess.TimeoutExpired:
            return not self.device.answers()

    def close(self) -> None:
        self.second.kill()
        self.second.communicate()


def number_of_tests(count: int) -> str:
    return f"{count} {'test' if count == 1 else 'tests'}"


def moment_of_loss(test: str | None, before: list[Case], again: bool = False) -> str:
    """The sentence that names the test that ran when the emulator was lost, or the last one that had ended on it."""
    when = f"while {test} ran" if test else f"after {before[-1].full_name} had ended" if before else "before the first test"
    return f"The emulator was lost {'again ' if again else ''}{when}.".replace(PACKAGE, "")


def record(device: Device, cases: list[Case], test: str | None, announced: int | None, arguments: list[str], words: str, back: tuple[float, float] | None) -> None:
    """Writes a loss of the device down in the record of the job."""
    lost_emulators.add(lost_emulators.entry(test, announced, words, back, arguments, [case.record() for case in cases]))


def fetch_after_the_tests(device: Device, cases: list[Case], announced: int | None, arguments: list[str], good: bool) -> bool | None:
    """Fetches the files that the tests wrote, and returns whether the device still answers. Every test has its result by now, so a device that is lost here takes
    only the files with it. No test runs again for them, and the loss fails nothing. When a good run loses the file of NEEDED_FILE with its first device, the result is
    None, and the job starts the emulator again."""
    target = FILES / device.serial
    if device.fetch(target, seconds=180):
        return True
    ended = time.monotonic()
    words = device.ask("get-state", seconds=LOSS_SECONDS).stdout.strip()
    back = device.comes_back(ended)
    if back and device.fetch(target, seconds=180):
        return True
    needed = os.environ.get("NEEDED_FILE", "")
    if needed and good and os.environ.get("EMULATOR_ATTEMPT") == "1" and not any(FILES.rglob(needed)):
        # All tests run again on the new emulator, so the record keeps none of their results.
        record(device, [], "the copy of the files", None, arguments, words, back)
        say(f"::warning title=Lost emulator::The emulator was lost while the files of the tests were copied, and the job needs {needed}. "
            "It starts an emulator again once and runs the tests again.")
        pathlib.Path(os.environ.get("EMULATOR_READY_FILE", "build-log/emulator-ready")).unlink(missing_ok=True)
        return None
    record(device, cases, "the copy of the files", announced, arguments, words, back)
    line = "Every test has a result. Files that the tests wrote, such as pictures, are missing, because the emulator did not give them."
    say(f"::warning title=Missing files::{line}")
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
            summary.write(f"### Missing files\n\n{line}\n\n")
    return False


def report_loss(device: Device, kept: list[Case], run: Run, announced: int | None, arguments: list[str]) -> int:
    """Writes down that the device was lost, in the record of the job, its summary and its log, and returns the code of the script. The tests of kept had their result on
    an earlier emulator, and those of the run on this one."""
    ended, ran, done = time.monotonic(), run.open, [case for case in run.cases if case.outcome]
    cases = [*kept, *done]
    attempt, repeated = os.environ.get("EMULATOR_ATTEMPT", ""), any(argument.startswith("repeatTests=") for argument in arguments)
    words = device.ask("get-state", seconds=LOSS_SECONDS).stdout.strip()
    back = device.comes_back(ended)
    failed = any(case.outcome == "failed" for case in cases) or os.environ.get("EARLIER_FAILURE") == "1"
    again = attempt == "1" and not failed
    record(device, cases, ran.full_name if ran else None, announced, arguments, words, back)
    line = moment_of_loss(ran.full_name if ran else None, done, again=attempt == "2")
    whole = repeated or announced is None
    line += (f" {number_of_tests(len(cases))} had a result." if whole else f" {len(cases)} of {announced} tests had a result.") if cases else " No test had a result."
    if again:
        line += f" It is started again once and runs {'all tests' if whole or not cases else f'the other {number_of_tests(announced - len(cases))}'}."
    elif failed:
        line += " A test had failed before, so the job fails."
    else:
        line += " The job starts an emulator again only once, so it fails." if attempt == "2" else " The run fails."
    say(f"::{'warning' if again else 'error'} title=Lost emulator::{line}")
    say(f"adb says: {words}. " + (f"The device answered again after {back[0]} s, and Android had been running for {back[1]:.0f} s." if back else "The device did not answer again."))
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
            summary.write(f"### Lost emulator\n\n{line}\n\n")
    if back and device.app:
        # The pictures of the tests that have a result are only on this device.
        device.fetch(FILES / device.serial, seconds=60)
    if attempt and not failed:
        pathlib.Path(os.environ.get("EMULATOR_READY_FILE", "build-log/emulator-ready")).unlink(missing_ok=True)
        return LOST
    return 1


def main(arguments: list[str]) -> int:
    if any("=" not in argument or argument.startswith("-") for argument in arguments):
        print("Usage: scripts/run_tests_with_adb.py [NAME=VALUE...]", file=sys.stderr)
        return 2
    os.chdir(ROOT)
    missing = [str(path) for path in (APP, TESTS) if not path.is_file()]
    if missing:
        print(f"Missing: {', '.join(missing)}. Build them with ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest", file=sys.stderr)
        return 2
    values = {**read_arguments(ARGUMENTS), **dict(argument.split("=", 1) for argument in arguments)}
    # What the tests that ran before the emulator was lost gave. The runs of tests that are repeated give each test once for every run, so they begin again.
    if os.environ.get("EMULATOR_ATTEMPT") != "2":
        lost_emulators.LOG.unlink(missing_ok=True)
    loss = next((loss for loss in lost_emulators.read() if loss["arguments"] == arguments and "repeatTests" not in values), None)
    kept = [Case.of(record) for record in loss["results"]] if loss else []
    left = loss["announced"] - len(kept) if loss and loss["announced"] is not None else None
    notes = {"lost emulator": f"{moment_of_loss(loss['test'], kept)} {number_of_tests(len(kept))} had a result, and the others ran on a new one."} if loss else {}
    # The results of an earlier run are gone before anything can fail.
    for folder in (RESULTS, *(() if kept else (FILES,))):
        shutil.rmtree(folder, ignore_errors=True)
    RESULTS.mkdir(parents=True)

    log_folder = pathlib.Path(os.environ.get("DEVICE_LOG_FOLDER", "logcat"))
    device = Device()
    run = Run(ended=lambda case: say(f"{case.outcome:7} {case.seconds:6.1f} s  {case.full_name.removeprefix(PACKAGE)}"))
    try:
        device.install()
        if kept:
            names = lost_emulators.LOG.with_name("finished-tests.txt")
            names.write_text("".join(f"{case.full_name}\n" for case in kept), encoding="utf-8")
            device.adb("push", str(names), FINISHED)
            values.update(filter=",".join(name for name in (values.get("filter"), LEAVE_OUT) if name), finishedTests=FINISHED)
    except AdbError as failed:
        print(failed, file=sys.stderr, flush=True)
        if GONE.search(str(failed)) or not device.answers():
            return report_loss(device, kept, run, loss["announced"] if loss else None, arguments)
        return 1

    def finish(reason: str) -> list[Case]:
        """Writes the results and the log of each failed test, and returns the failed tests."""
        run.stop(reason)
        failed = [case for case in run.cases if case.outcome == "failed"]
        write()
        say_failed()
        for case in failed:
            log = log_of(case, log_folder)
            if log:
                name = re.sub(r"[^\w.\[\]-]", "_", f"logcat-{case.name}-{case.method}")[:200]
                (RESULTS / f"{name}.txt").write_text(log, encoding="utf-8")
        return failed

    def write() -> None:
        cases = [*kept, *(case for case in run.cases if case.outcome)]
        if cases:
            (RESULTS / f"TEST-{device.serial}.xml").write_bytes(as_xml(cases, device.serial, notes))

    def say_failed() -> None:
        # The log of the job names each failed test with the start of its failure.
        failed_tests.main([str(RESULTS)])
        sys.stdout.flush()

    def cut(*_: object) -> None:
        finish("It was stopped at its time limit.")
        sys.exit(143)

    ended = ""
    if left != 0:
        signal.signal(signal.SIGTERM, cut)
        wait_for_storage(log_folder, float(os.environ.get("STORAGE_SECONDS", "90")))
        wait_for_broadcasts(device, float(os.environ.get("BROADCAST_SECONDS", "150")))
        wait_for_rest(device, float(os.environ.get("REST_SECONDS", "45")), float(os.environ.get("STORAGE_SECONDS", "90")))
        connection = Connection(device)
        process = device.start(values)
        threading.Thread(target=connection.watch, args=(process,), daemon=True).start()
        for line in process.stdout:
            connection.heard = time.monotonic()
            # A line without its end is the last one of a connection that broke.
            if line.endswith("\n"):
                run.read(line)
        process.wait()
        signal.signal(signal.SIGTERM, signal.SIG_DFL)
        lost = not run.told() and connection.lost()
        connection.close()
        if lost:
            write()
            say_failed()
            return report_loss(device, kept, run, loss["announced"] if loss else run.announced, arguments)
        ended = connection.ended

    failed = finish(ended or run.reason())
    cases = [*kept, *run.cases]
    skipped = sum(1 for case in cases if case.outcome == "skipped")
    say(f"{len(cases)} tests, {len(failed)} failed, {skipped} skipped")
    if os.environ.get("SCREEN_AFTER"):
        # The job compares it with the screen of the run, also when the device is lost while the files are copied.
        pathlib.Path(os.environ["SCREEN_AFTER"]).write_text(device.screen(), encoding="utf-8")
    fault = " ".join(words for words in (run.fault() if left != 0 else "", ended) if words)
    if loss and not fault and left is not None and left != 0 and run.announced != left:
        fault = f"{left} tests had no result when the emulator was lost, and Android then announced {run.announced}."
    fetched = fetch_after_the_tests(device, cases, loss["announced"] if loss else run.announced, arguments, not fault and not failed)
    if fetched is None:
        return LOST
    if fetched:
        device.uninstall()
    if loss:
        say(notes["lost emulator"])
    if fault:
        say(f"::error::{fault}")
    return 1 if fault or failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
