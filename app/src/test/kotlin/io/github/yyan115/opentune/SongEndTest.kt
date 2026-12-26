package io.github.yyan115.opentune

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.test.utils.FakeMediaSource
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The end of a song that is followed by one that is late or that cannot be played. The output is
 * full when the player hands over the last buffer, so the end waits until the output has room, and
 * nothing of the next song comes to push it on.
 */
@UnstableApi
class SongEndTest : PlayerBase() {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun source(file: File): MediaSource =
        ProgressiveMediaSource.Factory(DefaultDataSource.Factory(context))
            .createMediaSource(MediaItem.fromUri(Uri.fromFile(file)))

    /** The songs that can follow, with whether the player stops at them with an error. */
    private fun followers(): Map<String, Pair<MediaSource, Boolean>> = mapOf(
        "gone" to (source(File("gone.wav")) to true),
        "damaged" to (source(h.songs.file(h.songs.damaged.id)) to true),
        "late" to (FakeMediaSource(null) to false)
    )

    // Fixes: Playback stopping before a song that is late or cannot be played
    // Fixes the kind (table): Playback stopping before a song that is late or cannot be played
    @Test fun aSongIsHeardToItsEndWhateverFollows() {
        val seen = mutableListOf<String>()
        val expected = mutableListOf<String>()
        for (number in listOf(0, 1)) {
            for (name in followers().keys) {
                h.kill()
                h.build()
                val (follows, fails) = followers().getValue(name)
                val song = h.songs.file(song(number).id)
                h.player.setMediaSources(listOf(source(song), follows))
                h.player.prepare()
                // The song loads on a thread of its own. One that is late loads for ever.
                val late = System.nanoTime() + 60_000_000_000
                while (h.player.bufferedPosition < SONG_MS) {
                    check(System.nanoTime() < late) { "The song does not load: ${h.errors}" }
                    h.tick(1)
                    Thread.sleep(1)
                }
                h.player.play()
                // The player has one second more for the change, and the file that fails is read on
                // a thread of its own.
                repeat(50) { h.tick() }
                val end = System.nanoTime() + 5_000_000_000
                while (fails && h.errors.isEmpty() && System.nanoTime() < end) h.tick(1)
                val heard = h.integer.takenBytes + h.float.takenBytes
                val state = if (fails) Player.STATE_IDLE else Player.STATE_BUFFERING
                val what = "song ${h.songs.depths[song(number).id]}-bit, then $name:"
                expected += "$what ${song.length() - 44} bytes, at song 1 in state $state"
                seen += "$what $heard bytes, at song ${h.player.currentMediaItemIndex} in state " +
                    h.player.playbackState
            }
        }
        assertEquals(expected.joinToString("\n"), seen.joinToString("\n"))
    }

    private companion object {
        const val SONG_MS = Songs.SECONDS_OF_A_SONG * 1_000L
    }
}
