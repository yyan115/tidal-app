package io.github.yyan115.opentune

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.removeSongsOfAccount
import io.github.yyan115.opentune.playback.unresolvedItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * What stays in the queue of the player after a sign-out: the files of the device and the
 * downloads, in their order. The queues are written with a sign for each song: s for a stream of
 * TIDAL, d for a download and f for a file. A capital letter is the song that plays.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class QueueOfAccountTest {
    private val player =
        ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build()

    @After fun release() = player.release()

    private fun id(sign: Char, place: Int) = if (sign == 'f') "local:$place" else "$sign$place"

    private fun fill(queue: String) {
        val songs = queue.lowercase().mapIndexed { place, sign -> id(sign, place) }
        player.setMediaItems(
            songs.map { unresolvedItem(Track(it, it, "Artist")) },
            queue.indexOfFirst(Char::isUpperCase).coerceAtLeast(0),
            0
        )
        player.play()
    }

    /** The queue of the player in the same writing, with "paused" when it does not play on. */
    private fun left(): String {
        val signs = (0 until player.mediaItemCount).map { place ->
            val id = player.getMediaItemAt(place).mediaId
            val sign = if (isFile(id)) 'f' else id.first()
            if (place == player.currentMediaItemIndex) sign.uppercaseChar() else sign
        }
        return signs.joinToString("") + if (player.playWhenReady) "" else " paused"
    }

    private fun isFile(id: String) = id.startsWith("local:")

    // Fixes the kind (table): Queue of the previous TIDAL account still there after a sign-out
    @Test fun onlyWhatPlaysWithoutTheAccountStaysInTheQueue() {
        val cases = mapOf(
            "S" to " paused",
            "sSs" to " paused",
            "F" to "F",
            "D" to "D",
            "Fsss" to "F",
            "sssD" to "D",
            "sFsdsf" to "Fdf",
            "sfSdf" to "fDf paused",
            // Without a song behind the one that left, the player stands at the start.
            "fdS" to "Fd paused",
            "Sfd" to "Fd paused",
            "dDd" to "dDd"
        )
        val found = cases.mapValues { (queue, _) ->
            fill(queue)
            val downloads = queue.lowercase().mapIndexedNotNull { place, sign ->
                id(sign, place).takeIf { sign == 'd' }
            }
            val removed = player.removeSongsOfAccount(downloads.toSet())
            assertEquals(queue, queue.lowercase().count { it == 's' }, removed)
            left()
        }
        assertEquals(cases, found)
    }

    @Test fun anEmptyQueueStaysAsItIs() {
        assertEquals(0, player.removeSongsOfAccount(emptySet()))
        assertEquals(0, player.mediaItemCount)
    }

    @Test fun aLongQueueKeepsTheOrderOfTheSongsThatStay() {
        fill("S" + "sdsf".repeat(500))
        val order = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        val downloads = order.filter { it.startsWith("d") }.toSet()
        val _ = player.removeSongsOfAccount(downloads)
        assertEquals(
            order.filter { isFile(it) || it in downloads },
            (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        )
    }
}
