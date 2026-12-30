package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.playback.unresolvedItem
import io.github.yyan115.opentune.ui.MainViewModel
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.KeyGenerator
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

/**
 * ListenBrainz gets a song only when it counts as played, which the settings and the README say.
 * A song that only starts, is skipped or waits paused in the queue stays on the phone.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class ScrobbledPlaysTest {
    @get:Rule val codecs: ShadowMediaCodecConfig =
        ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private val sound by lazy {
        Uri.fromFile(Songs(app.filesDir, count = 1, seconds = 120).file("song-0")).toString()
    }

    /** What arrived at the server, each as its kind and the title of each of its songs. */
    private val sent = CopyOnWriteArrayList<String>()
    private lateinit var service: ServiceController<PlaybackService>
    private lateinit var model: MainViewModel
    private val models = ViewModelStore()

    @Before fun aListenerWhoScrobbles() {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val buffer = Buffer()
            chain.request().body?.writeTo(buffer)
            val body = JSONObject(buffer.readUtf8())
            val listens = body.getJSONArray("payload")
            repeat(listens.length()) {
                val song = listens.getJSONObject(it).getJSONObject("track_metadata")
                sent += "${body.getString("listen_type")} ${song.getString("track_name")}"
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body("""{"status":"ok"}""".toResponseBody(null)).build()
        }.build()
        ReflectionHelpers.setField(app, "http\$delegate", lazyOf(http))
        ReflectionHelpers.setField(
            app,
            "sessions\$delegate",
            lazyOf(
                SecureSessionStore(app) {
                    key
                }
            )
        )
        app.sessions.setScrobbleToken("token")
        app.settings.update { it.copy(scrobble = true) }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            service.get().onBind(Intent(MediaLibraryService.SERVICE_INTERFACE))
        )
        model = MainViewModel(app)
        models.put("model", model)
        until("the screen knows the player") { model.state.value.playback.known }
    }

    @After fun close() {
        model.stopPlayback()
        until("an empty queue") { held.mediaItemCount == 0 }
        models.clear()
        service.destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private val held get() = checkNotNull(PlaybackService.openSession).player

    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 30_000_000_000L
        while (!done()) {
            assertTrue("Waited for: $what", System.nanoTime() < end)
            // The player waits for the clock at times, so it goes on a little with each look.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
            Thread.sleep(1)
        }
    }

    private fun songs(vararg names: String) = names.map {
        Track("local:$it", it, "Artist", "Album", localUri = sound)
    }

    private fun plays(name: String) = until("$name plays") {
        held.isPlaying && held.currentMediaItem?.mediaId == "local:$name"
    }

    /** The current song plays long enough to count, and the listener goes to the next one. */
    private fun playsToTheCountAndGoesOn(next: String) {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(40))
        model.next()
        plays(next)
    }

    // Fixes: Songs sent to ListenBrainz when they start, before they count as played
    @Test fun aSkippedSongIsNeverSent() {
        model.play(songs("skipped", "heard", "last"), 0)
        plays("skipped")
        model.next()
        plays("heard")
        playsToTheCountAndGoesOn("last")
        until("the finished song arrived") { "single heard" in sent }
        assertEquals(listOf("single heard"), sent.toList())
    }

    // Fixes the kind (table): Songs sent to ListenBrainz when they start, before they count as played
    @Test fun nothingLeavesThePhoneForASongThatDoesNotCount() {
        // What the listener does with songs that are not played long enough.
        val actions = mapOf<String, () -> Unit>(
            "a queue that waits paused" to {
                held.setMediaItems(songs("a", "b").map { unresolvedItem(it) })
                until("the queue") { held.mediaItemCount == 2 }
            },
            "a song that starts" to {
                model.play(songs("c", "d"), 0)
                plays("c")
            },
            "a song that pauses and goes on" to {
                model.play(songs("e", "f"), 0)
                plays("e")
                model.togglePlay()
                until("paused") { !held.playWhenReady }
                model.togglePlay()
                plays("e")
            },
            "a skip to the next song and back" to {
                model.play(songs("g", "h"), 0)
                plays("g")
                model.next()
                plays("h")
                held.seekTo(0, 0)
                plays("g")
            }
        )
        for (action in actions.values) action()
        // One song that counts, so that the server has been reached after all of them.
        model.play(songs("counted", "after"), 0)
        plays("counted")
        playsToTheCountAndGoesOn("after")
        until("the finished song arrived") { "single counted" in sent }
        assertEquals(listOf("single counted"), sent.toList())
    }
}
