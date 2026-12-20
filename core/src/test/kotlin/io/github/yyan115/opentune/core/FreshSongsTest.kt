package io.github.yyan115.opentune.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class FreshSongsTest {
    private var minutes = 0
    private var played = emptySet<String>()
    private val since = mutableListOf<Long>()
    private val log = mutableListOf<String>()
    private val songs = FreshSongs(
        { minutes },
        {
            since += it
            played
        },
        log::add,
        { 10_000_000L }
    )
    private val list = listOf("1", "2", "3").map { Track(it, "Song $it", "Artist") }

    private fun of(source: String) = runBlocking { songs.of(list, source) }.map(Track::id)

    @Test fun withTheSettingOffNothingIsLookedUpAndEveryOneStays() {
        played = setOf("1")
        assertEquals(listOf("1", "2", "3"), of("radio"))
        assertEquals(emptyList<Long>(), since)
        assertEquals(listOf("radio: 3 songs"), log)
    }

    @Test fun theSongsThatPlayedInTheWindowAreLeftOutAndCounted() {
        minutes = 30
        played = setOf("2")
        assertEquals(listOf("1", "3"), of("autoplay"))
        assertEquals(listOf(10_000_000L - 30 * 60_000L), since)
        assertEquals(listOf("autoplay: 2 songs, 1 played lately left out"), log)
    }
}
