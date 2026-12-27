package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Every loop has a limit that its code shows. A chain whose length its data decides, such as the
 * causes of an error, is followed with the function chain of core, which stops after a number of
 * steps. A list that comes in pages is read with a for loop over the numbers of the pages.
 *
 * A while loop shows its limit when its condition compares a number, or when it reads a cursor, a
 * JSON reader or a buffer to the end. A loop that waits in every round, such as the one that reads
 * the position of the player, runs as long as its screen or its service. Every other loop is named
 * in [open] with what ends it, and [OPEN_LOOPS] is a limit in .github/limits.json that only goes
 * down.
 */
class LoopLimitRulesTest {
    /** A loop by its file and its first line, and what ends it. */
    private val open = mapOf(
        "FolderScanner.kt: while (pending.isNotEmpty())" to
            "the walk stops at a depth of 24 folders and at 200,000 files",
        "FreezeWatch.kt: while (!Thread.currentThread().isInterrupted)" to
            "the watch sleeps in every round and runs as long as the app",
        "DownloadWorker.kt: while (!isStopped && ending == null)" to
            "every turn takes a song out of the queue, sets it aside or waits for its next try",
        "MainViewModel.kt: while (account.isNotBlank() && account == app.tidal.accountId &&" to
            "every round takes the changes out that it sent, and an error ends it",
        "OfflineExporter.kt: while (true)" to "the head of a file is refused above 2 MiB",
        "RangedDownload.kt: while (true)" to "a file is refused above its largest size",
        "FlacMp4.kt: while (true)" to "every round reads a box, and the segment ends the loop",
        "OutputSink.kt: while (held.isNotEmpty())" to "one buffer is held at most",
        "PlayerScreen.kt: while (true)" to
            "every round waits for the finger, and the loop runs as long as the row",
        "SongFileReader.kt: do {" to "every round reads on, and the end of the file ends the loop",
        "Spectrum.kt: while (j and bit != 0)" to "every round moves the bit down by one place",
        "TestDocumentsProvider.kt: while (file.exists())" to
            "a test folder holds a few files of one name"
    )

    private val sources = listOf("src/main", "src/debug", "../core/src/main").flatMap { root ->
        File(root).walkTopDown().filter { it.extension == "kt" }.toList()
    }.map { it.name to SourceText.code(it.readText()) }

    /** The loops of [code] that show no limit, each by its first line. */
    private fun withoutALimit(code: String): List<String> {
        val whiles = Regex("""\bwhile\s*\(""").findAll(code).mapNotNull { start ->
            val rest = code.substring(start.range.first)
            val head = SourceText.find(rest, "while").first().text
            val body = body(rest, head)
            head.lines().first().trim().takeUnless {
                body == null || SHOWN.containsMatchIn(head) || WAITS.containsMatchIn(body)
            }
        }
        val others = Regex("""\bdo\s*\{""").findAll(code).map { "do {" }
        return (whiles + others).toList()
    }

    /** The body of the loop that [rest] begins with, or null for the end of a do loop. */
    private fun body(rest: String, head: String): String? {
        val after = rest.drop(head.length)
        if (after.trimStart().startsWith("{")) {
            return SourceText.find(rest, "while", withBlock = true).first().text.drop(head.length)
        }
        // The body of a loop without a block is on its line.
        return after.lineSequence().first().takeIf { line -> line.any { it.isLetter() } }
    }

    @Test fun everyLoopShowsItsLimitOrIsNamedWithWhatEndsIt() {
        val found = sources.flatMap { (file, code) -> withoutALimit(code).map { "$file: $it" } }
        assertEquals(
            "Follow a chain with the function chain, count the rounds with a for loop, or show the limit in the condition",
            open.keys.sorted(),
            found.sorted()
        )
        assertEquals("The number is a limit in .github/limits.json", OPEN_LOOPS, open.size)
    }

    @Test fun aChainIsFollowedOnlyThroughTheSharedFunction() {
        val chains = sources.filter { (_, code) -> Regex("""\bgenerateSequence\b""") in code }
        assertEquals(
            "generateSequence has no limit of its own. Use the function chain of core",
            listOf("Chains.kt"),
            chains.map { it.first }
        )
    }

    @Test fun theRuleSeesALoopWithoutALimit() {
        val without = listOf(
            "while (true) { read() }",
            "while (page != null) { page = page.parent }",
            "while (rows.isNotEmpty()) take(rows)",
            "do { read() } while (cursor != null)",
            "while (more) {\n    launch { read() }\n}"
        )
        for (loop in without) assertEquals(loop, 1, withoutALimit("fun f() { $loop }").size)
        val with = listOf(
            "while (read < count) { read += next() }",
            "while (rows.moveToNext()) add(rows)",
            "while (reader.hasNext()) { read(reader) }",
            "while (true) { delay(1_000); look() }",
            "while (true) awaitPointerEvent()",
            "for (page in 1..500) { read(page) }",
            "repeat(500) { read(it) }"
        )
        for (loop in with) assertEquals(loop, 0, withoutALimit("fun f() { $loop }").size)
    }

    private companion object {
        const val OPEN_LOOPS = 12

        /** A comparison with a number, or a reader that comes to its end. */
        val SHOWN = Regex("""[^-<>]\s?[<>]=?\s|\b(?:moveToNext|hasNext|hasRemaining)\(\)""")

        /** A round that waits lets the scope of its coroutine end the loop. */
        val WAITS = Regex("""\b(?:delay\(|awaitPointerEvent\(|withFrameNanos\b)""")
    }
}
