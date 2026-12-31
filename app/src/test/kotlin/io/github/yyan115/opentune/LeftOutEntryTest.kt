package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.promptServer
import io.github.yyan115.opentune.data.Fault
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** An entry of TIDAL that the app leaves out is written to the debug log. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class LeftOutEntryTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val server = promptServer()

    @After fun stop() {
        app.replaceTidal(null)
        server.shutdown()
    }

    @Test fun aSongWithoutANumberIsWrittenToTheLog() {
        server.enqueue(MockResponse().setBody("""{"items":[{"title":"No number"}]}"""))
        server.start()
        val sessions = object : SessionStore {
            override fun read() =
                Session("access", "refresh", System.currentTimeMillis() + 3_600_000, "1", "US")

            override fun write(session: Session) = Unit

            override fun clear() = Unit
        }
        app.replaceTidal(
            TidalClient(
                { ClientIdentity("test-client", "test-secret") },
                sessions,
                apiBase = server.url("/v1/").toString()
            )
        )
        val at = System.currentTimeMillis()
        assertEquals(0, onTheSide("the mix") { app.tidal.mixTracks("1") }.size)
        runUntil("the line in the log") {
            app.debugLog.entries().any {
                it.at >= at && it.text == "${Fault.LIST_ENTRY_LEFT_OUT.text}: song"
            }
        }
    }
}
