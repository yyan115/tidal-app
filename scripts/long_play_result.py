#!/usr/bin/env python3
"""Holds a long play run to its budgets, and writes the result as a test result file and as a summary.

LongPlayTest plays songs back to back with the fake TIDAL and writes what it measured into long-play.json. The test itself ends when a song is skipped or when
the sound stops. This script judges the numbers, which say something only after the whole run. The budgets are in .github/time-budgets.json under "long_play",
one for each number and version of Android, and .github/limits.json lets them only go down:
  java_kb_per_minute, native_kb_per_minute, process_kb_per_minute
      The growth of the Java heap after a collection, of what is allocated in the native heap and of all memory that is the own of the process, in the steady part of
      the run. The last one also holds what the first two leave out, such as the stacks of the threads and the memory of the graphics. It is the private dirty memory with
      the native heap counted by what is allocated in it, and the share of the process in the swapped out pages (LongPlayMeasure says why). Each reading has the parts
      of the memory of the process as Android divides it (Debug.MemoryInfo). The summary lists what each of them grew by, and a run whose process grew too much names
      what grew the most.
  threads_per_minute
      The growth of the number of threads. A thread costs little memory on one version of Android and much on another one, and its number is exact on both.
  processor_seconds_per_minute
      The processor time of the process for a minute of playback in the steady part, on the emulator of the CI. The screen of the app is on, and the fake
      TIDAL runs in the same process. The machines of the CI differ, and clean runs on Android 10 took from 0.6 to 1.7 seconds, so this budget finds work that
      never ends and not a small loss of speed.
  kb_per_song
      What the fake TIDAL served for one song, for the song that took the most.
  cache_percent_of_data
      The size of the cache of the app after the run, as a share of what the fake TIDAL served. The cache holds what was loaded once, so it is never larger. In
      a run of more than an hour the cache reaches its own limit and the share falls.
  files_kb
      The size of every other file of the app after a run of the night: its database, its settings and its log. The test writes the log of the database of the library
      back before it counts, so the size does not depend on when SQLite last did that. A longer run may hold more in proportion.

The growth is the slope of the readings and not the difference between the end and the start, so a longer run is held to the same budget. The first fifth of the
run is left out, because the code is compiled and the caches fill then. The Java heap of a clean run is not flat: the cache keeps an entry for each of its files until it
is full, the app keeps the address of the songs that played last, and the player keeps a little of every song that it prepared, which is about 5 kB for a song of the
run. The slope is the middle one of the slopes between every two readings (the estimator of Theil and Sen), so a single reading that a collection or a burst of work
moved does not change it.

A budget comes from the clean runs of its version, three or more of the length of the night: the highest number that they measured, on top of it the distance between
the highest and the lowest one, and the sum rounded up to two digits (limit_from). So a run fails when it is further above the clean runs than these are from
each other. scripts/test_long_play_result.py holds the numbers of the clean runs and compares the budgets with them.

Usage: scripts/long_play_result.py REPORT --android VERSION [--budgets FILE] [--junit FILE]
The result file is written as the files of the device tests are, so that scripts/record_tests.py puts it into the record of the night. The script ends with 1 when
a number is over its budget, and with 2 when the report or a budget is missing.
"""
import argparse
import json
import math
import os
import pathlib
import statistics
import sys
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parent.parent
CLASS = "io.github.yyan115.opentune.LongPlay"
WARMUP_SHARE = 0.2
# A slope over less time follows the noise of the readings. In a clean run of three hours on Android 10 the native heap had slopes from -44 to 50 kB a minute over parts of
# 24 minutes, and from -27 to 21 over parts of 36 minutes, which is the steady part of the run of the night.
FEWEST_STEADY_MINUTES = 35
# The length of the run of the night, which the size of the files belongs to.
NIGHT_MINUTES = 45
# Clean runs end with the number of threads that they began with. One thread more or less over the run is no leak, and a thread for every twentieth song is one.
SMALLEST_BUDGET = 0.1
SERIES = {"java_kb_per_minute": "java_kb", "native_kb_per_minute": "native_kb", "process_kb_per_minute": "process_kb", "threads_per_minute": "threads"}
# The parts of the memory of the process that LongPlayMeasure writes into each reading, by their names in Debug.MemoryInfo and in the words of the summary. The
# number of the process counts the parts of COUNTED_PARTS, and in place of the pages of the native heap and of the swapped out pages the numbers of COUNTED_NUMBERS.
PARTS = {"java-heap": "Java heap", "native-heap": "pages of the native heap", "code": "code", "stack": "stacks", "graphics": "graphics",
         "private-other": "other memory of its own", "system": "share of the system", "total-swap": "swapped out, each page whole",
         "total-pss": "all with the share of the system"}
COUNTED_PARTS = ("java-heap", "code", "stack", "graphics", "private-other")
COUNTED_NUMBERS = {"native_kb": "allocated native heap", "swap_share_kb": "share of the process in the swapped out pages"}
# The number, the check that holds it, and its words in the summary.
CHECKS = {
    "java_kb_per_minute": ("theJavaHeapStaysSteady", "Growth of the Java heap", "kB a minute"),
    "native_kb_per_minute": ("theNativeHeapStaysSteady", "Growth of the native heap", "kB a minute"),
    "process_kb_per_minute": ("theMemoryOfTheProcessStaysSteady", "Growth of the memory of the process", "kB a minute"),
    "threads_per_minute": ("theNumberOfThreadsStaysSteady", "Growth of the number of threads", "a minute"),
    "processor_seconds_per_minute": ("theProcessorTimeStaysInItsBudget", "Processor time", "s for a minute of playback"),
    "kb_per_song": ("theDataOfEverySongStaysInItsBudget", "Data of the song that took the most", "kB"),
    "cache_percent_of_data": ("theCacheHoldsEverySongOnce", "Cache", "percent of the data"),
    "files_kb": ("theOtherFilesStaySmall", "Other files of the app", "kB"),
}


class Unusable(Exception):
    """The report or the budgets do not give a verdict."""


def slope(points: list[tuple[float, float]]) -> float:
    """The middle one of the slopes between every two points."""
    return statistics.median((later[1] - earlier[1]) / (later[0] - earlier[0])
                             for index, earlier in enumerate(points) for later in points[index + 1:] if later[0] > earlier[0])


def limit_from(values: list[float]) -> float:
    """The budget that clean runs give: the highest number and on top of it the distance between the highest and the lowest one, rounded up to two digits."""
    if len(values) < 3:
        raise Unusable(f"{len(values)} clean runs do not show how far runs are from each other. Three are needed.")
    limit = max(max(values) + max(values) - min(values), SMALLEST_BUDGET)
    step = math.floor(math.log10(limit)) - 1
    return round(math.ceil(round(limit / 10 ** step, 6)) * 10 ** step, 6)


def steady(report: dict) -> list[dict]:
    """The readings after the warm-up."""
    readings = report["readings"]
    if not readings:
        raise Unusable("The run has no reading of the memory.")
    warmup = readings[-1]["ms"] * WARMUP_SHARE
    kept = [reading for reading in readings if reading["ms"] >= warmup]
    minutes = (kept[-1]["ms"] - kept[0]["ms"]) / 60_000
    if minutes < FEWEST_STEADY_MINUTES:
        raise Unusable(f"The steady part of the run has {minutes:.0f} minutes, and a verdict needs {FEWEST_STEADY_MINUTES}. Play for {NIGHT_MINUTES} minutes or more.")
    return kept


def measure(report: dict) -> dict[str, float]:
    """The numbers of the run that have a budget."""
    if report["broken"]:
        raise Unusable(f"The run broke a rule and ended early, so its numbers are not judged: {report['broken'][0]}")
    kept = steady(report)
    numbers = {name: slope([(reading["ms"] / 60_000, reading[series]) for reading in kept]) for name, series in SERIES.items()}
    numbers["processor_seconds_per_minute"] = (kept[-1]["processor_ms"] - kept[0]["processor_ms"]) / 1000 / ((kept[-1]["ms"] - kept[0]["ms"]) / 60_000)
    served = report["served"]
    if not served:
        raise Unusable("The fake TIDAL served no song.")
    numbers["kb_per_song"] = max(served.values()) / 1024
    numbers["cache_percent_of_data"] = 100 * report["files"].get("cache", 0) / sum(served.values())
    nights = max(1, report["readings"][-1]["ms"] / 60_000 / NIGHT_MINUTES)
    numbers["files_kb"] = sum(size for name, size in report["files"].items() if name != "cache") / 1024 / nights
    return numbers


def parts_of(report: dict) -> dict[str, tuple[int, int, float]]:
    """Each part of the memory of the process, by its words, at the start and at the end of the steady part, and its growth in kilobytes a minute."""
    kept = steady(report)
    series = {words: [reading["parts_kb"][name] for reading in kept] for name, words in PARTS.items()}
    series |= {words: [reading[name] for reading in kept] for name, words in COUNTED_NUMBERS.items()}
    return {words: (values[0], values[-1], slope([(reading["ms"] / 60_000, value) for reading, value in zip(kept, values)])) for words, values in series.items()}


def budgets_of(budgets: dict, android: str) -> dict[str, float]:
    """The budget of every number for a version of Android."""
    listed = budgets.get("long_play") or {}
    missing = [name for name in CHECKS if android not in (listed.get(name) or {})]
    if missing:
        raise Unusable(f"Android {android} has no budget for {', '.join(missing)} in .github/time-budgets.json.")
    return {name: float(listed[name][android]) for name in CHECKS}


def judge(numbers: dict[str, float], limits: dict[str, float]) -> dict[str, str | None]:
    """Each check by its name, with None when it passed or the reason."""
    return {check: f"{words}: {numbers[name]:.2f} {unit}, and the budget is {limits[name]:g}" if numbers[name] > limits[name] else None
            for name, (check, words, unit) in CHECKS.items()}


def name_the_part(checks: dict[str, str | None], report: dict) -> dict[str, str | None]:
    """The checks, with the part of the memory that grew the most added to the reason of a process that grew too much."""
    process = CHECKS["process_kb_per_minute"][0]
    if not checks[process]:
        return checks
    counted = [PARTS[name] for name in COUNTED_PARTS] + list(COUNTED_NUMBERS.values())
    parts = parts_of(report)
    words, (start, end, _) = max(((words, parts[words]) for words in counted), key=lambda item: item[1][1] - item[1][0])
    return checks | {process: f"{checks[process]}. What grew the most is the {words}, by {end - start:,} kB"}


def by_the_part(report: dict) -> list[str]:
    """A row for each part of the memory of the process over the steady part."""
    rows = ["| Part | After the warm-up | At the end | Growth |", "| --- | ---: | ---: | ---: |"]
    return rows + [f"| {words} | {start:,} kB | {end:,} kB | {growth:.1f} kB a minute |" for words, (start, end, growth) in parts_of(report).items()]


def at_minute(readings: list[dict], minute: int, name: str) -> float:
    """The number at a minute of the run, on the line between the readings around it."""
    ms = minute * 60_000
    after = next(index for index, reading in enumerate(readings) if reading["ms"] >= ms)
    if after == 0:
        return readings[0][name]
    left, right = readings[after - 1], readings[after]
    return left[name] + (right[name] - left[name]) * (ms - left["ms"]) / (right["ms"] - left["ms"])


def by_the_minute(readings: list[dict]) -> list[str]:
    """A row for each minute of playback: the processor time in it, and the memory at its end."""
    rows = ["| Minute | Processor time | Java heap | Native heap | Process | Threads |", "| ---: | ---: | ---: | ---: | ---: | ---: |"]
    for minute in range(1, int(readings[-1]["ms"] / 60_000) + 1):
        used = (at_minute(readings, minute, "processor_ms") - at_minute(readings, minute - 1, "processor_ms")) / 1000
        memory = " | ".join(f"{at_minute(readings, minute, series):.0f} kB" for series in SERIES.values() if series.endswith("_kb"))
        rows.append(f"| {minute} | {used:.1f} s | {memory} | {at_minute(readings, minute, 'threads'):.0f} |")
    return rows


def by_the_song(served: dict[str, int]) -> list[str]:
    """The bytes of the songs in their order. Songs in a row that took the same are one row."""
    rows, start = ["| Songs | Bytes of each |", "| --- | ---: |"], 0
    sizes = [size for _, size in sorted(served.items(), key=lambda item: int(item[0]))]
    for index in range(1, len(sizes) + 1):
        if index == len(sizes) or sizes[index] != sizes[start]:
            rows.append(f"| {start + 1 if index - start == 1 else f'{start + 1} to {index}'} | {sizes[start]:,} |")
            start = index
    return rows


def summary(report: dict, numbers: dict[str, float], limits: dict[str, float], checks: dict[str, str | None], android: str) -> str:
    rows = [f"| {words} | {numbers[name]:.2f} {unit} | {limits[name]:g} | {'over the budget' if checks[check] else 'passed'} |"
            for name, (check, words, unit) in CHECKS.items()]
    files = [f"| {name} | {size / 1024:.0f} kB |" for name, size in sorted(report["files"].items())]
    return "\n".join([
        f"### Long play, Android {android}", "",
        f"{report['played']} songs played to their end in {report['readings'][-1]['ms'] / 60_000:.0f} minutes. The longest silence was {report['longest_silence_ms']} ms.", "",
        "| Number | Measured | Budget | Result |", "| --- | ---: | ---: | --- |", *rows, "",
        "<details><summary>Parts of the memory of the process</summary>", "", *by_the_part(report), "", "</details>", "",
        "<details><summary>Every minute</summary>", "", *by_the_minute(report["readings"]), "", "</details>", "",
        "<details><summary>Data of every song</summary>", "", *by_the_song(report["served"]), "",
        f"Every other answer of the fake TIDAL took {report['served_otherwise']:,} bytes.", "", "</details>", "",
        "<details><summary>Files of the app</summary>", "", "| Folder | Size |", "| --- | ---: |", *files, "", "</details>", ""])


def junit(checks: dict[str, str | None]) -> ET.ElementTree:
    suite = ET.Element("testsuite", name="LongPlay", tests=str(len(checks)), failures=str(sum(1 for reason in checks.values() if reason)))
    for name, reason in checks.items():
        case = ET.SubElement(suite, "testcase", classname=CLASS, name=name, time="0")
        if reason:
            ET.SubElement(case, "failure", message=reason).text = reason
    return ET.ElementTree(suite)


def main(arguments: list[str]) -> int:
    parser = argparse.ArgumentParser(description="Holds a long play run to its budgets.")
    parser.add_argument("report")
    parser.add_argument("--android", required=True)
    parser.add_argument("--budgets", default=str(ROOT / ".github" / "time-budgets.json"))
    parser.add_argument("--junit")
    options = parser.parse_args(arguments)
    try:
        path = pathlib.Path(options.report)
        if not path.is_file():
            raise Unusable(f"The long play run wrote no report, {path} is missing.")
        report = json.loads(path.read_text(encoding="utf-8"))
        numbers = measure(report)
        print("Measured: " + json.dumps({name: round(value, 2) for name, value in numbers.items()}))
        limits = budgets_of(json.loads(pathlib.Path(options.budgets).read_text(encoding="utf-8")), options.android)
    except Unusable as error:
        print(f"::error::{error}")
        return 2
    checks = name_the_part(judge(numbers, limits), report)
    text = summary(report, numbers, limits, checks, options.android)
    print(text)
    for reason in filter(None, checks.values()):
        print(f"::error::Android {options.android}: {reason}.")
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as target:
            target.write(text + "\n")
    if options.junit:
        pathlib.Path(options.junit).parent.mkdir(parents=True, exist_ok=True)
        junit(checks).write(options.junit, encoding="utf-8", xml_declaration=True)
    return 1 if any(checks.values()) else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
