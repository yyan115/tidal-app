"""Tests that the table of faults of the TIDAL client holds a row for every request that the client sends.

The requests of TidalClient.kt are found by the reader of test_tidal_service_check.py, so that the table of faults, the check of the service and the
client agree on one list. A request that the client gets and the table does not hold fails this test, and so does a row for a request that the
client does not send. The rows run in TidalClientFaultsTest, which also checks that each row sends the request that its key names.
"""
import pathlib
import re
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
from test_tidal_service_check import KOTLIN_CLIENT, find_requests  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parent.parent
TABLE = ROOT / "core" / "src" / "test" / "kotlin" / "io" / "github" / "yyan115" / "opentune" / "core" / "TidalSteps.kt"

# Requests that the reader finds in the client and that the client does not send itself.
NOT_SENT = {"GET login authorize": "The address opens in the browser, where the listener signs in. The client sends no request to it."}


def rows(source):
    """The key of every row of the table: the first text of each step."""
    return re.findall(r'\bstep\(\s*"([^"]+)"', source)


@unittest.skipUnless(KOTLIN_CLIENT.exists() and TABLE.exists(), "the Kotlin sources are not next to this script")
class FaultTableTest(unittest.TestCase):
    def setUp(self):
        self.table = set(rows(TABLE.read_text(encoding="utf-8")))
        self.found = set(find_requests(KOTLIN_CLIENT.read_text(encoding="utf-8"))) - set(NOT_SENT)

    def test_every_request_of_the_client_has_a_row(self):
        self.assertEqual([], sorted(self.found - self.table), "A request of TidalClient.kt that the table of faults does not hold. Add a row to TidalSteps.kt.")

    def test_every_row_is_a_request_of_the_client(self):
        self.assertEqual([], sorted(self.table - self.found), "A row of the table of faults for a request that TidalClient.kt does not send")

    def test_what_is_not_sent_reads_as_a_request_of_the_client(self):
        self.assertEqual(set(NOT_SENT), set(NOT_SENT) & set(find_requests(KOTLIN_CLIENT.read_text(encoding="utf-8"))))
        for key, reason in NOT_SENT.items():
            self.assertTrue(reason.strip(), key)

    def test_a_new_request_in_the_kotlin_file_fails_the_table(self):
        source = KOTLIN_CLIENT.read_text(encoding="utf-8")
        for added, key in (('    suspend fun newThing(id: String) = request("tracks/$id/similar", mapOf("limit" to "5"))\n', "GET v1 tracks/{}/similar"),
                           ('    suspend fun newWrite(id: String) { request("users/${userId()}/blocks/$id", method = "POST") }\n', "POST v1 users/{}/blocks/{}"),
                           ('    suspend fun newDynamic(address: String) = request(address)\n', "DYNAMIC newDynamic")):
            changed = source.replace("    fun signOut()", added + "    fun signOut()")
            self.assertNotEqual(source, changed)
            with self.subTest(key=key):
                self.assertEqual({key}, set(find_requests(changed)) - set(NOT_SENT) - self.table)

    def test_a_row_that_is_taken_out_fails_the_table(self):
        source = TABLE.read_text(encoding="utf-8")
        removed = source.replace('step("GET v1 search"', 'step("GET v1 searches"')
        self.assertNotEqual(source, removed)
        self.assertEqual({"GET v1 search"}, self.found - set(rows(removed)))

    def test_the_rows_are_found(self):
        self.assertGreater(len(self.table), 40)
        for key in ("GET v1 search", "POST auth token", "GET v1 sessions", "PUT v2 my-collection/playlists/folders/move", "DYNAMIC pageJson"):
            self.assertIn(key, self.table)


if __name__ == "__main__":
    unittest.main()
