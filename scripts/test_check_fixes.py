import contextlib
import io
import os
import pathlib
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import check_fixes  # noqa: E402

CHANGELOG = """# Changelog

## [Unreleased]

### Added

- Lyrics

### Fixed

- Crash on an empty answer
- Slow start

## [0.8.5] - 2026-12-20

### Fixed

- Released fix
"""
FAULT_LIST = """# Repaired faults

## [Unreleased]

Crash on an empty answer
Slow start
"""
TABLE = """class AnswersTest {
    // Fixes: Crash on an empty answer
    @Test fun anEmptyAnswerIsRefused() = refused("")

    // Fixes the kind (table): Crash on an empty answer
    @Test fun everyAnswerThatIsNoObjectIsRefused() {
        for (answer in listOf("", "[]", "null")) refused(answer)
    }

    @Test fun another() {}
}
"""
PLACE = "core/src/test/kotlin/AnswersTest.kt"
NEW = "Crash on a long answer\n"
WITH_NEW = FAULT_LIST.replace("Slow start\n", NEW + "Slow start\n")
AFTER_A_RELEASE = FAULT_LIST.replace("## [Unreleased]\n", "## [Unreleased]\n\n## [0.9.0] - 2027-01-01\n")


def marked(form: str, body: str = "{}", line: str = "Crash on an empty answer") -> str:
    return f"class T {{\n    // Fixes the kind ({form}): {line}\n    @Test fun a() {body}\n}}\n"


class Kind(unittest.TestCase):
    """The tests of the kind and the list of the lines without one."""

    def found(self, files: dict[str, str] | None = None, without_kind=("Slow start",), changelog: str = CHANGELOG,
              fault_list: str = FAULT_LIST) -> list[str]:
        return check_fixes.problems(changelog, fault_list, {PLACE: TABLE} if files is None else files, list(without_kind))

    def test_a_line_with_a_test_of_its_kind_and_a_line_of_the_list_are_no_problem(self):
        self.assertEqual([], self.found())

    def test_a_line_without_a_test_of_its_kind_is_found(self):
        self.assertEqual(["No test covers the kind of the fault 'Slow start'. Mark one with '// Fixes the kind (<form>): Slow start'. The forms are rule, "
                          "table, generated, see scripts/check_fixes.py."], self.found(without_kind=()))
        # The test of the fault itself is no test of the kind.
        self.assertIn("'Crash on an empty answer'", self.found({PLACE: TABLE.replace(" the kind (table)", "")})[0])

    def test_only_the_faults_of_unreleased_need_a_test(self):
        self.assertEqual(["Crash on an empty answer", "Slow start"], check_fixes.fixed(FAULT_LIST))
        self.assertEqual([], check_fixes.fixed("# Repaired faults\n\n## [Unreleased]\n\n## [0.8.5] - 2026-12-20\n\nReleased fault\n"))
        # The line of the changelog after the tab is no fault.
        self.assertEqual(["A"], check_fixes.fixed("## [Unreleased]\n\nA\tCrashes\n\n## [0.9.0] - 2027-01-01\n\nB\n"))

    def test_a_table_goes_through_its_cases_in_the_test_itself(self):
        for body in ("{ for (x in xs) check(x) }", "{ xs.forEach { check(it) } }", "{ repeat(9) { check(it) } }", "= assertTrue(xs.all { it.ok })",
                     "{\n        assertEquals(expected, xs.map(::read))\n    }"):
            self.assertEqual([], self.found({PLACE: marked("table", body)}), body)
        self.assertEqual([f"{PLACE}:2: a is marked as a test of the form table, and it goes through no cases in a loop."],
                         self.found({PLACE: marked("table", "{ check(1) }")})[:1])
        # The loop can be in a function that the test calls, in the same file or in the file of an object.
        helper = "    private fun wrong(rows: List<Row>): List<Row> {\n        for (row in rows) read(row)\n    }\n"
        self.assertEqual([], self.found({PLACE: marked("table", "= assertEquals(none, wrong(rows))").replace("}\n", helper + "}\n")}))
        faults = "object Faults {\n    fun one() = 1\n\n    fun <T> each(rows: List<T>) = rows.filter { it.wrong }\n}\n"
        files = {PLACE: marked("table", "= assertEquals(none, Faults.each(rows))"), "core/src/test/kotlin/Faults.kt": faults}
        self.assertEqual([], self.found(files))
        for call in ("Faults.one()", "Other.each(rows)", "each(rows)", "faults.each(rows)"):
            self.assertEqual(1, len(self.found({**files, PLACE: marked("table", f"= assertEquals(1, {call})")}, without_kind=("Slow start",))[:1]), call)
            self.assertIn("goes through no cases", self.found({**files, PLACE: marked("table", f"= assertEquals(1, {call})")})[0], call)
        # A loop of the next test does not count, and neither does one of the test before.
        other = "    @Test fun b() { for (x in xs) check(x) }\n"
        for text in (marked("table").replace("{}\n", "{}\n\n" + other), marked("table").replace("class T {\n", "class T {\n" + other)):
            self.assertIn("goes through no cases in a loop", self.found({PLACE: text})[0])

    def test_a_rule_reads_the_code(self):
        for path, body in (("lint-rules/src/test/kotlin/SilentTest.kt", "{}"), ("app/src/test/kotlin/ControlRulesTest.kt", "{}"),
                           ("core/src/test/kotlin/OldApiTest.kt", '{ File("src/main/kotlin") }')):
            self.assertEqual([], self.found({path: marked("rule", body)}), path)
        self.assertIn("is marked as a test of the form rule, and it is no test of lint-rules", self.found({PLACE: marked("rule")})[0])

    def test_a_generated_test_makes_its_cases(self):
        for path, body in (("core/src/fuzz/kotlin/FuzzAnswers.kt", "{}"), ("core/src/brokenInput/kotlin/BrokenTest.kt", "{}"),
                           ("app/src/test/kotlin/RunsTest.kt", "{ Random(1) }"),
                           ("app/src/test/kotlin/ThreadsTest.kt", "= ModelCheckingOptions().check(T::class)")):
            self.assertEqual([], self.found({path: marked("generated", body)}), path)
        self.assertIn("and it makes no cases with Random", self.found({PLACE: marked("generated", "{ randomName() }")})[0])

    def test_a_marker_that_names_no_line_or_no_test_or_no_form_is_found(self):
        self.assertIn(f"{PLACE}:2: the marker names no fault of scripts/fixed_faults.txt and no line of the changelog, 'Crash on empty answers'.",
                      self.found({PLACE: marked("table", line="Crash on empty answers")}))
        self.assertIn(f"{PLACE}:1: no test follows the marker.", self.found({PLACE: "// Fixes the kind (table): Crash on an empty answer\nclass T {\n"}))
        for wrong in ("// Fixes the kind: Crash on an empty answer", "// Fixes the kind (case): Crash on an empty answer", "// Fixes the kind of a crash"):
            self.assertIn(f"{PLACE}:1: a marker of the kind is '// Fixes the kind (<form>): <line>', and the form is one of rule, table, generated.",
                          self.found({PLACE: wrong + "\n@Test fun a() {}\n"}), wrong)

    def test_a_marker_of_a_released_line_is_no_problem(self):
        self.assertEqual([], self.found({PLACE: TABLE, "app/src/test/kotlin/OldRulesTest.kt": marked("rule", line="Released fix")}))
        released = AFTER_A_RELEASE.replace("2027-01-01\n", "2027-01-01\n\nReleased fault\tCrashes\n")
        self.assertEqual([], self.found({"app/src/test/kotlin/OldRulesTest.kt": marked("rule", line="Released fault")}, without_kind=(),
                                        fault_list=released))

    def test_a_line_of_the_list_that_is_covered_or_gone_or_there_twice_is_found(self):
        self.assertEqual(["A test covers the kind of 'Crash on an empty answer' now. Remove the line from scripts/fixes-without-kind.txt."],
                         self.found(without_kind=("Slow start", "Crash on an empty answer")))
        self.assertEqual(["scripts/fixes-without-kind.txt holds a line that is not in scripts/fixed_faults.txt or the changelog, 'Slow end'. Remove "
                          "it, or write it as they do."], self.found(without_kind=("Slow start", "Slow end")))
        self.assertEqual(["scripts/fixes-without-kind.txt holds 'Slow start' more than once."], self.found(without_kind=("Slow start", "Slow start")))

    def test_a_line_of_the_list_stays_after_its_release(self):
        self.assertEqual([], self.found(fault_list=AFTER_A_RELEASE))
        self.assertEqual([], check_fixes.fixed(AFTER_A_RELEASE))


class Change(unittest.TestCase):
    """What a pull request adds, against its base."""

    def found(self, fault_list: str, files: dict[str, str], without_kind=("Slow start",), base_list=("Slow start",), changelog: str = CHANGELOG,
              base_faults: str = FAULT_LIST) -> list[str]:
        return check_fixes.problems_of_the_change(changelog, fault_list, files, list(without_kind), CHANGELOG, base_faults,
                                                  None if base_list is None else list(base_list))

    def test_a_new_fault_needs_a_unit_test_and_a_test_on_a_device_is_not_enough(self):
        test = "// Fixes: Crash on a long answer\n@Test fun a() {}\n"
        for path in ("app/src/androidTest/kotlin/ATest.kt", "core/src/brokenInput/kotlin/ATest.kt", "lint-rules/src/test/kotlin/ATest.kt",
                     "app/src/testFixtures/kotlin/ATest.kt"):
            self.assertEqual(["No unit test proves 'Crash on a long answer' on the code of main. A test on a device is not run there. Mark a test of "
                              "app/src/test or core/src/test with '// Fixes: Crash on a long answer', or the test of its kind with '// Fixes the kind "
                              "(<form>): Crash on a long answer'."], self.found(WITH_NEW, {path: test}), path)
        for path in ("app/src/test/kotlin/ATest.kt", "core/src/test/kotlin/ATest.kt"):
            self.assertEqual([], self.found(WITH_NEW, {path: test}), path)
        self.assertEqual([], self.found(WITH_NEW, {PLACE: marked("table", line="Crash on a long answer")}))
        self.assertEqual(1, len(self.found(WITH_NEW, {PLACE: "// Fixes: Crash on a long answer\nclass T {\n"})))

    def test_a_fault_that_the_base_has_needs_no_new_test(self):
        self.assertEqual([], self.found(FAULT_LIST, {}))
        # A base without the list of the faults has them in its changelog.
        self.assertEqual([], self.found(FAULT_LIST, {}, base_faults=""))

    def test_the_list_only_gets_shorter(self):
        self.assertEqual([], self.found(FAULT_LIST, {}, without_kind=()))
        self.assertEqual(["scripts/fixes-without-kind.txt only gets shorter. These lines are new in it: Crash on an empty answer. Write a test of their kind."],
                         self.found(FAULT_LIST, {}, without_kind=("Slow start", "Crash on an empty answer")))
        # Taking a line off does not make room for another one.
        self.assertEqual(1, len(self.found(FAULT_LIST, {}, without_kind=("Crash on an empty answer",))))

    def test_a_line_of_the_list_can_follow_a_new_text_of_a_fault(self):
        changelog = CHANGELOG.replace("- Slow start\n", "")
        fault_list = FAULT_LIST.replace("Slow start", "Slow start of the app")
        files = {PLACE: "// Fixes: Slow start of the app\n@Test fun a() {}\n"}
        self.assertEqual([], self.found(fault_list, files, without_kind=("Slow start of the app",), changelog=changelog))
        self.assertEqual(1, len(self.found(fault_list, files, without_kind=("Slow start of the app", "Crash on an empty answer"),
                                           changelog=changelog)))

    def test_a_base_without_the_list_allows_the_first_one(self):
        self.assertEqual([], self.found(FAULT_LIST, {}, base_list=None))


class Script(unittest.TestCase):
    """The script on a git repository, and on the files of this one."""

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = pathlib.Path(folder.name)
        self.write("CHANGELOG.md", CHANGELOG)
        self.write("scripts/fixed_faults.txt", FAULT_LIST)
        self.write(PLACE, TABLE)
        self.write("scripts/fixes-without-kind.txt", "# Older fixes\nSlow start\n")
        self.git("init", "-q", "-b", "main")
        self.git("add", "-A")
        self.git("commit", "-q", "-m", "base")

    def write(self, name: str, text: str) -> None:
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")

    def git(self, *arguments: str) -> None:
        environment = {
            "PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": "/nonexistent", "GIT_CONFIG_GLOBAL": "/dev/null", "GIT_CONFIG_SYSTEM": "/dev/null",
            "GIT_AUTHOR_NAME": "Test", "GIT_AUTHOR_EMAIL": "test@example.org", "GIT_COMMITTER_NAME": "Test", "GIT_COMMITTER_EMAIL": "test@example.org",
        }
        subprocess.run(["git", *arguments], cwd=self.root, env=environment, check=True, capture_output=True)

    def run_script(self, *arguments: str) -> tuple[int, str]:
        with contextlib.redirect_stdout(io.StringIO()) as printed:
            code = check_fixes.main(list(arguments), self.root)
        return code, printed.getvalue()

    def test_the_state_of_the_files_and_the_change_against_the_base_are_checked(self):
        clean = "Every fix has a test of its kind. Older fixes without one, listed in scripts/fixes-without-kind.txt: 1\n"
        self.assertEqual((0, clean), self.run_script("main"))
        self.write("scripts/fixed_faults.txt", WITH_NEW)
        for arguments, lines in (((), 1), (("main",), 2)):
            code, printed = self.run_script(*arguments)
            self.assertEqual((1, lines), (code, len(printed.splitlines())), printed)
        self.write("app/src/test/kotlin/LongTest.kt", marked("table", "{ xs.forEach(::check) }", "Crash on a long answer"))
        self.assertEqual(0, self.run_script("main")[0])
        self.write("scripts/fixes-without-kind.txt", "Slow start\nCrash on an empty answer\n")
        self.assertIn("only gets shorter", self.run_script("main")[1])

    def test_the_tests_are_read_from_every_folder_but_the_ones_of_the_app_itself(self):
        for folder in ("app/src/main", "app/src/debug", "core/src/fuzz", "core/src/newInput", "lint-rules/src/test", "app/src/androidTest"):
            self.write(f"{folder}/kotlin/A.kt", "class A")
        self.assertEqual(["app/src/androidTest/kotlin/A.kt", "core/src/fuzz/kotlin/A.kt", "core/src/newInput/kotlin/A.kt", PLACE,
                          "lint-rules/src/test/kotlin/A.kt"], list(check_fixes.test_files(self.root)))

    def test_a_base_that_cannot_be_read_stops_the_check(self):
        with self.assertRaises(SystemExit):
            self.run_script("0123456789")

    def test_every_fix_of_this_repository_has_a_test_of_its_kind_or_is_on_the_list(self):
        with contextlib.redirect_stdout(io.StringIO()) as printed:
            code = check_fixes.main([])
        self.assertEqual(0, code, printed.getvalue())


if __name__ == "__main__":
    unittest.main()
