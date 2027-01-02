package io.github.yyan115.opentune

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The covers of the song that plays and of the next song are in memory before the player draws
 * them. A song that changes while the phone is locked then shows its cover at once when the screen
 * comes back.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlayerCoverPreloadTest {
    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    private fun song(number: Int, colour: Int, saved: Boolean = true): Track {
        val audio = File(app.filesDir, "preload-$number.flac")
        InstrumentationRegistry.getInstrumentation().context.assets.open(
            "night-walk.flac"
        ).use { input -> audio.outputStream().use(input::copyTo) }
        val cover = File(app.filesDir, "preload-cover-$number.png")
        cover.outputStream().use {
            Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
                eraseColor(colour)
            }.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        return Track(
            "local:preload-$number",
            "Preload $number",
            "Preload test",
            localUri = Uri.fromFile(audio).toString(),
            artwork = Uri.fromFile(cover).toString(),
            durationMs = 30_000
        ).also { if (saved) app.library.save(it) }
    }

    private fun inMemory(address: String?) = address != null &&
        SingletonImageLoader.get(app).memoryCache?.get(MemoryCache.Key(address)) != null

    // Fixes: Cover and audio format missing in the player after unlocking the phone
    @Test fun theCoverOfTheNextSongIsInMemoryBeforeThePlayerShowsIt() {
        // Neither song is in the library, so no list shows a cover of theirs, and the second one
        // reaches memory only if the app loads it ahead.
        val first = song(1, Color.RED, saved = false)
        val second = song(2, Color.BLUE, saved = false)
        compose.runOnIdle { SingletonImageLoader.get(app).memoryCache?.clear() }
        compose.awaitThePlayer(model)
        compose.runOnIdle {
            model.settings { it.copy(welcomeDone = true, offline = true, setupPending = false) }
            model.play(listOf(first, second), 0, "", shuffle = false)
        }
        compose.waitUntil(20_000) { model.state.value.playback.playing }
        compose.waitUntil(10_000) { inMemory(second.artwork) }
    }

    private fun coverBytes() = ByteArrayOutputStream().also {
        val picture = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        assertTrue(picture.compress(Bitmap.CompressFormat.PNG, 100, it))
    }.toByteArray()

    // Fixes: Covers requested from TIDAL in offline mode
    @Test fun noCoverIsAskedForInOfflineMode() {
        val asked = CopyOnWriteArrayList<String>()
        val server = promptServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request.path.orEmpty()
                return MockResponse().setBody(Buffer().write(coverBytes()))
            }
        }
        server.start()
        // The covers of downloads keep their address on the server.
        fun download(number: Int, name: String) =
            song(number, Color.RED).copy(artwork = server.url("/$name.png").toString())
                .also(app.library::save)
        try {
            val first = listOf(download(1, "a"), download(2, "b"))
            play(first, offline = true)
            // Online, the app is right to ask for the cover of a song that it holds. So the first
            // two songs leave the player, the history and the library before it goes online, and a
            // request for one of their covers can then only come from offline mode.
            takeOut(first)
            play(listOf(download(3, "c"), download(4, "d")), offline = false)
            // The covers of the first two songs would have been asked for before these.
            compose.waitUntil(20_000) { asked.containsAll(listOf("/c.png", "/d.png")) }
            assertEquals("Asked for in offline mode", emptySet<String>(), asked.toSet() - ONLINE)
        } finally {
            server.shutdown()
        }
    }

    /** Plays [songs] and waits until the first one of them plays. */
    private fun play(songs: List<Track>, offline: Boolean) {
        compose.awaitThePlayer(model)
        compose.runOnIdle {
            model.settings {
                it.copy(welcomeDone = true, offline = offline, setupPending = false)
            }
            model.play(songs, 0, "", shuffle = false)
        }
        compose.waitUntil("The first song of ${songs.map(Track::id)} plays", 20_000) {
            val playback = model.state.value.playback
            playback.playing && playback.track?.artwork == songs.first().artwork
        }
    }

    private fun takeOut(songs: List<Track>) {
        val ids = songs.map(Track::id).toSet()
        compose.runOnIdle { model.stopPlayback() }
        compose.waitUntil("The player is empty", 20_000) {
            model.state.value.playback.queue.isEmpty()
        }
        app.library.clearHistory()
        ids.forEach(app.library::removeLocal)
        compose.waitUntil("The screens no longer hold the songs", 20_000) {
            val state = model.state.value
            (state.local + state.recent + listOfNotNull(state.playback.track))
                .none { it.id in ids }
        }
        compose.waitForIdle()
    }

    private companion object {
        val ONLINE = setOf("/c.png", "/d.png")
    }
}
