"""Reads what the test that holds the app on the fake TIDAL reported while the Monkey ran, and judges it, for scripts/monkey_result.py.

The test MonkeyHolderTest writes status lines, which the runner of Android prints at once:
  monkey.page      the page that the app showed, once a second
  monkey.frozen    the main thread gave no answer for five seconds, with its stack in the lines after it
  monkey.slowest   the longest time that the main thread took for an answer
  monkey.asked     a request to a server outside the phone, which was refused, with the class of the app that made it
  monkey.restored  the run signed the listener in again, turned the offline mode off or opened the app anew
Android waits 60 seconds for the answer to a touch when the app is under test, not five, and it ends the test then and does not tell the Monkey. The test
watches the main thread itself for that reason, and the result of the runner (keyDispatchingTimedOut) is read as well.
"""
import collections
import dataclasses
import re

PLAYER = "Full player"
# What the test calls the time in which no window of the app was in front, and a page that is on its way in or out. Neither counts as a page that was reached.
OUTSIDE = "Not in front"
UNKNOWN = "Other page"
# The share of the time in which a window of the app has to be in front. It was 98 to 100 percent in the full runs. In one more run Android left the app without a
# window after eight minutes, and the touches went to the home screen for the rest of the run, 62 percent of it, while every other check passed.
IN_FRONT = 0.9
# A touch can turn these two on in the settings: the check for a new release asks GitHub, and the scrobbling asks the server that was typed. The way out of
# the phone is closed for them too, so they reach nothing. Every other request to a server outside the phone is a fault.
STARTED_BY_TOUCH = {"UpdateChecker": "the check for a new release", "Scrobbler": "the scrobbling"}

STATUS = re.compile(r"^INSTRUMENTATION_STATUS: monkey\.(\w+)=(.*)")
RESULT = re.compile(r"^INSTRUMENTATION_RESULT: (shortMsg|longMsg)=(.*)")
ERROR = re.compile(r"^(?:INSTRUMENTATION_STATUS: stack=|Error in )(.*)")
REFUSED = re.compile(r"^(\S+) refused (\S+)")


@dataclasses.dataclass
class Holder:
    pages: collections.Counter = dataclasses.field(default_factory=collections.Counter)
    asked: collections.Counter = dataclasses.field(default_factory=collections.Counter)
    restored: collections.Counter = dataclasses.field(default_factory=collections.Counter)
    frozen: list[str] | None = None
    slowest: str = ""
    ready: bool = False
    passed: bool = False
    reason: str = ""

    def reached(self) -> list[str]:
        """The pages of the app, the one with the most time first."""
        return [page for page, _ in self.pages.most_common() if page not in (OUTSIDE, UNKNOWN)]


def read_holder(text: str) -> Holder:
    """What the output of the runner says."""
    found = Holder()
    lines = [line.rstrip("\r") for line in text.splitlines()]
    messages = {}
    for number, line in enumerate(lines):
        if match := STATUS.match(line):
            what, value = match.groups()
            if what == "page":
                found.pages[value] += 1
            elif what in ("asked", "restored"):
                getattr(found, what)[value] += 1
            elif what == "frozen":
                found.frozen = [value, *lines_until_the_next_report(lines, number)]
            elif what == "slowest":
                found.slowest = value
            elif what == "ready":
                found.ready = True
        elif match := RESULT.match(line):
            messages[match.group(1)] = match.group(2)
        elif (match := ERROR.match(line)) and not found.reason:
            found.reason = match.group(1)
        elif line == "OK (1 test)":
            found.passed = True
    if messages:
        found.reason = ", ".join(messages.values())
    if messages.get("shortMsg") == "keyDispatchingTimedOut" and found.frozen is None:
        found.frozen = [messages.get("longMsg", "keyDispatchingTimedOut")]
    return found


def lines_until_the_next_report(lines: list[str], number: int) -> list[str]:
    more = []
    for line in lines[number + 1:]:
        if line.startswith("INSTRUMENTATION_"):
            break
        more.append(line.strip())
    return more


def read_network(text: str) -> dict[str, int | None]:
    """The packets to a place outside the phone that each firewall refused, or None for one that could not be read."""
    return {match.group(1): int(match.group(2)) if match.group(2).isdigit() else None for match in map(REFUSED.match, text.splitlines()) if match}


def checks(found: Holder, network: dict[str, int | None], pages: int, cut_short: bool) -> dict[str, tuple[str, list[str]] | None]:
    """Each check by name, with None when it passed, or the reason and the lines of detail. A run that a crash or a frozen app [cut_short] may not have come to
    the pages yet, so a page that is missing says nothing then and its check is left out."""
    result: dict[str, tuple[str, list[str]] | None] = {}
    if found.ready and found.passed:
        result["theFakeTidalIsThereToTheEnd"] = None
    else:
        result["theFakeTidalIsThereToTheEnd"] = (f"The test that holds the app on the fake TIDAL did not run to its end: {found.reason or 'no reason was given'}", [])
    reached = found.reached()
    if PLAYER in reached:
        result["theFullPlayerIsReached"] = None
    elif not cut_short:
        result["theFullPlayerIsReached"] = (f"The touches never opened the full player. They reached: {', '.join(reached) or 'no page'}", [])
    seconds = sum(found.pages.values())
    inside = seconds - found.pages[OUTSIDE]
    if seconds and inside >= IN_FRONT * seconds:
        result["theAppIsInFront"] = None
    elif not cut_short:
        result["theAppIsInFront"] = (f"The app was in front at {inside} of {seconds} readings of the page, and {IN_FRONT:.0%} of them are needed", [])
    if len(reached) >= pages:
        result["enoughPagesAreReached"] = None
    elif not cut_short:
        result["enoughPagesAreReached"] = (f"The touches reached {len(reached)} pages, and a run has to reach {pages}: {', '.join(reached) or 'no page'}", [])
    servers = [f"{name}, {count} times" for name, count in found.asked.items() if name.rsplit(" by ", 1)[-1] not in STARTED_BY_TOUCH]
    unread = [table for table, packets in network.items() if packets is None] if network else ["no firewall"]
    packets = sum(packets or 0 for packets in network.values())
    faults = [f"The app asked a server outside the phone: {', '.join(servers)}"] if servers else []
    faults += [f"The firewall refused {packets} packets that the app sent to a place outside the phone"] if packets else []
    faults += [f"The packets that the firewall refused could not be read: {', '.join(unread)}"] if unread else []
    result["onlyTheFakeTidalIsAsked"] = (". ".join(faults), []) if faults else None
    return result


def summary(found: Holder, pages: int) -> list[str]:
    """The lines about the pages and the servers for the summary of the job."""
    seconds = sum(found.pages.values())
    text = [f"The touches reached {len(found.reached())} pages, and a run has to reach {pages}. The page was read once a second, {seconds} times.", "",
            "| Page | Times |", "| --- | --- |", *[f"| {page} | {count} |" for page, count in found.pages.most_common()], ""]
    if found.slowest:
        text += [f"The slowest answer of the main thread took about {found.slowest}, and the limit is 5000 ms.", ""]
    if found.restored:
        text += ["Restored during the run: " + ", ".join(f"{what} {count} times" for what, count in found.restored.items()) + ".", ""]
    for name, count in found.asked.items():
        host, _, by = name.rpartition(" by ")
        text += [f"A request to {host} was refused {count} times. It came from {STARTED_BY_TOUCH.get(by, by)}.", ""]
    return text
