package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadWorker
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A session that TIDAL does not renew any more takes no song from a long queue. No song can arrive
 * before the next sign-in, so TIDAL is asked once and the queue stays as it is.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class DownloadEndedSessionTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val list get() = app.downloads.list
    private val songs = (1..3_000).map { Track("${3_000_000 + it}", "Song $it", "Ended Artist") }

    /** What the address of the tokens answers, and how often it was asked. */
    private var refusal = ""
    private var renewals = 0

    /** A session that ran out, or none. */
    private var held: Session? = null

    private val store = object : SessionStore {
        override fun read() = held
        override fun write(session: Session) {
            held = session
        }
        override fun clear() {
            held = null
        }
    }

    private fun answer(chain: Interceptor.Chain): Response {
        val renewal = chain.request().url.pathSegments.last() == "token"
        if (renewal) renewals++
        return Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("")
            .code(if (renewal) 400 else 401)
            .body((if (renewal) """{"error":"$refusal"}""" else "{}").toResponseBody()).build()
    }

    // The jobs of this WorkManager wait for a network that never comes, so the test runs them.
    @Before fun startTheWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(app)

    @Before fun connect() {
        val _ = FakeStorage.install(app)
        PhoneNetwork.WIFI.use(app)
        app.downloads.waitScale = 0.0
        app.replaceTidal(
            TidalClient(
                { ClientIdentity("test-client", "test-secret") },
                store,
                OkHttpClient.Builder().addInterceptor(::answer).build()
            )
        )
    }

    @After fun disconnect() = app.replaceTidal(null)

    // Fixes: Every waiting download failing when the TIDAL session has ended
    // Fixes the kind (table): Every waiting download failing when the TIDAL session has ended
    @Test fun everyWayInWhichNobodyIsSignedInLeavesALongQueueAsItIs() {
        val ways = mapOf(
            "invalid_grant" to "problem:SESSION_EXPIRED:401",
            "invalid_request" to "problem:SESSION_EXPIRED:401",
            "invalid_client" to "problem:SIGN_IN_CONFIG_REJECTED:401",
            "no session" to "problem:SIGN_IN_REQUIRED:401"
        )
        for ((way, code) in ways) {
            refusal = way
            renewals = 0
            held = Session("old", "old", 0, "9", "US").takeIf { way != "no session" }
            list.removeWaiting()
            list.removeFailed()
            val _ = list.add(songs.map { Download(it) })
            val result = runBlocking {
                TestListenableWorkerBuilder<DownloadWorker>(app).build().doWork()
            }
            assertEquals("Songs that failed: $way", 0, list.failed())
            assertEquals("Songs that wait: $way", songs.size, list.waiting())
            assertEquals("Renewals: $way", if (held == null) 0 else 1, renewals)
            assertEquals(
                "One song shows the reason: $way",
                listOf(code),
                list.rows(0, songs.size).mapNotNull { it.error }
            )
            // Another try before the sign-in cannot help, so the job does not come back.
            assertEquals(way, ListenableWorker.Result.success(), result)
        }
    }
}
