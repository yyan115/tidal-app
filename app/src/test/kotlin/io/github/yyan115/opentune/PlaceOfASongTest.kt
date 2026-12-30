package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.placeOf
import io.github.yyan115.opentune.playback.unresolvedItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Where a song stands that the screen showed at one place, once the queue has a new order. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class PlaceOfASongTest {
    private fun item(id: String, manual: Boolean = false) =
        unresolvedItem(Track(id, "Song", "Artist"), manual)

    @Test fun ofTheCopiesOfASongTheSeenOneIsFound() {
        val player = ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build()
        // The second copy of "a" is the song that plays.
        player.setMediaItems(listOf("a", "x", "a", "y", "a").map { item(it) }, 2, 0)
        val song = item("a")

        assertEquals("the one that plays", 2, player.placeOf(song, 4, playing = true))
        assertEquals("the nearest other one", 4, player.placeOf(song, 3, playing = false))
        assertEquals("not the one that plays", 0, player.placeOf(song, 2, playing = false))
        assertEquals("a song with one copy", 3, player.placeOf(item("y"), 0, playing = false))
        assertNull("a song that has left", player.placeOf(item("z"), 1, playing = false))
        assertNull("the same id added by hand", player.placeOf(item("a", true), 0, false))

        player.setMediaItems(listOf("x", "a").map { item(it) }, 1, 0)
        assertEquals("the only copy plays by now", 1, player.placeOf(song, 0, playing = false))
        player.release()
    }
}
