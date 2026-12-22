"""The rule that every request of TidalClient.kt has a recorded real answer, and that a check fails when one is missing.

The table core/src/test/resources/fixtures/recorded/index.json has one row for each request that TidalClient.kt sends. A row names the recorded answers of the
request and the tests that read them with the readers of the app, or it holds the reason that no answer can be recorded. The requests are found in the Kotlin file
with the reader that the tests of the service check use (find_requests), so a request that is added to the file and not to the table fails here.

The number of requests without a recorded answer is held in the table and listed in .github/limits.json, so that it can only go down.
"""
import json
import pathlib
import re
import shutil
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
from test_tidal_service_check import KOTLIN_CLIENT, find_requests  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parent.parent
FIXTURES = ROOT / "core" / "src" / "test" / "resources" / "fixtures"
RECORDED = FIXTURES / "recorded"
TABLE = RECORDED / "index.json"
LIMITS = ROOT / ".github" / "limits.json"
ROW_KEYS = {"answers", "tests", "note"}


def is_exchange(data):
    """A file of scripts/record_answers.py: the request, the status and the answer. The older files of the project hold the answer alone."""
    return isinstance(data, dict) and isinstance(data.get("request"), str) and isinstance(data.get("status"), int)


def answer_problems(name, data, key):
    """Why a recorded answer is empty or does not belong to its request. The answer of a request that reads must hold something."""
    if is_exchange(data):
        found = []
        if data["request"] != key:
            found.append(f"{name}: the file records {data['request']}, and its row is for {key}")
        if not 100 <= data["status"] <= 599:
            found.append(f"{name}: the status is {data['status']}")
        body = data.get("body")
        if key.split()[0] in ("GET", "DYNAMIC") and (not isinstance(body, (dict, list)) or not body):
            found.append(f"{name}: the answer to a request that reads is empty")
        elif "body" in data and not body:
            found.append(f"{name}: the answer is empty")
        return found
    return [] if isinstance(data, (dict, list)) and data else [f"{name}: the answer is empty"]


def test_source(root, test):
    """The part of a test file that belongs to the test method, or None when the file or the method is not there."""
    path, _, method = test.partition("#")
    file = root / path
    if not method or not file.is_file():
        return None
    text = file.read_text(encoding="utf-8")
    starts = [match.start() for match in re.finditer(r"@Test\b", text)]
    found = re.search(r"@Test\b(?:\([^)]*\))?\s+fun\s+`?" + re.escape(method) + r"`?\s*\(", text)
    if not found:
        return None
    following = [start for start in starts if start > found.start()]
    return text[found.start():following[0] if following else len(text)]


def reads(source, answer):
    """Whether the source of a test names the file of the answer, with its folder or without it, and with or without the ending."""
    stem = pathlib.PurePosixPath(answer).stem
    return re.search(r'"(?:[\w/-]*/)?' + re.escape(stem) + r'(?:\.json)?"', source) is not None


def table_problems(table, requests, fixtures, root, limits):
    """Every way in which the table fails the rule. An empty list is a table that holds."""
    found = []
    rows = table.get("requests", {})
    for key in sorted(requests - set(rows)):
        found.append(f"{key}: the request of TidalClient.kt has no row in the table")
    for key in sorted(set(rows) - requests):
        found.append(f"{key}: the row is for a request that TidalClient.kt does not send")
    without = 0
    named = set()
    for key, row in sorted(rows.items()):
        if "reason" in row:
            without += 1
            if set(row) != {"reason"} or not str(row["reason"]).strip():
                found.append(f"{key}: a row without an answer holds nothing but its reason")
            continue
        if set(row) - ROW_KEYS or not row.get("answers") or not row.get("tests"):
            found.append(f"{key}: a row needs answers and tests, or a reason")
            continue
        sources = {test: test_source(root, test) for test in row["tests"]}
        for test, source in sources.items():
            if source is None:
                found.append(f"{key}: the test {test} does not exist")
        for answer in row["answers"]:
            named.add(answer)
            file = fixtures / answer
            if not file.is_file():
                found.append(f"{key}: the file {answer} does not exist")
                continue
            try:
                data = json.loads(file.read_text(encoding="utf-8"))
            except ValueError:
                found.append(f"{key}: the file {answer} is no JSON")
                continue
            found += [f"{key}: {problem}" for problem in answer_problems(answer, data, key)]
            if not any(source is not None and reads(source, answer) for source in sources.values()):
                found.append(f"{key}: no test of the row reads {answer}")
    folder = fixtures / "recorded"
    for file in sorted(folder.glob("*.json")) if folder.is_dir() else []:
        if file.name != "index.json" and "recorded/" + file.name not in named:
            found.append(f"recorded/{file.name}: no row names the file")
    if table.get("without_answer") != without:
        found.append(f"without_answer is {table.get('without_answer')} and the rows without an answer are {without}")
    if not any(entry.get("file") == "core/src/test/resources/fixtures/recorded/index.json" and entry.get("path") == ["without_answer"]
               and entry.get("direction") == "down" for entry in limits.get("limits", [])):
        found.append("The number of requests without an answer is not in .github/limits.json with the direction down")
    return found


def load_table(path=TABLE):
    return json.loads(path.read_text(encoding="utf-8"))


@unittest.skipUnless(KOTLIN_CLIENT.exists() and TABLE.exists(), "the Kotlin source of the app is not next to this script")
class TheTableHoldsTest(unittest.TestCase):
    def setUp(self):
        self.requests = set(find_requests(KOTLIN_CLIENT.read_text(encoding="utf-8")))
        self.table = load_table()
        self.limits = json.loads(LIMITS.read_text(encoding="utf-8"))

    def test_every_request_of_the_client_has_a_recorded_answer_that_a_test_reads_or_a_reason(self):
        self.assertEqual([], table_problems(self.table, self.requests, FIXTURES, ROOT, self.limits))

    def test_the_counts(self):
        rows = self.table["requests"]
        without = [key for key, row in rows.items() if "reason" in row]
        recorded = {answer for key, row in rows.items() for answer in row.get("answers", [])}
        self.assertEqual(len(self.requests), len(rows))
        print("\nrequests found in TidalClient.kt: %d = with a recorded answer %d + without %d (recorded answers: %d, tests: %d)"
              % (len(self.requests), len(rows) - len(without), len(without), len(recorded), len({test for row in rows.values() for test in row.get("tests", [])})))

    def test_the_requests_that_cannot_be_recorded_each_hold_a_reason_of_a_sentence(self):
        for key, row in self.table["requests"].items():
            if "reason" in row:
                self.assertGreater(len(row["reason"].split()), 8, key)


class TheRuleFailsTest(unittest.TestCase):
    """The rule is tried on a copy of the table and of the files, with one fault at a time."""

    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.folder, True)
        self.fixtures = self.folder / "fixtures"
        (self.fixtures / "recorded").mkdir(parents=True)
        (self.fixtures / "live").mkdir()
        self.tests = self.folder / "tests"
        self.tests.mkdir()
        self.requests = {"GET v1 albums/{}", "POST v1 playlists/{}", "GET login authorize"}
        self.write("recorded/album.json", {"request": "GET v1 albums/{}", "path": "v1/albums/1", "status": 200, "body": {"id": 1}})
        self.write("recorded/rename.json", {"request": "POST v1 playlists/{}", "path": "v1/playlists/x", "status": 200})
        self.write("live/old.json", {"id": 1})
        (self.tests / "ReadsTest.kt").write_text('class ReadsTest {\n    @Test fun anAlbumIsRead() {\n        Recorded.read("album")\n        raw("old.json")\n    }\n\n'
                                                 '    @Test fun aPlaylistIsRenamed() = send(Recorded.read("rename"))\n\n    @Test fun nothingIsRead() {\n    }\n}\n')
        self.table = {"without_answer": 1, "requests": {
            "GET v1 albums/{}": {"answers": ["recorded/album.json", "live/old.json"], "tests": ["tests/ReadsTest.kt#anAlbumIsRead"]},
            "POST v1 playlists/{}": {"answers": ["recorded/rename.json"], "tests": ["tests/ReadsTest.kt#aPlaylistIsRenamed"]},
            "GET login authorize": {"reason": "A person fills in the page in a browser."}}}
        self.limits = {"limits": [{"file": "core/src/test/resources/fixtures/recorded/index.json", "path": ["without_answer"], "direction": "down"}]}

    def write(self, name, data):
        (self.fixtures / name).write_text(json.dumps(data), encoding="utf-8")

    def problems(self, table=None, requests=None, limits=None):
        return table_problems(table or self.table, requests or self.requests, self.fixtures, self.folder, limits or self.limits)

    def test_the_copy_holds(self):
        self.assertEqual([], self.problems())

    def test_a_request_without_a_row_fails(self):
        self.assertEqual(["GET v1 tracks/{}: the request of TidalClient.kt has no row in the table"], self.problems(requests=self.requests | {"GET v1 tracks/{}"}))

    def test_a_row_for_a_request_that_is_gone_fails(self):
        self.assertEqual(["GET v1 albums/{}: the row is for a request that TidalClient.kt does not send"], self.problems(requests=self.requests - {"GET v1 albums/{}"}))

    def test_a_row_that_names_a_file_that_does_not_exist_fails(self):
        self.table["requests"]["GET v1 albums/{}"]["answers"].append("recorded/gone.json")
        self.assertEqual(["GET v1 albums/{}: the file recorded/gone.json does not exist"], self.problems())

    def test_an_answer_that_no_test_reads_fails(self):
        self.table["requests"]["GET v1 albums/{}"]["answers"].append("recorded/second.json")
        self.write("recorded/second.json", {"request": "GET v1 albums/{}", "path": "v1/albums/2", "status": 200, "body": {"id": 2}})
        self.assertEqual(["GET v1 albums/{}: no test of the row reads recorded/second.json"], self.problems())

    def test_a_file_that_is_in_no_row_fails(self):
        self.write("recorded/stray.json", {"request": "GET v1 albums/{}", "path": "v1/albums/3", "status": 200, "body": {"id": 3}})
        self.assertEqual(["recorded/stray.json: no row names the file"], self.problems())

    def test_a_test_that_does_not_exist_fails(self):
        self.table["requests"]["GET v1 albums/{}"]["tests"].append("tests/ReadsTest.kt#aMissingTest")
        self.table["requests"]["POST v1 playlists/{}"]["tests"].append("tests/Gone.kt#anything")
        found = self.problems()
        self.assertIn("GET v1 albums/{}: the test tests/ReadsTest.kt#aMissingTest does not exist", found)
        self.assertIn("POST v1 playlists/{}: the test tests/Gone.kt#anything does not exist", found)

    def test_a_test_that_names_another_file_is_no_reader_of_the_answer(self):
        self.table["requests"]["GET v1 albums/{}"]["tests"] = ["tests/ReadsTest.kt#nothingIsRead"]
        self.assertEqual(["GET v1 albums/{}: no test of the row reads recorded/album.json", "GET v1 albums/{}: no test of the row reads live/old.json"], self.problems())

    def test_an_empty_answer_fails_in_each_form(self):
        for content, text in ((None, ""), ({}, "{}"), ([], "[]")):
            with self.subTest(text=text):
                (self.fixtures / "live" / "old.json").write_text(text, encoding="utf-8")
                self.assertTrue(any("old.json" in problem for problem in self.problems()), text)
        self.write("live/old.json", {"id": 1})

    def test_an_answer_of_a_request_that_reads_without_a_body_fails_and_one_of_a_change_may_have_none(self):
        self.write("recorded/album.json", {"request": "GET v1 albums/{}", "path": "v1/albums/1", "status": 200})
        self.assertEqual(["GET v1 albums/{}: recorded/album.json: the answer to a request that reads is empty"], self.problems())
        self.write("recorded/album.json", {"request": "GET v1 albums/{}", "path": "v1/albums/1", "status": 200, "body": {}})
        self.assertEqual(["GET v1 albums/{}: recorded/album.json: the answer to a request that reads is empty"], self.problems())
        self.write("recorded/album.json", {"request": "GET v1 albums/{}", "path": "v1/albums/1", "status": 200, "body": {"id": 1}})
        self.write("recorded/rename.json", {"request": "POST v1 playlists/{}", "path": "v1/playlists/x", "status": 200, "body": {}})
        self.assertEqual(["POST v1 playlists/{}: recorded/rename.json: the answer is empty"], self.problems())

    def test_a_file_of_another_request_fails(self):
        self.write("recorded/rename.json", {"request": "POST v1 playlists/{}/items", "path": "v1/playlists/x/items", "status": 200})
        self.assertEqual(["POST v1 playlists/{}: recorded/rename.json: the file records POST v1 playlists/{}/items, and its row is for POST v1 playlists/{}"], self.problems())

    def test_a_row_without_a_reason_or_answers_fails(self):
        self.table["requests"]["GET login authorize"] = {"reason": " "}
        self.table["requests"]["POST v1 playlists/{}"] = {"tests": ["tests/ReadsTest.kt#aPlaylistIsRenamed"]}
        found = self.problems()
        self.assertIn("GET login authorize: a row without an answer holds nothing but its reason", found)
        self.assertIn("POST v1 playlists/{}: a row needs answers and tests, or a reason", found)

    def test_a_count_of_missing_answers_that_is_wrong_fails_and_so_does_a_table_that_is_not_in_the_limits(self):
        self.table["without_answer"] = 0
        self.assertEqual(["without_answer is 0 and the rows without an answer are 1"], self.problems())
        self.table["without_answer"] = 1
        self.assertEqual(["The number of requests without an answer is not in .github/limits.json with the direction down"], self.problems(limits={"limits": []}))
        self.assertEqual(1, len(self.problems(limits={"limits": [dict(self.limits["limits"][0], direction="up")]})))

    def test_the_real_registry_lists_the_number_and_it_may_only_go_down(self):
        registry = json.loads(LIMITS.read_text(encoding="utf-8"))["limits"]
        entries = [entry for entry in registry if entry.get("path") == ["without_answer"]]
        self.assertEqual(1, len(entries))
        self.assertEqual("down", entries[0]["direction"])
        self.assertEqual("core/src/test/resources/fixtures/recorded/index.json", entries[0]["file"])


if __name__ == "__main__":
    unittest.main()
