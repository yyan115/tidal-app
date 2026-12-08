package io.github.yyan115.opentune

import io.github.yyan115.opentune.data.DebugLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DebugLogTest {
    @get:Rule val folder = TemporaryFolder()
    private var time = 1_796_700_000_000L
    private fun log(limit: Int = 1_000) = DebugLog(folder.root.resolve("debug/events.log"), limit) { time += 1_000; time }

    @Test fun keepsTheNewestLinesOnly() {
        val log = log(limit = 100)
        repeat(500) { log.playback("Line $it") }
        val kept = log.entries()
        assertEquals(100, kept.size)
        assertEquals("Line 499", kept.last().text)
        assertEquals("Line 400", kept.first().text)
        assertTrue("The file stays small", folder.root.resolve("debug/events.log").readLines().size <= 120)
    }

    @Test fun writesNothingThatCouldNameTheListener() {
        val log = log()
        log.playback("Opened /storage/emulated/0/Music/Anna's songs/Track.flac")
        log.error("Request failed", java.io.IOException("https://api.tidal.com/v1/users/12345678/favorites?token=abcdef was reset for anna@example.org"))
        log.crash(IllegalStateException("content://media/external/audio/media/42 is gone\nsecond line"))
        val text = folder.root.resolve("debug/events.log").also { log.entries() }.readText()
        listOf("Anna", "Track.flac", "12345678", "abcdef", "anna@example.org", "media/42").forEach { assertFalse("$it is in the file: $text", text.contains(it)) }
        assertTrue(text.contains("java.io.IOException"))
        assertTrue(text.contains("at io.github.yyan115.opentune.DebugLogTest"))
        assertEquals("A line for each entry", 3, text.trim().lines().size)
    }

    @Test fun theReportNamesTheDateOnceAndEveryTime() {
        val log = log()
        log.playback("First"); log.playback("Second")
        time += 86_400_000
        log.playback("Next day")
        val lines = DebugLog.format(log.entries())
        assertEquals(5, lines.size)
        assertTrue(lines[0].matches(Regex("\\d{4}-\\d\\d-\\d\\d")))
        assertTrue(lines[1].matches(Regex("\\d\\d:\\d\\d:\\d\\d  First")))
        assertTrue(lines[3].matches(Regex("\\d{4}-\\d\\d-\\d\\d")))
    }

    @Test fun aLogThatWasNeverWrittenIsEmpty() { assertEquals(emptyList<DebugLog.Entry>(), log().entries()) }
}
