package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import io.github.yyan115.opentune.core.SongTries
import io.github.yyan115.opentune.playback.PlaybackFailures
import io.github.yyan115.opentune.playback.PlaybackFailures.Kind
import io.github.yyan115.opentune.playback.PlaybackRecovery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How the player goes on after a failure. The outputs open or stay closed as each test asks, at the
 * moment when the first audio of a song reaches them. Songs with an even number have 16 bits and
 * the others 24.
 */
@UnstableApi
class PlaybackRecoveryTest : PlayerBase() {
    /** The next [count] outputs stay closed, and every later one opens. */
    private fun closedOutputs(count: Int) {
        var asked = 0
        h.opens = { asked++ >= count }
    }

    private fun queue(vararg numbers: Int) = h.setQueue(numbers.map { song(it) })

    /** Lets the clock run until an output is open, or until nothing is tried any more. */
    private fun everyTryIsOver() {
        repeat(200) {
            val stopped = h.player.playbackState == Player.STATE_IDLE && !h.waits
            if (stopped || h.float.opened || h.integer.opened) return
            h.idle(PlayerHarness.STEP_MS)
        }
        error("The tries never end: ${h.recoveries}")
    }

    private fun playOn() {
        h.player.play()
        h.settle()
    }

    // Fixes: Song skipped after a short failure of the decoder or sound output
    @Test fun aSongOf24BitsKeepsItsBitsWhenItsOutputDoesNotOpenAtOnce() {
        // The song before it has 24 bits as well, as in the queue in which the fault was seen, and
        // the one after it has 16.
        queue(3, 1, 0)
        playOn()
        closedOutputs(2)
        h.float.encodings.clear()
        h.player.seekToNextMediaItem()
        h.settle()
        everyTryIsOver()
        assertEquals("The song that was chosen plays", 1, h.player.currentMediaItemIndex)
        assertTrue(h.recoveries.toString(), h.player.isPlaying)
        assertEquals("No song of 16 bits took its place", emptyList<Int>(), h.integer.encodings)
        assertEquals(setOf(C.ENCODING_PCM_24BIT), h.float.encodings.toSet())
        assertEquals(listOf("retrying", "retrying", "retry in 1 s"), h.recoveries)
    }

    // Fixes the kind (table): Song skipped after a short failure of the decoder or sound output
    @Test fun aSongPlaysOnAfterEveryNumberOfFailuresThatItsTriesCoverWhereverItIs() {
        val tries = SongTries.DEFAULT_WAITS.size
        for (failures in 0..tries + 1) {
            for (startMs in listOf(0L, 1_500L)) {
                for (plays in listOf(true, false)) {
                    val name = "$failures failures at $startMs ms, plays $plays"
                    h.kill()
                    h.build()
                    closedOutputs(failures)
                    h.setQueue(listOf(song(1), song(0)), positionMs = startMs)
                    h.player.playWhenReady = plays
                    h.settle()
                    // The tries that wait are made for a song that plays. A paused one is tried
                    // again when the listener presses play, so it stays where it is.
                    everyTryIsOver()
                    val skipped = plays && failures > tries
                    assertEquals(name, if (skipped) 1 else 0, h.player.currentMediaItemIndex)
                    if (plays) assertTrue("$name: ${h.recoveries}", h.player.isPlaying)
                    if (!skipped) assertTrue(name, h.player.currentPosition >= startMs)
                    assertEquals(name, skipped, "skipping" in h.recoveries)
                }
            }
        }
    }

    // Fixes: Song skipped after a short failure of the decoder or sound output
    @Test fun aPausedSongStaysWhenThePhoneFails() {
        closedOutputs(1)
        queue(1, 0)
        h.settle()
        everyTryIsOver()
        assertEquals(listOf("retrying"), h.recoveries)
        assertEquals(0, h.player.currentMediaItemIndex)
        assertFalse(h.player.isPlaying)
        playOn()
        assertTrue(h.player.isPlaying)
        assertEquals(0, h.player.currentMediaItemIndex)
    }

    @Test fun aSongThatWaitsForATryGivesWayToAVideo() {
        closedOutputs(2)
        queue(1, 0)
        playOn()
        h.idle(600)
        assertEquals("retry in 1 s", h.recoveries.last())
        h.videoPlays = true
        h.idle(5_000)
        assertEquals("retry dropped: paused", h.recoveries.last())
        assertFalse("An output opened beside the video", h.float.opened)
        // The video is over, and the listener presses play.
        h.videoPlays = false
        h.player.prepare()
        playOn()
        assertTrue(h.player.isPlaying)
        assertEquals(0, h.player.currentMediaItemIndex)
        // The song that waits for its connection does not play over the video when it is back.
        h.onDevice = false
        h.setQueue(listOf(h.songs.damaged))
        h.settle()
        h.videoPlays = true
        h.recovery.connected()
        assertFalse(h.player.playWhenReady)
    }

    @Test fun aQueueWhoseOutputsNeverOpenStopsAfterFiveSongs() {
        h.opens = { false }
        queue(0, 1, 2, 3, 4, 5, 0, 1)
        playOn()
        h.idle(60_000)
        assertEquals(PlaybackRecovery.MAX_SKIPPED, h.player.currentMediaItemIndex)
        assertEquals("playback stopped: 5 songs in a row failed", h.recoveries.last())
        assertEquals(Player.STATE_IDLE, h.player.playbackState)
        // The listener chooses another song, and its queue skips five again.
        h.recovery.chosen()
        h.opens = { true }
        h.player.seekTo(0, 0)
        h.player.prepare()
        h.settle()
        assertTrue(h.player.isPlaying)
    }

    @Test fun aSongThatPlayedInBetweenStartsTheCountOfTheSkippedSongsAgain() {
        // The songs of 24 bits fail at every try, and those of 16 bits play.
        h.opens = { it == "integer" }
        queue(1, 0, 3, 2, 5, 4, 1, 0, 3, 2, 5, 4, 1, 0)
        playOn()
        h.idle(140_000)
        assertEquals(
            "Seven songs were skipped, and never two in a row",
            7,
            h.recoveries.count { it == "skipping to next song: 1 skipped in a row" }
        )
        assertEquals(Player.STATE_ENDED, h.player.playbackState)
    }

    @Test fun anExpiredAddressAndAnOverloadedServerPassBy() {
        val answers = mapOf(
            400 to Kind.SONG, 402 to Kind.SONG, 403 to Kind.PASSING, 404 to Kind.SONG,
            428 to Kind.SONG, 429 to Kind.PASSING, 430 to Kind.SONG, 499 to Kind.SONG,
            500 to Kind.PASSING, 599 to Kind.PASSING, 600 to Kind.SONG
        )
        for ((code, kind) in answers) {
            val answer = HttpDataSource.InvalidResponseCodeException(
                code,
                null,
                null,
                emptyMap(),
                DataSpec(Uri.parse("https://example.com/song")),
                ByteArray(0)
            )
            assertEquals(
                "HTTP $code",
                kind,
                PlaybackFailures.kind(
                    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                    listOf(answer),
                    onDevice = false
                )
            )
        }
    }

    /** The answer of a server that is busy, with the seconds that it asks to be left alone. */
    private fun busy(seconds: Int?) = PlaybackException(
        "busy",
        HttpDataSource.InvalidResponseCodeException(
            503,
            null,
            null,
            seconds?.let { mapOf("retry-after" to listOf("$it")) }.orEmpty(),
            DataSpec(Uri.parse("https://example.com/song")),
            ByteArray(0)
        ),
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
    )

    /** A player that stopped on [error], with a recovery whose waits do not end. */
    private inner class Stopped(private val error: PlaybackException) : ForwardingPlayer(h.player) {
        val waits = mutableListOf<Long>()
        var prepared = 0
        val recovery = PlaybackRecovery(
            this,
            CoroutineScope(Dispatchers.Unconfined),
            {},
            { false },
            { false },
            {
                waits += it
                awaitCancellation()
            },
            HalfRandom
        )

        override fun getPlayerError() = error

        override fun prepare() {
            prepared++
        }
    }

    @Test fun aSongWaitsAsLongAsABusyServerAsks() {
        val rows = mapOf(
            null to 2_000L,
            1 to 2_000L,
            7 to 7_500L,
            119 to 119_500L,
            120 to 120_500L,
            121 to 120_500L,
            3_600 to 120_500L
        )
        for ((seconds, wait) in rows) {
            val stopped = Stopped(busy(seconds))
            stopped.recovery.failed(busy(seconds)) { again -> assertTrue(again) }
            assertEquals("$seconds s", listOf(wait), stopped.waits)
            // The phone changes its network. That ends the wait only when the server named none.
            stopped.recovery.connected()
            assertEquals("$seconds s", if (seconds == null) 1 else 0, stopped.prepared)
        }
    }

    @Test fun aSongWhoseFileIsGoneIsSkippedAtOnce() {
        h.songs.file(song(1).id).delete()
        queue(1, 0)
        playOn()
        assertEquals(1, h.player.currentMediaItemIndex)
        assertTrue(h.player.isPlaying)
        assertEquals(
            listOf("skipping", "skipping to next song: 1 skipped in a row"),
            h.recoveries
        )
        // The last song has none after it.
        queue(1)
        playOn()
        assertEquals("playback stopped: no next song", h.recoveries.last())
    }

    @Test fun aLostConnectionWaitsLongerEachTimeAndPlaysAtOnceWhenItIsBack() {
        queue(0, 1)
        playOn()
        val lost = PlaybackException(
            "lost",
            null,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        )
        // The player does not wait for a song that plays, so each wait ends without a try.
        repeat(2) { h.recovery.failed(lost) { again -> assertTrue(again) } }
        assertEquals(listOf("retry in 2 s", "retry in 4 s"), h.recoveries)
        h.idle(5_000)
        assertEquals("retry dropped: song playing again", h.recoveries.last())
        // Without an error there is nothing to go on with.
        val before = h.recoveries.size
        h.recovery.connected()
        assertEquals(before, h.recoveries.size)
    }
}
