import pathlib
import re
import unittest

SCRIPTS = pathlib.Path(__file__).resolve().parent


class ShellBroadcasts(unittest.TestCase):
    """A script that sends a broadcast with the shell of Android waits for the end of that broadcast. On Android 13 and earlier the broadcasts of
    the background wait in one line for every app, and a slow receiver of another app holds them all. The stand-in of the device tests and the
    cancel of a download were late for that reason. So every broadcast of a script goes to the line of the foreground."""

    def test_every_broadcast_of_a_script_goes_to_the_foreground(self):
        found = []
        for path in sorted(SCRIPTS.glob("*.sh")):
            for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
                if line.lstrip().startswith("#"):
                    continue
                for call in re.findall(r"am broadcast\b[^|;&]*", line):
                    found.append((path.name, number, call))
        self.assertTrue(found, "No script sends a broadcast any more: remove this test")
        late = [f"{name}:{number}" for name, number, call in found if "--receiver-foreground" not in call]
        self.assertEqual([], late, "These broadcasts wait in the line of the background")


if __name__ == "__main__":
    unittest.main()
