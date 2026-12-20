package io.github.yyan115.opentune

import android.content.ComponentName
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackService
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A car app such as Android Auto is another app that browses the library through the media browser of Android and asks the player to play, by a
 * track that was picked or by a spoken name. A service of the test package does the same here.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class CarControlTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val app get() = context.applicationContext as OpenTuneApp
    private val car = CompanionApp()
    private lateinit var player: MediaController

    @Before fun connect() {
        for ((id, title) in listOf(
            "local:car-picked" to "Picked In The Car",
            "local:car-spoken" to "Spoken In The Car"
        )) {
            val file = File(app.filesDir, "$id.flac".replace(':', '-'))
            instrumentation.context.assets.open("night-walk.flac").use { input ->
                file.outputStream().use(input::copyTo)
            }
            val track =
                Track(
                    id,
                    title,
                    "Car test",
                    localUri = Uri.fromFile(file).toString(),
                    durationMs = 30_000
                )
            app.library.save(track)
            app.library.played(track)
        }
        val future = MediaController.Builder(
            context,
            SessionToken(context, ComponentName(context, PlaybackService::class.java))
        ).buildAsync()
        player = future.get(20, java.util.concurrent.TimeUnit.SECONDS)
        car.connect()
    }

    @After fun disconnect() {
        instrumentation.runOnMainSync {
            player.stop()
            player.clearMediaItems()
            player.release()
        }
        car.disallow()
    }

    private fun await(what: String, met: () -> Boolean) {
        val end = System.currentTimeMillis() + 25_000
        while (!met()) {
            assertTrue(what, System.currentTimeMillis() < end)
            Thread.sleep(200)
        }
    }

    private fun playing(id: String): Boolean {
        var result = false
        instrumentation.runOnMainSync {
            result =
                player.isPlaying && player.currentMediaItem?.mediaId == id
        }
        return result
    }

    @Test fun aTrackPickedInTheCarPlays() {
        assertEquals(
            "Recently played;Tracks;Albums;Playlists;On device;played",
            car.send("car-pick", "Picked In The Car")
        )
        await("the picked track plays") { playing("local:car-picked") }
    }

    // Fixes: Android Auto playing only the selected song of a playlist or Tracks
    @Test fun aSongPickedInACarListPlaysWithTheRestOfTheList() {
        val list = app.library.recent().take(300).map { it.id }
        assertTrue(
            "The list holds both songs of the test: $list",
            "local:car-picked" in list && "local:car-spoken" in list
        )
        assertEquals(
            "Recently played;Tracks;Albums;Playlists;On device;played",
            car.send("car-pick", "Picked In The Car")
        )
        await("the picked track plays") { playing("local:car-picked") }
        var queue = emptyList<String>()
        var index = -1
        instrumentation.runOnMainSync {
            queue =
                (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
            index =
                player.currentMediaItemIndex
        }
        assertEquals("The queue is the list the song was picked from, in its order", list, queue)
        assertEquals("The picked song plays first", list.indexOf("local:car-picked"), index)
    }

    @Test fun aTrackAskedForByNamePlays() {
        assertEquals("asked", car.send("car-say", "Spoken In The Car"))
        await("the spoken track plays") { playing("local:car-spoken") }
    }
}
