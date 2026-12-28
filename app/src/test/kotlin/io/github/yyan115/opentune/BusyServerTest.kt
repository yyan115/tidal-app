package io.github.yyan115.opentune

import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.playback.OpenTuneSourceFactory
import io.github.yyan115.opentune.playback.unresolvedItem
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

/** The app with servers that are busy and ask to be left alone for ten seconds. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class BusyServerTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private val sessions = SecureSessionStore(app) { key }

    /** Every request of the app runs [before] and gets the answer of a busy server. */
    private fun connect(before: () -> Unit = {}) {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            before()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("")
                .code(429).header("Retry-After", "10").body("{}".toResponseBody()).build()
        }.build()
        ReflectionHelpers.setField(app, "sessions\$delegate", lazyOf(sessions))
        ReflectionHelpers.setField(app, "http\$delegate", lazyOf(http))
    }

    @Test fun anUploadThatWaitedForTheOneBeforeItKeepsToThePauseThatThisOneGot() {
        val requests = AtomicInteger()
        val arrived = CountDownLatch(1)
        val answered = CountDownLatch(1)
        connect {
            requests.incrementAndGet()
            arrived.countDown()
            answered.await()
        }
        sessions.setScrobbleToken("token")
        app.settings.update { it.copy(scrobble = true, scrobbleServer = "https://a.invalid") }
        app.library.queueScrobble(1, "{}")
        runBlocking {
            launch(Dispatchers.IO) { app.scrobbler.flush() }
            arrived.await()
            // The second upload runs up to the lock that the first one holds.
            launch(start = CoroutineStart.UNDISPATCHED) { app.scrobbler.flush() }
            answered.countDown()
        }
        assertEquals(1, requests.get())
        assertEquals("The listen waits", 1, app.library.pendingScrobbles().size)
    }

    /** The player asks for the next song early and reports its failure when its turn comes. */
    @Test fun theWaitBeginsWithTheAnswerToTheRequestForTheAddressOfASong() {
        connect()
        sessions.write(Session("access", "refresh", Long.MAX_VALUE, "1", "US"))
        val song = unresolvedItem(Track("1", "Song", "Artist"))
        val source = OpenTuneSourceFactory(app).createMediaSource(song)
        val bandwidth = DefaultBandwidthMeter.getSingletonInstance(app)
        source.prepareSource({ _, _ -> }, PlayerId.UNSET, bandwidth)
        val request = ReflectionHelpers.getField<CoroutineScope>(source, "scope")
        runBlocking { request.coroutineContext.job.children.toList().joinAll() }
        ShadowSystemClock.advanceBy(Duration.ofSeconds(4))
        shadowOf(Looper.getMainLooper()).idle()
        val reported = assertThrows(IOException::class.java) {
            source.maybeThrowSourceInfoRefreshError()
        }
        assertEquals(6_000L, app.sources.waits.left(reported))
    }
}
