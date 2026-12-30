package io.github.yyan115.opentune.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SavedQueueTest {
    private val tracks = listOf("1", "2", "3").map { Track(it, "Song $it", "Artist") }

    private fun saved(vararg changes: Pair<String, Any>): Map<String, Any> = mapOf(
        "queue" to JsonCodec.encodeTracks(tracks),
        "manual" to "1",
        "index" to 2,
        "position" to 12_000L,
        "shuffle" to true,
        "repeat" to 2
    ) + changes

    private fun read(values: Map<String, Any>) = SavedQueue.read(values, JsonCodec::decodeTracks)

    // Fixes: Autoplay and the saved queue not working when playback starts from a headset, a car or the widget
    @Test fun aSavedQueueComesBackWithItsPlaceAndItsModes() {
        assertEquals(
            SavedQueue.Restored(tracks, listOf(false, true, false), 2, 12_000, true, 2),
            read(saved())
        )
    }

    @Test fun nothingUsableBringsBackNothing() {
        assertNull(read(emptyMap()))
        assertNull(read(saved("queue" to "[]")))
        assertNull(SavedQueue.read(saved()) { null })
    }

    @Test fun aPlaceAfterTheEndOfTheQueueIsTheLastTrack() {
        assertEquals(2, read(saved("index" to 40))?.index)
        assertEquals(0, read(saved("index" to -3))?.index)
    }

    @Test fun theOrderFromBeforeShuffleNamesEachPlaceOfTheQueueOnce() {
        assertEquals(listOf(2, 0, 1), read(saved("order" to "2,0,1"))?.order)
        assertEquals(listOf(1), read(saved("order" to "1,3,-1,x,1"))?.order)
        assertEquals(emptyList<Int>(), read(saved("order" to ""))?.order)
        assertEquals(listOf(2, 0), read(saved("order" to "2,,99999999999999999999,0,"))?.order)
    }

    @Test fun whatIsMissingTakesItsDefault() {
        val queue = read(mapOf("queue" to JsonCodec.encodeTracks(tracks)))
        assertEquals(
            SavedQueue.Restored(tracks, listOf(false, false, false), 0, 0, false, 0),
            queue
        )
        assertEquals(listOf(false, false, false), read(saved("manual" to "7,x"))?.manual)
    }
}
