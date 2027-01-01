package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.session.MediaLibraryService
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.playback.unresolvedItem
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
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
 * ListenBrainz gets a song as a listen only when it counts as played, and as the one playing now
 * only once it is heard. A song that is left before its first sound or waits paused in the queue
 * stays on the phone.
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
        app.audioOutputs = { HeardOutput(it) }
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
        app.audioOutputs = { it }
    }

    private val listens get() = sent.filterNot { it.startsWith(NOW) }

    /** Waits until the songs that were named as playing now are [songs], in this order. */
    private fun named(vararg songs: String) {
        fun names() = sent.filter { it.startsWith(NOW) }.map { it.removePrefix(NOW) }
        until("${songs.toList()} are playing now", { "Sent: $sent" }) { names() == songs.toList() }
    }

    private val held get() = checkNotNull(PlaybackService.openSession).player

    private fun until(what: String, seen: () -> String = { "" }, done: () -> Boolean) {
        val end = System.nanoTime() + 30_000_000_000L
        while (!done()) {
            assertTrue("Waited for: $what. ${seen()}", System.nanoTime() < end)
            // The player waits for the clock at times, so it goes on a little with each look.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
            Thread.sleep(1)
        }
    }

    private fun songs(vararg names: String, file: String = sound) = names.map {
        Track("local:$it", it, "Artist", "Album", localUri = file)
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

    // Fixes: Skipped songs and a paused queue shown as playing now on ListenBrainz
    @Test fun aSongIsPlayingNowOnlyOnceItIsHeard() {
        // A queue that came back waits paused, and its first song is left before it made a sound.
        held.setMediaItems(songs("skipped", "heard", "last").map { unresolvedItem(it) })
        held.prepare()
        until("the queue waits") { held.playbackState == Player.STATE_READY }
        held.seekToNextMediaItem()
        held.play()
        plays("heard")
        named("heard")
        playsToTheCountAndGoesOn("last")
        named("heard", "last")
        until("the finished song arrived") { "single heard" in sent }
        assertEquals(listOf("single heard"), listens)
    }

    // Fixes the kind (table): Skipped songs and a paused queue shown as playing now on ListenBrainz
    @Test fun eachSongThatIsHeardIsNamedOnceAndCountsOnlyWhenPlayed() {
        val short = Uri.fromFile(
            Songs(File(app.filesDir, "short").apply { mkdirs() }, 1, 2).file("song-0")
        ).toString()
        // What the listener does, each with the songs that are named as playing now afterwards.
        val actions = listOf<Pair<() -> Unit, List<String>>>(
            {
                held.setMediaItems(songs("a", "b").map { unresolvedItem(it) })
                until("the queue") { held.mediaItemCount == 2 }
            } to emptyList(),
            {
                model.play(songs("c", "d"), 0)
                plays("c")
            } to listOf("c"),
            {
                model.togglePlay()
                until("paused") { !held.playWhenReady }
                model.togglePlay()
                plays("c")
            } to emptyList(),
            {
                model.next()
                plays("d")
            } to listOf("d"),
            {
                held.seekTo(0, 0)
                plays("c")
            } to listOf("c"),
            {
                // The second song follows the first one without a step of the listener.
                model.play(songs("e", "f", file = short), 0)
                plays("f")
            } to listOf("e", "f")
        )
        val expected = mutableListOf<String>()
        for ((action, named) in actions) {
            action()
            expected += named
            named(*expected.toTypedArray())
        }
        // None of them was played long enough to count, and one song after them is.
        model.play(songs("counted", "after"), 0)
        plays("counted")
        expected += "counted"
        named(*expected.toTypedArray())
        playsToTheCountAndGoesOn("after")
        until("the finished song arrived") { "single counted" in sent }
        assertEquals(listOf("single counted"), listens)
        expected += "after"
        named(*expected.toTypedArray())
    }

    /**
     * A [TimedOutput] that says that it plays once its position moves, as the output of a phone
     * does after each start and each step to another place.
     */
    private class HeardOutput(output: AudioOutput) : TimedOutput(output) {
        private val listeners = CopyOnWriteArrayList<AudioOutput.Listener>()

        @Volatile private var advancing = false

        override fun addListener(listener: AudioOutput.Listener) {
            listeners += listener
            super.addListener(listener)
        }

        override fun getPositionUs(): Long = super.getPositionUs().also { position ->
            if (position > 0 && !advancing) {
                advancing = true
                listeners.forEach { it.onPositionAdvancing(System.currentTimeMillis()) }
            }
        }

        override fun flush() {
            advancing = false
            super.flush()
        }

        override fun pause() {
            super.pause()
            advancing = false
        }
    }

    private companion object {
        const val NOW = "playing_now "
    }
}
