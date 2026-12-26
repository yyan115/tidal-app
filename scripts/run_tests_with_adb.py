#!/usr/bin/env python3
"""Installs the app and the test app on the emulator, runs the device tests and writes their results as the Android plugin of Gradle writes them.

The checks build both apps once, in a job of their own, and many jobs run the tests. With Gradle, each of these jobs restored the libraries of the build, about three
gigabytes, and started Gradle twice, only to install two files and to start one command. This script does on the device what the task connectedDebugAndroidTest does:

  1. It removes what an earlier run left, turns the check of installed files off, and marks the app as the one that is debugged from Android 15 on.
  2. It installs the app, and the test app with its permissions granted, and waits until Android has read the storage of the device after its start.
  3. It starts "am instrument" and reads the state of each test from its output. The time of a test is the time between its start and its end in that output.
  4. It fetches the files that the tests wrote into the folder additionalTestOutputDir, such as pictures.
  5. It uninstalls both apps, so that the next run starts without data.

The arguments of every run, such as the time limit of a test and the listener for the debug log, are in app/device-tests.properties, which the build file of the app reads
as well.

The run passes only when Android says that it ended, every test that was announced has a result, there is at least one, and none failed. When the process of the app ends
in the middle, the test that ran then gets the failure. A run that is stopped at its time limit writes the results that it has.

Usage: scripts/run_tests_with_adb.py [NAME=VALUE...]
Each NAME=VALUE is an argument of the test runner, such as class=io.github.yyan115.opentune.HomeTopTest, and takes the place of the one in app/device-tests.properties.
The app and the test app are built before, with ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest. The data of the debug app on the device are lost.
DEVICE_LOG_FOLDER is the folder with the log of the device that the job writes, logcat when it is not set. The part of each failed test is cut out of it.
STORAGE_SECONDS limits the wait for the end of the reading of the storage, 90 when it is not set.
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
import time
import xml.etree.ElementTree as ET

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

# Android reads the storage once after each start, in its own time, and puts its list of the media files in order. A file that an app adds in that moment loses its entry,
# and the app cannot open it any more. On the emulators this ended up to 40 seconds after the first test had started. The media provider writes the end into the log:
# Android 10 and 11 the end of the message that asked for it, the later versions what was found.
STORAGE_READ = re.compile(r"MediaProvider: (?:Scanned external_primary due to REASON_MOUNTED|End Intent \{ act=android\.intent\.action\.MEDIA_MOUNTED)")


def say(text: str) -> None:
    print(text, flush=True)


class Case:
    """A test with its result. The outcome is empty while the test runs."""

    def __init__(self, name: str, method: str, began: float):
        self.name, self.method, self.began = name, method, began
        self.outcome, self.text, self.seconds = "", "", 0.0

    def end(self, outcome: str, text: str, now: float) -> None:
        self.outcome, self.text, self.seconds = outcome, text.strip(), now - self.began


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
        elif head == "INSTRUMENTATION_STATUS_CODE":
            self.state(int(rest))
        elif head == "INSTRUMENTATION_RESULT":
            self.keep(self.result, rest)
        elif head == "INSTRUMENTATION_CODE":
            self.code, self.last = int(rest), None
        elif line.startswith(("INSTRUMENTATION_FAILED", "INSTRUMENTATION_ABORTED")):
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


def as_xml(cases: list[Case], device: str) -> bytes:
    """The results in the form of the Android plugin: a test suite for each class, with the time of each test."""
    now = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%S")

    def counts(of: list[Case]) -> dict[str, str]:
        outcomes = [case.outcome for case in of]
        return {"tests": str(len(of)), "failures": str(outcomes.count("failed")), "errors": "0", "skipped": str(outcomes.count("skipped")),
                "time": f"{sum(case.seconds for case in of):.3f}", "timestamp": now, "hostname": "localhost"}

    root = ET.Element("testsuites", counts(cases))
    for name in sorted({case.name for case in cases}):
        of = [case for case in cases if case.name == name]
        suite = ET.SubElement(root, "testsuite", {"name": name, **counts(of)})
        ET.SubElement(ET.SubElement(suite, "properties"), "property", {"name": "device", "value": device})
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


class Device:
    """The emulator with the app and the test app, through adb."""

    def __init__(self) -> None:
        self.app = self.tests = ""
        self.serial = self.adb("get-serialno").strip()

    def adb(self, *command: str) -> str:
        """The output of a command that has to succeed."""
        done = self.ask(*command)
        if done.returncode != 0:
            raise SystemExit(f"adb {' '.join(command)} failed: {done.stdout.strip()}")
        return done.stdout

    def ask(self, *command: str) -> subprocess.CompletedProcess:
        return subprocess.run(["adb", *command], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL, text=True, errors="replace")

    def shell(self, command: str) -> str:
        """The output of a command on the device, which may fail."""
        return self.ask("shell", command).stdout.replace("\r", "").strip()

    def install(self) -> None:
        self.uninstall()
        self.shell("settings put global verifier_verify_adb_installs 0")
        self.adb("install", "-t", str(APP))
        self.adb("install", "-t", "-g", str(TESTS))
        # A line of the list is instrumentation:TEST_APP/RUNNER (target=APP).
        found = re.search(rf"^instrumentation:({re.escape(PACKAGE)}\S+) \(target=(\S+)\)$", self.shell("pm list instrumentation"), re.MULTILINE)
        if not found:
            raise SystemExit("Android lists no test app after the installation.")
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

    def fetch(self, target: pathlib.Path) -> None:
        if self.shell(f"ls {self.folder} 2> /dev/null"):
            target.mkdir(parents=True, exist_ok=True)
            say(self.ask("pull", f"{self.folder}/.", str(target)).stdout.strip())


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
    # The results of an earlier run are gone before anything can fail.
    for folder in (RESULTS, FILES):
        shutil.rmtree(folder, ignore_errors=True)
    RESULTS.mkdir(parents=True)

    log_folder = pathlib.Path(os.environ.get("DEVICE_LOG_FOLDER", "logcat"))
    device = Device()
    device.install()
    wait_for_storage(log_folder, float(os.environ.get("STORAGE_SECONDS", "90")))
    run = Run(ended=lambda case: say(f"{case.outcome:7} {case.seconds:6.1f} s  {case.name.removeprefix(PACKAGE)}#{case.method}"))

    def finish(reason: str) -> list[Case]:
        """Writes the results and the log of each failed test, and returns the failed tests."""
        run.stop(reason)
        failed = [case for case in run.cases if case.outcome == "failed"]
        if run.cases:
            (RESULTS / f"TEST-{device.serial}.xml").write_bytes(as_xml(run.cases, device.serial))
        for case in failed:
            log = log_of(case, log_folder)
            if log:
                name = re.sub(r"[^\w.\[\]-]", "_", f"logcat-{case.name}-{case.method}")[:200]
                (RESULTS / f"{name}.txt").write_text(log, encoding="utf-8")
        return failed

    def cut(*_: object) -> None:
        finish("It was stopped at its time limit.")
        sys.exit(143)

    signal.signal(signal.SIGTERM, cut)
    process = device.start(values)
    for line in process.stdout:
        run.read(line)
    process.wait()
    signal.signal(signal.SIGTERM, signal.SIG_DFL)

    failed = finish(run.reason())
    skipped = sum(1 for case in run.cases if case.outcome == "skipped")
    say(f"{len(run.cases)} tests, {len(failed)} failed, {skipped} skipped")
    device.fetch(FILES / device.serial)
    device.uninstall()
    fault = run.fault()
    if fault:
        say(f"::error::{fault}")
    return 1 if fault or failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
