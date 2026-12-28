package io.github.yyan115.opentune

import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.lifecycle.Lifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.promptServer
import io.github.yyan115.opentune.ui.MusicVideo
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.VideoState
import io.github.yyan115.opentune.ui.VideoStateKey
import io.github.yyan115.opentune.ui.enterVideoPip
import java.nio.ByteBuffer
import java.security.KeyStore
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.rules.ExternalResource
import org.robolectric.Shadows.shadowOf

/** The rule of a test that draws its screens in an activity of its own. */
typealias ScreenRule =
    AndroidComposeTestRule<ActivityScenarioRule<ComponentActivity>, ComponentActivity>

/**
 * A music video in a test without a phone. The page and the player are the ones of the app. TIDAL
 * and the server of the video are made up, and the video is a file with sound alone. The rule
 * stands inside the rule of the screen.
 */
@UnstableApi
class VideoStage(private val screen: ScreenRule) : ExternalResource() {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val tidal = promptServer()
    private val files = promptServer()
    private val certificate = TestCertificate(listOf("localhost"))
    private val sockets = HttpsURLConnection.getDefaultSSLSocketFactory()

    /** The length of the video. */
    var seconds = 60

    /** The answer of TIDAL waits until this is open, so that a test decides the moment. */
    @Volatile var gate = CountDownLatch(0)

    /** The status with which TIDAL refuses to name the address, or null for a good answer. */
    @Volatile var refusal: Int? = null

    /** The status with which the server refuses the file of the video, or null for the file. */
    @Volatile var fileRefusal: Int? = null

    /** Whether the connection breaks in the middle of the next file. */
    @Volatile var breaks = false

    /** The requests for a file wait until this is open. */
    @Volatile var fileGate = CountDownLatch(0)

    /** The requests for the address of a video. */
    val asked = CopyOnWriteArrayList<String>()

    /** The requests for the file of a video. */
    val filesAsked get() = files.requestCount

    private val outputs = CopyOnWriteArrayList<TimedOutput>()

    /** The number of players that hold an output for their sound. One that has ended holds none. */
    val sounds get() = outputs.count { it.open }

    private val video = mutableStateOf<Release?>(null)
    private val offline = mutableStateOf(false)

    override fun before() {
        tidal.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request.requestUrl!!.encodedPath
                check(gate.await(1, TimeUnit.MINUTES)) { "The gate stays closed" }
                refusal?.let { return MockResponse().setResponseCode(it) }
                val address = files.url("/video.wav").toString()
                val manifest = Base64.getEncoder()
                    .encodeToString("""{"urls":["$address"]}""".toByteArray())
                return MockResponse()
                    .setBody("""{"assetPresentation":"FULL","manifest":"$manifest"}""")
            }
        }
        tidal.start()
        files.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val cut = breaks
                breaks = false
                if (!cut) check(fileGate.await(1, TimeUnit.MINUTES)) { "The gate stays closed" }
                fileRefusal?.let { if (!cut) return MockResponse().setResponseCode(it) }
                val file = Buffer().write(sound)
                if (!cut) return MockResponse().setBody(file)
                // Java takes the early end of a file with a known length for its end, and Android
                // does not. The early end of a file in chunks is a failure for both.
                return MockResponse().setChunkedBody(file, 8_192)
                    .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
            }
        }
        files.useHttps(certificate.serverSockets(), false)
        files.start()
        val known = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("video", certificate.certificate)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(known) }
        val secure = SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
        HttpsURLConnection.setDefaultSSLSocketFactory(secure.socketFactory)
        app.replaceTidal(
            TidalClient(
                { ClientIdentity("test-client", "test-secret") },
                object : SessionStore {
                    override fun read() = Session("a", "r", Long.MAX_VALUE, "9", "IN")
                    override fun write(session: Session) = Unit
                    override fun clear() = Unit
                },
                app.http,
                apiBase = tidal.url("/v1/").toString(),
                authBase = tidal.url("/oauth/").toString(),
                apiBaseV2 = tidal.url("/v2/").toString()
            )
        )
        app.audioOutputs = { TimedOutput(it).also(outputs::add) }
        draw()
    }

    private fun draw() {
        val _ = screen.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                OpenTuneTheme("dark") {
                    MusicVideo(video.value, offline.value) { video.value = null }
                }
            }
        }
    }

    /**
     * Lets Android build the screen again, as after a change to dark mode. [meanwhile] happens when
     * the old screen is gone and the new one is not drawn yet.
     */
    fun rebuild(meanwhile: () -> Unit = {}) {
        val _ = screen.activityRule.scenario.recreate()
        meanwhile()
        draw()
        screen.waitForIdle()
    }

    /** Whether the screen of the phone is on. Nothing is drawn while it is off. */
    private var visible = true

    /** The screen of the phone turns off, or on again. */
    fun turn(on: Boolean) {
        visible = on
        val _ = screen.activityRule.scenario
            .moveToState(if (on) Lifecycle.State.RESUMED else Lifecycle.State.CREATED)
    }

    /**
     * The app becomes a small window. Android 17 sometimes [stops] the activity on the way, and
     * tells about the window between that stop and the next start. The window stays small until the
     * screen is built again.
     */
    fun shrink(stops: Boolean) {
        val _ = screen.activityRule.scenario.onActivity { it.enterVideoPip() }
        if (stops) turn(on = false)
        val _ = screen.activityRule.scenario.onActivity {
            it.onPictureInPictureModeChanged(true, it.resources.configuration)
        }
        if (stops) turn(on = true)
    }

    /** The activity ends for good, and nothing can be drawn after it. */
    fun end() {
        visible = false
        val _ = screen.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
    }

    private val sound get() = SongFiles.wav(16, RATE, RATE * seconds) { it % 1_000 }

    override fun after() {
        gate.countDown()
        fileGate.countDown()
        screen.runOnIdle { video.value = null }
        screen.waitForIdle()
        app.replaceTidal(null)
        app.audioOutputs = { it }
        HttpsURLConnection.setDefaultSSLSocketFactory(sockets)
        tidal.shutdown()
        files.shutdown()
    }

    private var opened = 0

    /** Opens a video that no test has opened before, so that nothing of an earlier one is left. */
    fun open(offline: Boolean = false) = screen.runOnIdle {
        opened++
        this.offline.value = offline
        video.value = Release("$opened", "Video $opened", "Artist", type = ReleaseType.VIDEO)
    }

    fun close() = screen.runOnIdle { video.value = null }

    private fun overlay(): SemanticsNode? =
        screen.onAllNodes(hasTestTag("video-player")).fetchSemanticsNodes().singleOrNull()

    /** What the page says about the video, or null while no video is open. */
    val state: VideoState? get() = overlay()?.config?.get(VideoStateKey)

    /** Whether Android is asked to keep the screen on. */
    fun keepsTheScreenOn(): Boolean {
        fun asks(view: View): Boolean = view.keepScreenOn ||
            (view is ViewGroup && (0 until view.childCount).any { asks(view.getChildAt(it)) })
        return screen.runOnIdle { asks(screen.activity.window.decorView) }
    }

    /** Lets the time of the player and of the screen go on until [condition] holds. */
    fun until(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!condition()) {
            if (System.nanoTime() > end) {
                val log = app.debugLog.entries().takeLast(5).map { it.text.take(200) }
                val seen = if (visible) state else null
                throw AssertionError("Waited for: $what, $seen, ${files.requestCount} files, $log")
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            // The work of the page goes on while the phone is dark, and only its drawing stops.
            screen.mainClock.advanceTimeBy(20)
            if (visible) screen.waitForIdle()
            Thread.sleep(1)
        }
    }

    /** Lets the time of the player and of the screen go on for a while. */
    fun pass(milliseconds: Long) {
        val end = SystemClock.elapsedRealtime() + milliseconds
        until("the time") { SystemClock.elapsedRealtime() >= end }
    }

    fun untilItPlays() = until("the video plays") { state?.playing == true }

    /**
     * Plays as fast as the clock of the test goes, and takes half a second of sound ahead. The
     * output of a computer without a sound device plays everything at once.
     */
    private class TimedOutput(output: AudioOutput) : ForwardingAudioOutput(output) {
        private var writtenUs = 0L
        private var playedUs = 0L
        private var since: Long? = null

        @Volatile var open = true
            private set

        override fun release() {
            super.release()
            open = false
        }

        private fun now() = SystemClock.elapsedRealtime()

        @Synchronized override fun getPositionUs(): Long {
            val running = since?.let { (now() - it) * 1_000 } ?: 0
            return minOf(playedUs + running, writtenUs)
        }

        @Synchronized override fun play() {
            since = since ?: now()
        }

        @Synchronized override fun pause() {
            playedUs = positionUs
            since = null
        }

        @Synchronized override fun flush() {
            writtenUs = 0
            playedUs = 0
            since = since?.let { now() }
        }

        @Synchronized override fun write(
            buffer: ByteBuffer,
            encodedAccessUnitCount: Int,
            presentationTimeUs: Long
        ): Boolean {
            if (writtenUs - positionUs > 500_000) return false
            writtenUs += buffer.remaining() * 1_000_000L / (RATE * BYTES_OF_A_FRAME)
            buffer.position(buffer.limit())
            return true
        }

        override fun stop() = Unit
    }

    private companion object {
        const val RATE = 8_000
        const val BYTES_OF_A_FRAME = 4
    }
}
