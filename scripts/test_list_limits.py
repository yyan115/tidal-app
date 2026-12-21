import pathlib
import subprocess
import sys
import tempfile
import unittest

import list_limits

SCRIPT = pathlib.Path(__file__).resolve().parent / "list_limits.py"


def found(text: str) -> list[tuple[str, str]]:
    return [(form, expression) for form, expression, _ in list_limits.found(text)]


class LimitForms(unittest.TestCase):
    def test_a_constant_with_a_number_is_a_limit(self):
        self.assertEqual([("const", "MAX_ITEMS = 25")], found("private const val MAX_ITEMS = 25\n"))
        self.assertEqual([("const", "LIMIT_MS = 10 * 60_000L")], found("    const val LIMIT_MS = 10 * 60_000L\n"))
        self.assertEqual([("const", "MAX_BYTES = 1L shl 30")], found("const val MAX_BYTES = 1L shl 30\n"))

    def test_a_constant_that_is_no_number_is_not(self):
        self.assertEqual([], found('const val KEY_NAME = "limit"\nval COLOURS = listOf("a")\n'))
        self.assertEqual([], found("const val ALIAS = OTHER_NAME\n"))

    def test_a_default_with_a_name_of_a_limit_is_a_limit(self):
        self.assertEqual([("const", "limitMs = 5_000")], found("class A(private val limitMs: Long = 5_000)\n"))
        self.assertEqual([], found("class A(val colour: Int = 5_000)\n"))

    def test_the_edges_zero_and_one_are_no_limits_of_a_constant_or_a_default(self):
        self.assertEqual([], found("class A(val maxCount: Int = 1, val size: Int = 0)\n"))

    def test_a_number_in_hex_is_a_mask_and_a_unit_of_the_layout_is_no_limit(self):
        self.assertEqual([], found("const val MASK = 0xFFFFFFFFL\nval x = y.coerceIn(0.dp, 8.dp)\n"))

    def test_a_clamp_with_a_number_a_constant_or_indices_is_a_limit(self):
        self.assertEqual([("coerce", "coerceIn(0, 100)")], found("val a = b.coerceIn(0, 100)\n"))
        self.assertEqual(
            [("coerce", "coerceAtLeast(1)"), ("coerce", "coerceAtMost(MAX_SIZE)")],
            found("val a = b.coerceAtLeast(1).coerceAtMost(MAX_SIZE)\n"),
        )
        self.assertEqual([("coerce", "coerceIn(list.indices)")], found("val a = b.coerceIn(list.indices)\n"))
        self.assertEqual([], found("val a = b.coerceIn(low, high)\n"))

    def test_a_clamp_over_several_lines_is_one_limit(self):
        self.assertEqual(
            [("coerce", "coerceIn(0, MAX_MINUTES.toLong())")],
            found("val a = b.coerceIn(\n    0,\n    MAX_MINUTES.toLong()\n)\n"),
        )

    def test_a_cut_of_a_list_by_a_number_is_a_limit(self):
        self.assertEqual(
            [("cut", "take(12)"), ("cut", "chunked(50)"), ("cut", "repeat(4)")],
            found("a.take(12)\nb.chunked(50)\nrepeat(4) { }\n"),
        )
        self.assertEqual([], found("a.take(1)\nb.drop(1)\nc.take(count)\nrepeat(times) { }\n"))

    def test_a_comparison_with_a_number_other_than_zero_and_one_is_a_limit(self):
        self.assertEqual([("compare", "if (size > 100")], found("if (size > 100) return\n"))
        self.assertEqual([("compare", "if (50 <=")], found("if (50 <= size) return\n"))
        self.assertEqual([("compare", "if (status == 404")], found("if (status == 404) return\n"))
        self.assertEqual([("compare", "if (share >= 0.5f")], found("if (share >= 0.5f) return\n"))

    def test_a_comparison_with_zero_one_or_minus_one_is_not(self):
        self.assertEqual([], found("if (size > 0 && n == 1 && m != -1 && x >= 0.0f) return\n"))

    def test_the_arrow_of_a_branch_is_no_comparison(self):
        self.assertEqual([], found("val b = when (x) {\n    A -> 16\n    B -> 24\n}\n"))

    def test_a_comparison_with_the_version_of_android_is_a_version_gate(self):
        self.assertEqual(
            [("sdk", "if (Build.VERSION.SDK_INT >= 34")], found("if (Build.VERSION.SDK_INT >= 34) go()\n")
        )

    def test_a_range_with_a_number_or_a_constant_at_both_ends_is_a_limit(self):
        self.assertEqual([("range", "1..31")], found("if (day in 1..31) go()\n"))
        self.assertEqual([("range", "1..MAX_MINUTES")], found("if (t in 1..MAX_MINUTES) go()\n"))
        self.assertEqual([("range", "500..599")], found("when (s) { in 500..599 -> 1 }\n"))
        self.assertEqual([], found("for (i in 0 until size) go()\n"))

    def test_a_wait_or_a_timeout_with_a_number_is_a_limit(self):
        self.assertEqual(
            [("time", "delay(300)"), ("time", "connectTimeout(20)")],
            found("delay(300)\nclient.connectTimeout(20, SECONDS)\n"),
        )
        self.assertEqual([], found("delay(wait)\n"))

    def test_a_clock_plus_a_number_is_a_limit(self):
        self.assertEqual(
            [("time", "currentTimeMillis() + 15 * 60_000")],
            found("val end = System.currentTimeMillis() + 15 * 60_000\n"),
        )

    def test_the_size_of_an_array_or_a_buffer_is_a_limit(self):
        self.assertEqual(
            [("buffer", "ByteArray(8192)"), ("buffer", "FloatArray(SIZE / 2)")],
            found("val a = ByteArray(8192)\nval b = FloatArray(SIZE / 2)\n"),
        )
        self.assertEqual([], found("val a = ByteArray(size)\nval b = ByteArray(0)\n"))

    def test_a_table_of_three_numbers_or_more_is_a_limit(self):
        self.assertEqual([("table", "listOf(60, 360, 1440)")], found("val steps = listOf(60, 360, 1440)\n"))
        self.assertEqual([], found("val two = listOf(60, 360)\n"))

    def test_the_least_or_the_most_of_a_value_and_a_number_is_a_limit(self):
        self.assertEqual([("bound", "minOf(a, 240_000L)")], found("val x = minOf(a, 240_000L)\n"))
        self.assertEqual([], found("val x = maxOf(a, 0)\nval y = minOf(a, b)\n"))

    def test_a_limit_in_sql_is_found_in_the_text_of_the_query(self):
        self.assertEqual(
            [("sql", "LIMIT 30"), ("sql", "OFFSET 5")],
            found('val q = "SELECT x FROM t ORDER BY y LIMIT 30 OFFSET 5"\n'),
        )
        self.assertEqual([], found('val q = "SELECT x FROM t LIMIT ? OFFSET ?"\n'))


class WhatIsNotRead(unittest.TestCase):
    def test_comments_and_text_hold_no_limit(self):
        text = (
            "// if (size > 100) take(5)\n"
            "/* const val MAX_X = 5 */\n"
            "/**\n * Up to coerceIn(0, 9) of them, if size > 100.\n */\n"
            'val s = "size > 100 and take(5) and coerceIn(1, 2)"\n'
            'val r = """\n  if (size > 100) take(5)\n"""\n'
        )
        self.assertEqual([], found(text))

    def test_code_inside_a_template_is_read(self):
        text = 'val s = "' + "$" + '{if (size > 100) 1 else 2}"\n'
        self.assertEqual([("compare", "val s = \"$" + "{if (size > 100")], found(text))

    def test_a_quote_inside_a_character_or_an_escape_does_not_end_the_text(self):
        self.assertEqual([("compare", "val big = c == && n > 100")], found("val big = c == 'x' && n > 100\n"))
        self.assertEqual([("cut", "take(7)")], found('val s = "a \\"quoted\\" size > 100"\nlist.take(7)\n'))

    def test_a_block_comment_inside_a_block_comment_ends_with_the_outer_one(self):
        self.assertEqual([("cut", "take(9)")], found("/* a /* b */ take(5) */ list.take(9)\n"))


class Position(unittest.TestCase):
    def test_equal_limits_of_a_file_are_counted_in_the_order_of_the_file(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            source = root / "core" / "src" / "main" / "kotlin" / "A.kt"
            source.parent.mkdir(parents=True)
            source.write_text("a.take(4)\nb.take(5)\nc.take(4)\n", encoding="utf-8")
            rows = [row[1:4] for row in list_limits.listing(root)]
            self.assertEqual([("cut", "take(4)", 1), ("cut", "take(5)", 1), ("cut", "take(4)", 2)], rows)

    def test_the_position_names_a_limit_and_the_line_does_not(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            source = root / "app" / "src" / "main" / "kotlin" / "B.kt"
            source.parent.mkdir(parents=True)
            source.write_text("\n\n\nconst val MAX_X = 7\n", encoding="utf-8")
            self.assertEqual(
                [("app/src/main/kotlin/B.kt", "const", "MAX_X = 7", 1, 4)], list_limits.listing(root)
            )

    def test_only_the_main_code_of_core_and_app_is_read(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            for place in ("core/src/test/kotlin", "app/src/androidTest/kotlin", "lint-rules/src/main/kotlin"):
                source = root / place / "C.kt"
                source.parent.mkdir(parents=True)
                source.write_text("const val MAX_Y = 9\n", encoding="utf-8")
            self.assertEqual([], list_limits.listing(root))


class Command(unittest.TestCase):
    def test_each_line_has_five_columns_separated_by_a_tab(self):
        with tempfile.TemporaryDirectory() as folder:
            source = pathlib.Path(folder) / "core" / "src" / "main" / "kotlin" / "D.kt"
            source.parent.mkdir(parents=True)
            source.write_text("val a = b.coerceIn(0, 10)\n", encoding="utf-8")
            done = subprocess.run([sys.executable, "-I", str(SCRIPT), folder], capture_output=True, text=True, check=True)
            self.assertEqual(["core/src/main/kotlin/D.kt\tcoerce\tcoerceIn(0, 10)\t1\t1"], done.stdout.splitlines())

    def test_the_list_of_this_repository_is_not_empty(self):
        done = subprocess.run([sys.executable, "-I", str(SCRIPT)], capture_output=True, text=True, check=True)
        self.assertGreater(len(done.stdout.splitlines()), 100)


if __name__ == "__main__":
    unittest.main()
