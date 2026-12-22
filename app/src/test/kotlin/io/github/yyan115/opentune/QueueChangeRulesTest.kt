package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The player gives the whole queue to Android at every change of it. So songs join or leave the
 * queue together, in one change, and no loop changes it for each of them.
 */
class QueueChangeRulesTest {
    /** The functions of [code] that change the queue song by song in a loop. */
    private fun changesOfALoop(code: String): List<String> {
        val change = """(?:(?:add|remove|move|replace)MediaItem|(?:remove|move)Queue|vm\.queue)\b"""
        val handedOver = Regex("""(?:forEach|onEach|map)\w*\([\w.]*::$change""").findAll(code)
        val called = Regex("""(?<!:)\b$change\(""").findAll(code).filter {
            blocksAround(code, it.range.first).any(loopBlock::containsMatchIn)
        }
        val function = Regex("""\bfun (?:\w+\.)?(\w+)\(""")
        return (handedOver + called).map {
            function.findAll(code.substring(0, it.range.first)).last().groupValues[1]
        }.toList()
    }

    // Fixes the kind (rule): Freeze when AI content is switched off with thousands of songs in the play queue
    @Test fun noLoopChangesTheQueueSongBySong() {
        val few = mapOf("removeLocal" to "the places of one file of the device in the queue")
        val sources = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }
        assertEquals(
            "The songs leave or join the queue in one change, with the functions for many items",
            few.keys.toList(),
            sources.flatMap { changesOfALoop(SourceText.code(it.readText())) }.toList()
        )
        for (body in listOf(
            "while (i > 0) { if (marked(i)) removeMediaItem(i--) }",
            "songs.forEach { player.addMediaItem(item(it)) }",
            "for (song in songs) { vm.queue(song) }",
            "places.forEach(player::removeMediaItem)"
        )) {
            assertEquals(body, listOf("page"), changesOfALoop("fun page() {\n    $body\n}"))
        }
        val once = "fun page() { songs.forEach { add(it) }\n player.addMediaItems(songs) }"
        assertEquals(emptyList<String>(), changesOfALoop(once))
    }
}
