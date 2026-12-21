import pathlib
import sys
import unittest

FOLDER = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(FOLDER))
import kotlin_tests  # noqa: E402

ROOT = FOLDER.parent
TEST_FOLDERS = ["core/src/test", "core/src/brokenInput", "core/src/sourceText", "core/src/networkFaults", "app/src/test", "app/src/sharedTest",
                "app/src/androidTest", "lint-rules/src/test"]


def read(text: str, path: str = "a/FooTest.kt") -> dict[str, kotlin_tests.Declaration]:
    return {declaration.name: declaration for declaration in kotlin_tests.parse(path, text)}


class Reader(unittest.TestCase):
    """The reader finds each test, the class that it belongs to and the members that set the class up, in the forms of Kotlin that the tests use."""

    def test_a_test_on_the_line_of_its_annotation_and_one_below_it_are_both_found(self):
        found = read("package p\nclass FooTest {\n    @Test fun one() = 1\n\n    @Test\n    fun two() {\n        two()\n    }\n}\n")
        self.assertEqual(["one", "two"], [member.name for member in found["FooTest"].tests])
        self.assertEqual("p.FooTest", found["FooTest"].fqn)

    def test_braces_and_quotes_inside_strings_and_comments_do_not_end_a_member(self):
        found = read('class FooTest {\n    @Test fun one() {\n        val text = "} fun fake() { ${"}"} \\"" // }\n        val raw = """\n} @Test fun fake()\n"""\n'
                     "        val c = '}'\n        /* } @Test */\n    }\n    @Test fun two() {}\n}\n")
        self.assertEqual(["one", "two"], [member.name for member in found["FooTest"].tests])

    def test_a_member_goes_on_over_a_lambda_an_infix_word_an_else_and_a_dot_at_the_start_of_a_line(self):
        found = read("class FooTest {\n    private val a = listOf(1).map { it }.size + 1\n    private val b = x and\n        y\n    private val c = if (z) {\n        1\n    } else {\n"
                     "        2\n    }\n    private val d = e\n        .f()\n    private val g = try {\n        1\n    } catch (h: Exception) {\n        2\n    }\n    @Test fun t() {}\n}\n")
        self.assertEqual(["a", "b", "c", "d", "g", "t"], [member.name for member in found["FooTest"].members])

    def test_the_setup_of_a_class_is_wide_and_a_helper_is_not(self):
        found = read("class FooTest {\n    @Before fun before() {}\n    @get:Rule val rule = R()\n    companion object { val x = 1 }\n    init { y() }\n"
                     "    override fun other() {}\n    private fun helper() {}\n    @Test fun t() {}\n}\n")
        wide = {member.name or member.kind: member.wide for member in found["FooTest"].members}
        self.assertEqual({"before": True, "rule": True, "companion": True, "init": True, "other": True, "helper": False, "t": False}, wide)

    def test_a_layout_or_a_comment_is_no_change_and_a_string_or_a_name_is(self):
        one = read('class FooTest {\n    @Test fun t() {\n        check(1, "a")\n    }\n}\n')["FooTest"].members[0]
        layout = read('class FooTest {\n  @Test\n  fun t() { // checks\n      check(1,\n  "a",)\n  }\n}\n')["FooTest"].members[0]
        text = read('class FooTest {\n    @Test fun t() {\n        check(1, "b")\n    }\n}\n')["FooTest"].members[0]
        renamed = read('class FooTest {\n    @Test fun u() {\n        check(1, "a")\n    }\n}\n')["FooTest"].members[0]
        self.assertEqual(one.signature, layout.signature)
        self.assertNotEqual(one.signature, text.signature)
        self.assertNotEqual(one.signature, renamed.signature)
        self.assertEqual(one.shape, renamed.shape)

    def test_the_classes_that_a_class_extends_and_the_kind_of_a_class_are_found(self):
        found = read("@RunWith(Parameterized::class)\nclass A(private val x: Int) : Base(x), Other<Int> {\n    @Test fun t() {}\n}\n"
                     "abstract class Base(x: Int) {\n    @Test fun inherited() {}\n}\nclass B : LintDetectorTest() {\n    fun testOne() {}\n    private fun testTwo() {}\n}\n")
        self.assertEqual(("Base", "Other"), found["A"].supers)
        self.assertTrue(found["A"].parameterized)
        self.assertTrue(found["Base"].abstract)
        self.assertEqual(["testOne"], [member.name for member in found["B"].tests])

    def test_an_ignored_test_is_not_a_test_that_runs(self):
        found = read("class FooTest {\n    @Ignore @Test fun skipped() {}\n    @Test fun runs() {}\n}\n")
        self.assertEqual(["runs"], [member.name for member in found["FooTest"].tests])

    def test_top_level_functions_and_properties_are_declarations(self):
        found = read("package p\nprivate fun helper() = 1\nval answer = 42\nobject Fake {\n    fun make() = 1\n}\n")
        self.assertEqual({"helper": "fun", "answer": "val", "Fake": "object"}, {name: found[name].kind for name in found})
        self.assertTrue(found["helper"].private)

    def test_a_test_in_a_class_inside_a_class_fails_the_reader(self):
        with self.assertRaisesRegex(kotlin_tests.ParseError, "1 @Test annotations and the reader found 0"):
            read("class Outer {\n    class Inner {\n        @Test fun t() {}\n    }\n}\n")

    def test_a_test_with_a_name_in_backticks_fails_the_reader(self):
        with self.assertRaisesRegex(kotlin_tests.ParseError, "cannot select"):
            read("class FooTest {\n    @Test fun `a b`() {}\n}\n")

    def test_the_reader_finds_every_test_of_this_repository(self):
        # A file in which the tests that it finds differ from its @Test annotations raises an error, so this reads each of them.
        found = 0
        for folder in TEST_FOLDERS:
            for path in sorted((ROOT / folder).rglob("*.kt")):
                found += sum(len(declaration.tests) for declaration in kotlin_tests.parse(str(path), path.read_text(encoding="utf-8")))
        self.assertGreater(found, 1000)


if __name__ == "__main__":
    unittest.main()
