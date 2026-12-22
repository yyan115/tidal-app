import pathlib
import re
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
CORE = ROOT / "core"
FUZZ = CORE / "src" / "fuzz" / "kotlin"
INPUTS = CORE / "src" / "test" / "resources"
BUILD = (CORE / "build.gradle.kts").read_text(encoding="utf-8")
NIGHTLY = yaml.safe_load((ROOT / ".github" / "workflows" / "nightly.yml").read_text(encoding="utf-8"))
CHECK = yaml.safe_load((ROOT / ".github" / "workflows" / "check.yml").read_text(encoding="utf-8"))


def fuzz_tests() -> dict[str, list[str]]:
    """The names of the fuzz tests of each class of core/src/fuzz, by the name of the class."""
    found = {}
    for source in sorted(FUZZ.rglob("Fuzz*.kt")):
        found[source.stem] = re.findall(r"@FuzzTest\s+fun\s+(\w+)", source.read_text(encoding="utf-8"))
    return found


def body_of(source: str, method: str) -> str:
    """The text of a test from its name to the next test or the end of the class."""
    start = re.search(r"@FuzzTest\s+fun\s+" + method + r"\b", source).start()
    following = re.search(r"@FuzzTest", source[start + 1:])
    return source[start:start + 1 + following.start()] if following else source[start:]


class FuzzTestsOfTheReaders(unittest.TestCase):
    """A reader of the module that takes bytes or text from outside has a fuzz test, the checks of a pull request read its saved inputs, and
    the run of the night fuzzes it, so removing any of the three leaves a reader without the check."""

    def test_the_tests_exist(self):
        self.assertGreaterEqual(sum(len(methods) for methods in fuzz_tests().values()), 20)

    def test_every_test_has_a_folder_of_saved_inputs_with_a_valid_input(self):
        for name, methods in fuzz_tests().items():
            for method in methods:
                folder = INPUTS / "io" / "github" / "yyan115" / "opentune" / "core" / f"{name}Inputs" / method
                valid = [path for path in folder.glob("*") if not re.match(r"(crash|timeout|oom|leak|slow-unit)-", path.name)]
                self.assertTrue(valid, f"{name}.{method} has no saved valid input in {folder}")

    def test_the_inputs_are_small(self):
        for path in INPUTS.rglob("Fuzz*Inputs/*/*"):
            self.assertLessEqual(path.stat().st_size, 8192, f"{path} is larger than 8 KiB")

    def test_the_saved_inputs_are_described(self):
        text = (INPUTS / "io" / "github" / "yyan115" / "opentune" / "core" / "FUZZ-INPUTS.txt").read_text(encoding="utf-8")
        for name in fuzz_tests():
            self.assertTrue(name.startswith("Fuzz"))
        self.assertIn("crash-*", text)
        self.assertIn("fuzzRegression", text)

    def test_no_test_catches_an_exception_itself(self):
        # The rule of a reader is checked by Reader: only the failures that the test names pass.
        for source in sorted(FUZZ.rglob("Fuzz*.kt")):
            text = source.read_text(encoding="utf-8")
            for method in re.findall(r"@FuzzTest\s+fun\s+(\w+)", text):
                body = body_of(text, method)
                self.assertNotRegex(body, r"\bcatch\b|runCatching", f"{source.name}.{method} catches an exception itself")
                self.assertIn("Reader.", body, f"{source.name}.{method} does not use Reader")

    def test_the_name_of_a_test_is_no_start_of_another_name_in_its_class(self):
        # The task of a test selects it by its name followed by anything.
        for name, methods in fuzz_tests().items():
            for method in methods:
                others = [other for other in methods if other != method and other.startswith(method)]
                self.assertEqual([], others, f"{name}.{method} starts the names {others}")

    def test_the_build_runs_the_saved_inputs_at_the_end_of_the_tests(self):
        self.assertIn('tasks.test { finalizedBy("fuzzRegression") }', BUILD)
        regression = BUILD[BUILD.index('tasks.register<Test>("fuzzRegression")'):]
        regression = regression[:regression.index("}\n")]
        self.assertNotIn("JAZZER_FUZZ", regression)
        self.assertIn("junit.jupiter.execution.timeout.default", regression)

    def test_the_checks_of_a_pull_request_run_the_tests_of_the_module(self):
        # The unit tests have a job of their own, so the step is looked for in every job of the checks.
        runs = [step["run"] for job in CHECK["jobs"].values() for step in job.get("steps", []) if ":core:test " in step.get("run", "")]
        self.assertEqual(1, len(runs))
        self.assertNotIn("-x :core:fuzzRegression", runs[0])
        self.assertNotIn("-x fuzzRegression", runs[0])

    def test_the_reports_of_the_coverage_do_not_start_the_fuzzer(self):
        # The coverage tool runs every test task of the module for its reports, unless the task is named here.
        block = BUILD[BUILD.index("disabledForTestTasks.addAll("):]
        self.assertIn('tasks.withType<Test>().names.filter { it.startsWith("fuzz") }', block[:200])
        self.assertLess(BUILD.index('tasks.register("fuzz")'), BUILD.index("disabledForTestTasks.addAll("))
        self.assertIn('excludedSourceSets.add("fuzz")', BUILD)

    def test_the_fuzzer_runs_each_test_with_its_own_task_and_the_time_of_the_night(self):
        self.assertIn('environment("JAZZER_FUZZ", "1")', BUILD)
        self.assertIn('filter.includeTestsMatching("$className.$method*")', BUILD)
        self.assertIn("fuzzDuration", BUILD)

    def test_nothing_of_the_fuzzer_ships_in_the_app(self):
        libraries = (ROOT / "gradle" / "libs.versions.toml").read_text(encoding="utf-8")
        for alias in re.findall(r"^(jazzer|junit-jupiter-engine|junit-platform-launcher) =", libraries, re.MULTILINE):
            use = "libs." + alias.replace("-", ".")
            for path in ROOT.rglob("*.gradle.kts"):
                if "build" in path.parts[len(ROOT.parts):]:
                    continue
                for line in path.read_text(encoding="utf-8").splitlines():
                    if use in line:
                        self.assertRegex(line.strip(), r'^"fuzz(Implementation|RuntimeOnly)"\(', f"{path.name} uses {use} outside the fuzz tests")

    def test_the_run_of_the_night_fuzzes_every_class_for_five_minutes_each_and_keeps_the_findings(self):
        job = NIGHTLY["jobs"]["fuzz"]
        self.assertEqual(sorted(name.removeprefix("Fuzz") for name in fuzz_tests()), sorted(job["strategy"]["matrix"]["reader"]))
        runs = [step["run"] for step in job["steps"] if ":core:fuzz" in step.get("run", "")]
        self.assertEqual(1, len(runs))
        self.assertIn(":core:fuzz${{ matrix.reader }}", runs[0])
        self.assertIn("--continue", runs[0])
        self.assertIn("-PfuzzDuration=5m", runs[0])
        upload = [step for step in job["steps"] if step.get("uses", "").startswith("actions/upload-artifact@")]
        self.assertEqual(1, len(upload))
        self.assertEqual("failure()", upload[0]["if"])
        for kind in ("crash", "timeout", "oom"):
            self.assertIn(f"{kind}-*", upload[0]["with"]["path"])

    def test_the_run_of_the_night_prints_the_findings_after_the_fuzzer_ran(self):
        # An input that is only in an artifact is lost for everyone who reads the log. The step runs whatever the fuzzer found, and scripts/fuzz_findings.py
        # makes the files again from what it prints.
        steps = NIGHTLY["jobs"]["fuzz"]["steps"]
        prints = [index for index, step in enumerate(steps) if step.get("run") == "python3 scripts/fuzz_findings.py print"]
        self.assertEqual(1, len(prints))
        self.assertEqual("always()", steps[prints[0]]["if"])
        self.assertNotIn("continue-on-error", steps[prints[0]])
        self.assertLess([index for index, step in enumerate(steps) if ":core:fuzz" in step.get("run", "")][0], prints[0])
        self.assertIn("scripts/fuzz_findings.py restore", (INPUTS / "io" / "github" / "yyan115" / "opentune" / "core" / "FUZZ-INPUTS.txt").read_text(encoding="utf-8"))

    def test_the_run_of_the_night_has_time_for_every_test_of_a_class(self):
        longest = max(len(methods) for methods in fuzz_tests().values())
        # Five minutes of fuzzing and up to a minute of start for each test.
        self.assertGreaterEqual(NIGHTLY["jobs"]["fuzz"]["timeout-minutes"], longest * 6 + 10)


if __name__ == "__main__":
    unittest.main()
