import json
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

FOLDER = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(FOLDER))
import shuffled_classes  # noqa: E402

SCRIPT = FOLDER / "shuffled_classes.py"
ROOT = FOLDER.parent
SOURCE = "package io.github.yyan115.opentune\n\nclass {name}{base} {{\n    @Test fun one() {{}}\n    @Test fun two() {{}}\n}}\n"


class ShuffledClasses(unittest.TestCase):
    def tree(self, files: dict[str, str]) -> pathlib.Path:
        root = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, root, True)
        for name, text in files.items():
            path = root / "app/src/androidTest/kotlin/io/github/yyan115/opentune" / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding="utf-8")
        return root

    def test_the_same_seed_gives_the_same_order_and_another_seed_another_one(self):
        names = [f"io.github.A{number}" for number in range(20)]
        self.assertEqual(shuffled_classes.shuffled(names, "7"), shuffled_classes.shuffled(list(reversed(names)), "7"))
        self.assertEqual(sorted(names), sorted(shuffled_classes.shuffled(names, "7")))
        orders = {tuple(shuffled_classes.shuffled(names, str(seed))) for seed in range(30)}
        self.assertGreater(len(orders), 25)
        self.assertNotEqual(names, shuffled_classes.shuffled(names, "7"))

    def test_the_order_of_a_seed_does_not_depend_on_the_version_of_python(self):
        # The checksum is fixed by its definition, so this order is the same everywhere.
        self.assertEqual(["B", "C", "A"], shuffled_classes.shuffled(["A", "B", "C"], "11"))

    def test_a_class_with_tests_is_listed_and_an_abstract_one_is_not_and_a_class_that_extends_it_is(self):
        root = self.tree({"ATest.kt": SOURCE.format(name="ATest", base=""),
                          "BaseTest.kt": SOURCE.format(name="BaseTest", base="").replace("class BaseTest", "abstract class BaseTest"),
                          "CTest.kt": SOURCE.format(name="CTest", base=" : BaseTest()").replace("@Test fun one() {}\n    @Test fun two() {}", "@Test fun own() {}"),
                          "Helper.kt": "package io.github.yyan115.opentune\n\nclass Helper {\n    fun help() {}\n}\n"})
        self.assertEqual({"io.github.yyan115.opentune.ATest": ["one", "two"], "io.github.yyan115.opentune.CTest": ["one", "own", "two"]},
                         shuffled_classes.device_classes(root))

    def test_the_script_prints_every_class_once_with_commas_and_a_seed_is_needed(self):
        done = subprocess.run([sys.executable, str(SCRIPT), "5"], capture_output=True, text=True)
        self.assertEqual(0, done.returncode, done.stderr)
        printed = done.stdout.strip().split(",")
        self.assertEqual(sorted(shuffled_classes.device_classes()), sorted(printed))
        self.assertEqual(len(printed), len(set(printed)))
        self.assertNotEqual(printed, done.stdout.strip().split(",")[::-1])
        self.assertEqual(2, subprocess.run([sys.executable, str(SCRIPT)], capture_output=True, text=True).returncode)

    def test_the_slowest_tests_of_the_parts_file_are_among_the_tests_of_the_classes(self):
        # The file was written from the results of a device run, so it holds tests that really ran. A class that the reader missed would show here.
        parts = json.loads((ROOT / "app/src/androidTest/assets/device-test-parts.json").read_text(encoding="utf-8"))
        known = {f"{name}#{test}" for name, tests in shuffled_classes.device_classes().items() for test in tests}
        for version, tests in parts["versions"].items():
            missing = [name for name in tests if re.sub(r"\[[^\]]*\]$", "", name) not in known]
            self.assertEqual([], missing, f"Android {version}")


if __name__ == "__main__":
    unittest.main()
