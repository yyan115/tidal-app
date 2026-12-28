package io.github.yyan115.opentune

import io.github.yyan115.opentune.playback.PlayedSource
import io.github.yyan115.opentune.playback.PlayedSources
import org.junit.Assert.assertEquals
import org.junit.Test

/** What stays of the songs that played, without a player: which let go, and which forget. */
class PlayedSourcesTest {
    private class Song(private val played: MutableList<String>, val number: Int) : PlayedSource {
        override fun letGo() {
            played.add("let go $number")
        }

        override fun forget() {
            played.add("forget $number")
        }
    }

    private val told = mutableListOf<String>()
    private val played = PlayedSources(whole = 2, known = 3)
    private val songs = List(10) { Song(told, it) }

    private fun play(number: Int) {
        played.remove(songs[number])
        played.idle(songs[number])
        played.trim()
    }

    @Test fun theSongsBeforeTheLastOnesLetGoAndTheOldestOfThemForget() {
        repeat(songs.size, ::play)
        val letGo = (0..7).map { "let go $it" }
        val forgotten = (0..4).map { "forget $it" }
        assertEquals(letGo.toSet() + forgotten, told.toSet())
        assertEquals(letGo.size + forgotten.size, told.size)
    }

    @Test fun aSongThatAPeriodReadsCountsAgainstNoLimit() {
        repeat(3, ::play)
        played.remove(songs[1])
        repeat(3) { play(it + 3) }
        assertEquals(listOf("let go 0", "let go 2", "let go 3"), told)
    }

    @Test fun aSongThatPlaysAgainIsTheLastOneThatWasUsed() {
        repeat(3, ::play)
        play(1)
        play(3)
        assertEquals(listOf("let go 0", "let go 2"), told)
    }

    @Test fun aQueueOfTenThousandSongsKeepsNoMoreThanItsLimits() {
        val kept = PlayedSources()
        val gone = mutableListOf<String>()
        val queue = List(10_000) { Song(gone, it) }
        queue.forEach {
            kept.idle(it)
            kept.trim()
        }
        val whole = queue.size - gone.count { it.startsWith("let go") }
        val known = queue.size - gone.count { it.startsWith("forget") } - whole
        assertEquals(PlayedSources.WHOLE to PlayedSources.KNOWN, whole to known)
    }
}
