package io.github.yyan115.opentune

import android.content.ComponentName
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackService
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Shuffle goes off while a song plays that stood late in the album. The order of the album comes
 * back around it.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class ShuffleOffTest {
    @get:Rule(order = -3)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -2)
    val emptyPlayer = EmptyPlayer()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private lateinit var player: MediaController

    @Before fun connect() {
        player = MediaController.Builder(
            app,
            SessionToken(app, ComponentName(app, PlaybackService::class.java))
        ).buildAsync().get(20, TimeUnit.SECONDS)
    }

    @After fun release() {
        instrumentation.runOnMainSync {
            player.shuffleModeEnabled = false
            player.clearMediaItems()
            player.release()
        }
    }

    private fun <T> main(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        instrumentation.waitForIdleSync()
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun songs() = main { List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId } }

    private fun await(what: String, ready: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!ready()) {
            check(System.currentTimeMillis() < end) { "No sign of $what after 10 s" }
            Thread.sleep(20)
        }
    }

    // Fixes: Crash when shuffle is turned off during a song from the end of an album or playlist
    @Test fun theOrderComesBackAroundEverySongOfTheAlbum() {
        val album = List(8) { "album-$it" }
        for (song in album.drop(1)) {
            main {
                player.shuffleModeEnabled = false
                player.setMediaItems(
                    album.map { app.sources.unresolved(Track(it, "Song $it", "Artist")) }
                )
            }
            await("the album") { songs() == album }
            // The service shuffles the songs after it has the setting, and the new order comes back
            // a moment later. A shuffle that changes nothing is tried again.
            while (songs() == album) {
                main { player.shuffleModeEnabled = false }
                main { player.shuffleModeEnabled = true }
                val end = System.currentTimeMillis() + 2_000
                while (songs() == album && System.currentTimeMillis() < end) Thread.sleep(20)
            }
            // The listener is at the second song of the shuffled queue, whichever song of the album
            // that is.
            main { player.moveMediaItem(songsNow().indexOf(song), 1) }
            await("$song in the second place") { songs()[1] == song }
            main { player.seekToDefaultPosition(1) }
            await(song) { main { player.currentMediaItem?.mediaId } == song }
            main { player.shuffleModeEnabled = false }
            await("the order of the album with $song in its place") {
                songs() == album && main { player.currentMediaItem?.mediaId } == song
            }
            assertEquals(album.indexOf(song), main { player.currentMediaItemIndex })
        }
    }

    private fun songsNow() = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId }
}
