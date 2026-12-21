package io.github.yyan115.opentune.core

import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.checkAll
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * What goes into the stored forms of the app comes out again: a track as its text, a track in a
 * backup, and the queue that is saved. The content is made up: texts with every kind of sign, the
 * largest numbers, and queues from none to ten thousand tracks.
 */
class StoredDataTest {
    private val tracks: Arb<Track> = arbitrary { MadeUp.track(it.random) }

    private fun text(track: Track) = JSONObject(JsonCodec.encodeTrack(track).toString())

    @Test fun aTrackComesBackFromItsText() = runBlocking<Unit> {
        checkAll(Generated.cases(1_000), tracks) { track ->
            assertEquals(track, JsonCodec.decodeTrack(text(track)))
        }
    }

    @Test fun everySignComesBackInEveryTextOfATrack() {
        for ((name, sign) in MadeUp.signs) {
            val track = Track(
                "1",
                sign,
                sign,
                sign,
                sign,
                albumArtist = sign,
                tags = listOf(sign, "", sign)
            )
            assertEquals(name, track, JsonCodec.decodeTrack(text(track)))
        }
    }

    @Test fun theLargestAndSmallestNumbersComeBack() {
        val track = Track(
            "1", "t", "a", durationMs = Long.MAX_VALUE, addedAt = Long.MAX_VALUE,
            trackNumber = Int.MAX_VALUE, discNumber = Int.MAX_VALUE,
            replayGain = Double.MAX_VALUE, peak = Double.MIN_VALUE
        )
        assertEquals(track, JsonCodec.decodeTrack(text(track)))
        val least = track.copy(
            durationMs = Long.MIN_VALUE,
            addedAt = Long.MIN_VALUE,
            trackNumber = Int.MIN_VALUE,
            discNumber = 1,
            replayGain = -Double.MAX_VALUE,
            peak = -Double.MIN_VALUE
        )
        assertEquals(least, JsonCodec.decodeTrack(text(least)))
    }

    @Test fun aTrackOfABackupComesBackWithoutItsFileAndItsQuality() = runBlocking<Unit> {
        checkAll(Generated.cases(1_000), tracks) { track ->
            val written = JSONObject(JsonCodec.encodeBackupTrack(track).toString())
            assertEquals(
                track.copy(localUri = null, quality = null),
                JsonCodec.decodeBackupTrack(written)
            )
        }
    }

    @Test fun aListOfTracksComesBackFromItsText() = runBlocking<Unit> {
        checkAll(Generated.cases(100), arbitrary { it.random.nextInt(0, 40) }) {
            val list = MadeUp.tracks(Random(it.toLong()), it)
            assertEquals(list, JsonCodec.decodeTracks(JsonCodec.encodeTracks(list).toString()))
        }
    }

    @Test fun theMarksOfAQueueComeBack() = runBlocking<Unit> {
        checkAll(Generated.cases(500), arbitrary { it.random }) { random ->
            val size = random.nextInt(0, 60)
            val marks = List(size) { random.nextBoolean() }
            assertEquals(marks, QueueOrder.decode(QueueOrder.encode(marks), size))
        }
    }

    // The saved queue

    private fun saved(queue: List<Track>, index: Int, position: Long): SavedQueue.Restored? {
        val manual = List(queue.size) { it % 3 == 0 }
        val snapshot = QueueSnapshot(
            queue.map { JsonCodec.encodeTrack(it).toString() },
            manual,
            index,
            position,
            shuffle = true,
            repeat = 2
        )
        val values = mapOf(
            "queue" to snapshot.tracksJson(),
            "manual" to snapshot.manualMarks(),
            "index" to snapshot.index,
            "position" to snapshot.positionMs,
            "shuffle" to snapshot.shuffle,
            "repeat" to snapshot.repeat
        )
        return SavedQueue.read(values) { runCatching { JsonCodec.decodeTracks(it) }.getOrNull() }
    }

    private fun expected(queue: List<Track>, index: Int, position: Long) = SavedQueue.Restored(
        queue,
        List(queue.size) { it % 3 == 0 },
        index,
        position,
        true,
        2
    )

    @Test fun aSavedQueueOfEverySizeComesBack() {
        val random = Random(MadeUp.seed)
        for (size in listOf(1, 2, 3, 100, 10_000)) {
            val queue = MadeUp.tracks(random, size)
            for (index in listOf(0, size - 1)) {
                for (position in listOf(0L, 1L, Long.MAX_VALUE)) {
                    assertEquals(
                        "$size tracks, place $index, $position ms",
                        expected(queue, index, position),
                        saved(queue, index, position)
                    )
                }
            }
        }
    }

    @Test fun anEmptySavedQueueIsNoQueue() {
        assertNull(saved(emptyList(), 0, 0))
    }

    @Test fun aSavedQueueKeepsEverySignOfItsTracks() {
        val queue = MadeUp.signs.mapIndexed { number, (_, sign) ->
            Track("$number", sign, sign, sign, tags = listOf(sign))
        }
        assertEquals(expected(queue, 2, 5), saved(queue, 2, 5))
    }

    @Test fun aSavedQueueOfAnyPlaceAndPositionComesBack() = runBlocking<Unit> {
        checkAll(Generated.cases(300), arbitrary { it.random }) { random ->
            val queue = MadeUp.tracks(random, random.nextInt(1, 30))
            val index = random.nextInt(0, queue.size)
            val position = random.nextLong(0, Long.MAX_VALUE)
            assertEquals(expected(queue, index, position), saved(queue, index, position))
        }
    }
}
