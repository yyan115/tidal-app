package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An item of a list that is given exactly a part of the height of the list squeezes its content
 * when the screen is small or the text is large. The content of an empty list goes through
 * CenteredInFreeSpace, which gives it that part of the height as a minimum and lets it grow.
 *
 * A list makes all of its blocks again at every change, also those of rows that nobody sees. One
 * block for all entries, with items or itemsIndexed, makes the rows on the screen only.
 */
class ListItemRulesTest {
    private val sources = File("src/main/kotlin/io/github/yyan115/opentune/ui").listFiles { f ->
        f.extension == "kt"
    }.orEmpty()

    /** A list of the screen, or a function that adds blocks to one. */
    private val inARow = Regex("""^(?:Lazy\w+|item|items|itemsIndexed|stickyHeader)\b""")

    /**
     * The functions that make a block for each entry of a loop, each with why the number of the
     * entries does not grow with the music of the listener.
     */
    private val fewEntries = mapOf(
        "SearchScreen" to "the four kinds of results other than the songs, each a row of its own",
        "pageContent" to "the sections of a page, each with one block for all of its entries"
    )

    private fun code(file: File) = SourceText.code(file.readText())

    @Test fun theSourcesAreFound() {
        assertTrue("Found ${sources.size} files", sources.size > 20)
    }

    @Test fun noScreenGivesAnItemExactlyAPartOfTheListHeight() {
        val calls = sources.filter { it.name != "Components.kt" }.flatMap { file ->
            file.readLines().mapIndexedNotNull { i, line ->
                if (line.contains("fillParentMaxHeight(")) "${file.name}:${i + 1}" else null
            }
        }
        assertTrue(
            "These places fix the height of a list item and must call CenteredInFreeSpace: $calls",
            calls.isEmpty()
        )
    }

    /** The functions of the app that add blocks to a list, such as the rows of a page. */
    private fun rowsOfTheApp(codes: List<String>): List<String> = codes.flatMap { code ->
        Regex("""\bfun Lazy(?:List|Grid)Scope\.(\w+)\(""").findAll(code).map { it.groupValues[1] }
    }

    /** The functions of [code] that add a block to a list in each round of a loop. */
    private fun blocksOfALoop(code: String, own: List<String>): List<String> {
        val names = "item|items|itemsIndexed|stickyHeader|" + own.joinToString("|")
        return Regex("""(?<![\w.])(?:$names)\s*[({]""").findAll(code).filter { call ->
            blocksAround(code, call.range.first).takeWhile { !inARow.containsMatchIn(it) }
                .any(loopBlock::containsMatchIn)
        }.map { functionAround(code, it.range.first) }.toList()
    }

    // Fixes: Slow changes of an open play queue with thousands of songs
    // Fixes the kind (rule): Slow changes of an open play queue with thousands of songs
    @Test fun noListGivesEachEntryABlockOfItsOwn() {
        val codes = sources.map(::code)
        val own = rowsOfTheApp(codes)
        assertTrue("The functions that add rows are not found: $own", "loadingItem" in own)
        assertEquals(
            "A list has one block for all of its entries, with items or itemsIndexed. A loop " +
                "over a few entries goes into the list of this test with what keeps them few",
            fewEntries.keys.sorted(),
            codes.flatMap { blocksOfALoop(it, own) }.distinct().sorted()
        )
    }

    /** The places of [code] that change a list that the screen watches in each round of a loop. */
    private fun changesOfALoop(code: String): List<String> {
        val watched = """\b(?:mutableStateListOf|toMutableStateList)\b"""
        val names = Regex("""va[lr] (\w+)[^=\n]*=[^\n]*$watched""").findAll(code)
            .map { it.groupValues[1] }.toSet()
        if (names.isEmpty()) return emptyList()
        val change = """(?:\s*[+-]=|\.(?:add|remove|set)\w*\(|\[[^\]\n]+\]\s*=[^=])"""
        return Regex("""(?<![\w.])(?:${names.joinToString("|")})$change""").findAll(code)
            .filter { blocksAround(code, it.range.first).any(loopBlock::containsMatchIn) }
            .map { "line ${SourceText.lineAt(code, it.range.first)}" }.toList()
    }

    // Fixes the kind (rule): Slow changes of an open play queue with thousands of songs
    @Test fun noLoopChangesAListOfTheScreenEntryByEntry() {
        val lists = sources.filter { "mutableStateListOf" in code(it) }
        assertTrue("No list that a screen watches is found", lists.isNotEmpty())
        val places = lists.associate { it.name to changesOfALoop(code(it)) }
        assertTrue(
            "Each change of such a list tells the screen, so all entries go in at once: $places",
            places.values.all { it.isEmpty() }
        )
    }

    @Test fun theRulesFindWorkForEachEntry() {
        fun page(body: String) = "@Composable\nfun SomePage(rows: List<String>) {\n    $body\n}\n"
        for (body in listOf(
            "LazyColumn { rows.forEach { item { Text(it) } } }",
            "LazyColumn { rows.forEachIndexed { i, row ->\n item(key = i) { Text(row) } } }",
            "LazyColumn { rows.forEach { row ->\n val text = row.trim()\n item { Text(text) } } }",
            "LazyColumn { for (row in rows) { if (row != \"\") { item { Text(row) } } } }",
            "LazyColumn { repeat(rows.size) { stickyHeader { Text(rows[it]) } } }",
            "LazyColumn { rows.forEach { songRow(it) } }"
        )) {
            assertEquals(body, listOf("SomePage"), blocksOfALoop(page(body), listOf("songRow")))
        }
        for (body in listOf(
            "LazyColumn { items(rows) { Text(it) } }",
            "LazyColumn { item { Column { rows.forEach { Text(it) } } } }",
            "Column { rows.forEach { row -> LazyRow { items(row.toList()) { Text(it) } } } }",
            "LazyColumn { if (rows.isEmpty()) { item { Text(none) } } }"
        )) {
            assertEquals(body, emptyList<String>(), blocksOfALoop(page(body), listOf("songRow")))
        }
        val shown = "val shown = remember { mutableStateListOf<String>() }\n    "
        for (body in listOf(
            "rows.forEach { shown += it }",
            "for (row in rows) { shown.add(row) }",
            "rows.forEachIndexed { i, row -> shown[i] = row }"
        )) {
            assertEquals(body, listOf("line 4"), changesOfALoop(page(shown + body)))
        }
        for (body in listOf("shown.addAll(rows)", "rows.forEach { if (shown[0] == it) stop() }")) {
            assertEquals(body, emptyList<String>(), changesOfALoop(page(shown + body)))
        }
    }
}
