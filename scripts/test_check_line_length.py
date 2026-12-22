import importlib.util
import pathlib
import tempfile
import unittest

SPEC = importlib.util.spec_from_file_location("check_line_length", pathlib.Path(__file__).with_name("check_line_length.py"))
check = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(check)

LONG = "x" * 120


class Scan(unittest.TestCase):
    def found(self, source: str):
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory, "Screen.kt")
            path.write_text(source, encoding="utf-8")
            return list(check.scan(path))

    def test_reports_a_line_over_the_limit_with_its_number_and_length(self):
        self.assertEqual([(2, 8 + 120 + 6)], self.found(f"fun f() {{\n    val a = {LONG}()\n}}"))
        self.assertEqual([], self.found("x" * 100))
        self.assertEqual([(1, 101)], self.found("x" * 101))

    def test_reports_a_comment_that_is_too_long(self):
        words = "word " * 30
        self.assertEqual([(1, len("// " + words))], self.found("// " + words))
        self.assertEqual([(2, len(" * " + words))], self.found("/**\n * " + words + "\n */"))

    def test_accepts_package_and_import_lines(self):
        self.assertEqual([], self.found(f"package a.b.{LONG}"))
        self.assertEqual([], self.found(f"import a.b.{LONG}"))

    def test_accepts_a_line_that_a_string_literal_makes_too_long(self):
        self.assertEqual([], self.found(f'    val text = "{LONG}"'))
        self.assertEqual([], self.found(f'    val text = """{LONG}"""'))
        self.assertEqual([], self.found(f'    log("a ${{b("{LONG}")}} c")'))

    def test_reports_a_long_line_whose_code_is_too_long_whatever_its_literal(self):
        self.assertEqual([(1, len(f'{LONG}("a")'))], self.found(f'{LONG}("a")'))

    def test_accepts_the_lines_of_a_raw_string_over_several_lines(self):
        self.assertEqual([], self.found(f'val a = """\n{LONG}\n{LONG}\n"""'))

    def test_does_not_take_a_quote_in_a_comment_for_a_literal(self):
        self.assertEqual([(1, len('// it"s ' + LONG))], self.found('// it"s ' + LONG))

    def test_accepts_a_link_and_the_markers_that_a_test_or_a_script_reads(self):
        self.assertEqual([], self.found(f"// see https://example.org/{LONG}"))
        self.assertEqual([], self.found(f"    //noinspection SilentCatch: {LONG}"))
        self.assertEqual([], self.found(f"    // Fixes: {LONG}"))
        self.assertEqual([], self.found(f"    // Fixes the kind (table): {LONG}"))
        self.assertEqual(1, len(self.found(f"    // Fixes the kind of {LONG}")))
        self.assertEqual([], self.found(f'    Text("a") // i18n-ignore: {LONG}'))


class Repository(unittest.TestCase):
    def test_no_kotlin_line_is_over_the_limit(self):
        self.assertEqual(0, check.main())

    def test_the_modules_are_read(self):
        names = {path.name for path in check.sources()}
        self.assertIn("MainViewModel.kt", names)
        self.assertIn("TidalClient.kt", names)
        self.assertIn("FailureRules.kt", names)
        self.assertIn("build.gradle.kts", names)


if __name__ == "__main__":
    unittest.main()
