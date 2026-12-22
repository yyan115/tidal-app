import contextlib
import email.message
import io
import json
import os
import pathlib
import shutil
import tempfile
import unittest
import urllib.error
from unittest import mock

import yaml

import known_weaknesses

ROOT = pathlib.Path(__file__).resolve().parent.parent
GUAVA, OKHTTP = "com.google.guava:guava:33.3.1-android", "com.squareup.okhttp3:okhttp:5.4.0"
LOGBACK, JSOUP = "ch.qos.logback:logback-core:1.3.16", "org.jsoup:jsoup:1.15.1"
# What OSV answered on 2026-12-23 to the question for each of these versions.
ANSWERS = {
    GUAVA: {"vulns": [{"id": "GHSA-xxph-c9ww-hj94", "modified": "2026-12-01T16:30:34.141113Z"}]},
    OKHTTP: {},
    LOGBACK: {"vulns": [{"id": "GHSA-jhq6-gfmj-v8fx", "modified": "2026-09-10T03:50:50.074688Z"},
                        {"id": "GHSA-p47f-322f-whfh", "modified": "2026-09-10T03:50:47.152421Z"},
                        {"id": "GHSA-qqpg-mvqg-649v", "modified": "2026-09-10T03:50:33.725359Z"}]},
    JSOUP: {"vulns": [{"id": "GHSA-65r4-943x-97jj", "modified": "2026-10-05T22:45:05.710363Z"},
                      {"id": "GHSA-gp7f-rwcx-9369", "modified": "2026-09-10T03:49:45.687546Z"},
                      {"id": "GHSA-pmhh-3w7g-xqp8", "modified": "2026-09-10T03:50:53.809983Z"}]},
}
APP_LOCKS = f"""# This is a Gradle generated file for dependency locking.
{GUAVA}=debugRuntimeClasspath,releaseRuntimeClasspath
{OKHTTP}=releaseCompileClasspath,releaseRuntimeClasspath
{JSOUP}=debugUnitTestRuntimeClasspath
empty=androidApis
"""
# Gradle records the description of a version that it read and did not choose. Only logback-core has a file of its own here.
CHECKSUMS = """<?xml version="1.0" encoding="UTF-8"?>
<verification-metadata xmlns="https://schema.gradle.org/dependency-verification"><components>
<component group="ch.qos.logback" name="logback-core" version="1.3.16"><artifact name="logback-core-1.3.16.jar"/></component>
<component group="com.google.guava" name="guava" version="18.0"><artifact name="guava-18.0.pom"/></component>
</components></verification-metadata>
"""
LOGBACK_REASON = f"{LOGBACK} | GHSA-jhq6-gfmj-v8fx GHSA-p47f-322f-whfh GHSA-qqpg-mvqg-649v | No log server.\n"
GUAVA_REASON = f"{GUAVA} | GHSA-xxph-c9ww-hj94 | The function is not in the app.\n"


class Service:
    """Stands in for OSV. It answers from the recorded answers and keeps what it was asked. An error in [troubles] is raised before an answer comes."""

    def __init__(self, answers=None, troubles=()):
        self.answers = ANSWERS if answers is None else answers
        self.troubles = list(troubles)
        self.requests = []

    def __call__(self, request, timeout):
        self.requests.append(request)
        if self.troubles:
            trouble = self.troubles.pop(0)
            if isinstance(trouble, bytes):
                return io.BytesIO(trouble)
            raise trouble
        results = []
        for query in json.loads(request.data)["queries"]:
            answer = self.answers[f"{query['package']['name']}:{query['version']}"]
            results.append(answer[query.get("page_token", "")] if "" in answer else answer)
        return io.BytesIO(json.dumps({"results": results}).encode())


def status(code: int) -> urllib.error.HTTPError:
    return urllib.error.HTTPError(known_weaknesses.SERVICE, code, "refused", email.message.Message(), io.BytesIO())


class KnownWeaknesses(unittest.TestCase):
    """A library of the app with a known weakness fails the check until it is raised or has a written reason. No answer is no good answer."""

    def setUp(self):
        self.root = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root)
        for name, text in {"app/gradle.lockfile": APP_LOCKS, "buildscript-gradle.lockfile": f"{OKHTTP}=classpath\n", "gradle/verification-metadata.xml": CHECKSUMS,
                           "app/build/gradle.lockfile": "a:copy:1=x\n", "scripts/known-weaknesses.txt": "# Reasons\n" + LOGBACK_REASON}.items():
            (self.root / name).parent.mkdir(parents=True, exist_ok=True)
            (self.root / name).write_text(text, encoding="utf-8")

    def reasons(self, *lines: str) -> None:
        (self.root / "scripts/known-weaknesses.txt").write_text("".join(lines), encoding="utf-8")

    def check(self, service: Service) -> tuple[int, str]:
        output, self.waits = io.StringIO(), []
        summary = self.root / "summary.md"
        with (mock.patch("urllib.request.urlopen", service), mock.patch("time.sleep", self.waits.append), mock.patch.object(known_weaknesses, "ROOT", self.root),
              mock.patch.dict(os.environ, {"GITHUB_STEP_SUMMARY": str(summary)}), contextlib.redirect_stdout(output)):
            return known_weaknesses.main(), output.getvalue()

    def test_a_weak_library_of_the_app_fails_and_one_of_the_build_is_a_warning(self):
        code, output = self.check(Service())
        self.assertEqual(1, code)
        errors = [line for line in output.splitlines() if line.startswith("::error")]
        warnings = [line for line in output.splitlines() if line.startswith("::warning")]
        self.assertEqual((1, 1), (len(errors), len(warnings)), output)
        self.assertIn(GUAVA, errors[0])
        self.assertIn("https://osv.dev/vulnerability/GHSA-xxph-c9ww-hj94", errors[0])
        self.assertIn(JSOUP, warnings[0])
        line = "OSV was asked about 4 libraries, 2 of them in the app. With a known weakness: 3. Without a reason: 2."
        self.assertIn(line, output)
        self.assertEqual(line + "\n", (self.root / "summary.md").read_text(encoding="utf-8"))

    def test_a_written_reason_lets_a_library_stay_for_the_weaknesses_that_it_names(self):
        self.reasons(LOGBACK_REASON, GUAVA_REASON)
        self.assertEqual(0, self.check(Service())[0])
        newer = {**ANSWERS, GUAVA: {"vulns": [*ANSWERS[GUAVA]["vulns"], {"id": "GHSA-new"}]}}
        code, output = self.check(Service(newer))
        self.assertEqual(1, code)
        self.assertIn("https://osv.dev/vulnerability/GHSA-new Raise it", output)
        self.assertNotIn("vulnerability/GHSA-xxph-c9ww-hj94", output)

    def test_a_weak_library_that_only_builds_does_not_fail(self):
        code, output = self.check(Service({**ANSWERS, GUAVA: {}}))
        self.assertEqual(0, code)
        self.assertIn("::warning title=Weak library of the build::" + JSOUP, output)

    def test_a_reason_that_osv_does_not_ask_for_any_more_is_named(self):
        code, output = self.check(Service({**ANSWERS, GUAVA: {}, LOGBACK: {}}))
        self.assertEqual(0, code)
        self.assertEqual(3, output.count("::warning title=Reason without a weakness::"))

    def test_the_request_holds_the_names_and_the_versions_and_nothing_else(self):
        service = Service()
        self.check(service)
        self.assertEqual(1, len(service.requests))
        asked = service.requests[0]
        self.assertEqual("https://api.osv.dev/v1/querybatch", asked.full_url)
        self.assertEqual({"Content-type": "application/json"}, dict(asked.header_items()))
        expected = [{"package": {"ecosystem": "Maven", "name": library.rpartition(":")[0]}, "version": library.rpartition(":")[2]}
                    for library in sorted([GUAVA, OKHTTP, LOGBACK, JSOUP])]
        self.assertEqual({"queries": expected}, json.loads(asked.data))

    def test_an_answer_in_several_pages_and_many_libraries_are_read_to_the_end(self):
        many = {f"a:b{number}:1": {} for number in range(2100)}
        last = {"a:last:1": {"": {"vulns": [{"id": "GHSA-1"}], "next_page_token": "next"}, "next": {"vulns": [{"id": "GHSA-2"}]}}}
        service = Service({**many, **last})
        with mock.patch("urllib.request.urlopen", service):
            self.assertEqual({"a:last:1": {"GHSA-1", "GHSA-2"}}, known_weaknesses.weaknesses([*many, *last]))
        self.assertEqual([1000, 1000, 101, 1], [len(json.loads(request.data)["queries"]) for request in service.requests])

    def test_an_answer_without_an_end_fails(self):
        with mock.patch("urllib.request.urlopen", Service({"a:b:1": {"": {"next_page_token": "more"}, "more": {"next_page_token": "more"}}})):
            self.assertRaises(known_weaknesses.Unreadable, known_weaknesses.weaknesses, ["a:b:1"])

    def test_an_answer_that_comes_late_counts_and_one_that_does_not_come_fails(self):
        self.reasons(LOGBACK_REASON, GUAVA_REASON)
        for trouble in (status(503), status(429), TimeoutError("no answer"), urllib.error.URLError("no network"), b"<html>", b'{"code": 3}', b"[]"):
            with self.subTest(trouble=trouble):
                code, _ = self.check(Service(troubles=[trouble]))
                self.assertEqual((0, [5]), (code, self.waits))
                code, output = self.check(Service(troubles=[trouble] * 4))
                self.assertEqual((2, [5, 20, 60]), (code, self.waits))
                self.assertIn("::error title=Known weaknesses of the libraries::OSV gave no answer that can be read", output)

    def test_a_request_that_osv_refuses_is_not_sent_again(self):
        code, _ = self.check(Service(troubles=[status(400)]))
        self.assertEqual((2, []), (code, self.waits))

    def test_an_answer_that_leaves_out_a_library_fails(self):
        code, output = self.check(Service(troubles=[b'{"results": [{}]}']))
        self.assertEqual(2, code)
        self.assertIn("OSV answered 1 of 4 questions", output)

    def test_lists_without_the_libraries_of_the_app_fail(self):
        for text in ("# empty\n", APP_LOCKS.replace("releaseRuntimeClasspath", "renamed")):
            (self.root / "app/gradle.lockfile").write_text(text, encoding="utf-8")
            service = Service()
            self.assertEqual(2, self.check(service)[0])
            self.assertEqual([], service.requests)

    def test_a_line_without_a_reason_fails(self):
        for line in (f"{GUAVA} | GHSA-xxph-c9ww-hj94\n", f"{GUAVA} | GHSA-xxph-c9ww-hj94 | \n", f"{GUAVA} |  | The reason.\n",
                     "com.google.guava:guava | GHSA-xxph-c9ww-hj94 | The reason.\n", GUAVA_REASON * 2):
            with self.subTest(line=line):
                self.reasons(line)
                self.assertEqual(2, self.check(Service())[0])


class ListsOfTheProject(unittest.TestCase):
    """The reasons, the lists and the workflows of this repository."""

    def test_every_reason_is_for_a_library_that_the_lists_hold(self):
        listed, app = known_weaknesses.libraries(ROOT)
        self.assertGreater(len(app), 100)
        self.assertLess(app, listed)
        self.assertEqual([], [library for library in known_weaknesses.reasons(ROOT) if library not in listed], "Take these lines out of scripts/known-weaknesses.txt")

    def test_the_nightly_run_and_the_release_ask_osv(self):
        call = "python3 scripts/known_weaknesses.py"
        workflows = {name: yaml.safe_load((ROOT / ".github" / "workflows" / name).read_text(encoding="utf-8")) for name in ("nightly.yml", "release.yml")}
        job = workflows["nightly.yml"]["jobs"]["weak-libraries"]
        self.assertEqual(call, job["steps"][-1]["run"])
        self.assertNotIn("continue-on-error", str(job))
        self.assertNotIn("permissions", job)
        # The release asks in the job that every other job waits for.
        first = workflows["release.yml"]["jobs"]["nightly"]
        self.assertTrue(any(call in step.get("run", "") for step in first["steps"]))


if __name__ == "__main__":
    unittest.main()
