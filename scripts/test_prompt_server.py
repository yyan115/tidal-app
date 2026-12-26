"""Every test server of the tests sends its answers at once.

The plain test server of OkHttp writes an answer in two steps, and the system holds the second step back for about 40 ms. That time was added to
every request of every test with a server, and to every run of such a test in the mutation tests. The helper promptServer() makes the server with
sockets that send at once. This test fails when a test makes a plain server again."""
import pathlib
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
HELPERS = [
    ROOT / "core" / "src" / "networkFaults" / "kotlin" / "io" / "github" / "yyan115" / "opentune" / "core" / "PromptServer.kt",
    ROOT / "app" / "src" / "androidTest" / "kotlin" / "io" / "github" / "yyan115" / "opentune" / "PromptServer.kt",
]


class PromptServer(unittest.TestCase):
    def test_only_the_helpers_make_a_plain_test_server(self):
        makers = sorted(
            str(path.relative_to(ROOT))
            for module in ("core", "app")
            for path in (ROOT / module / "src").rglob("*.kt")
            if "MockWebServer()" in path.read_text(encoding="utf-8")
        )
        self.assertEqual(
            sorted(str(path.relative_to(ROOT)) for path in HELPERS),
            makers,
            "A test makes its server with promptServer(), so that an answer does not wait about 40 ms.",
        )

    def test_the_helpers_switch_the_wait_off(self):
        for path in HELPERS:
            text = path.read_text(encoding="utf-8")
            self.assertIn("tcpNoDelay = true", text, path.name)
            self.assertIn("serverSocketFactory = PromptSockets", text, path.name)

    def test_the_two_helpers_differ_only_in_their_package(self):
        bodies = [path.read_text(encoding="utf-8").split("\n", 1)[1] for path in HELPERS]
        self.assertEqual(bodies[0], bodies[1])


if __name__ == "__main__":
    unittest.main()
