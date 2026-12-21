package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Done
import io.github.yyan115.opentune.core.Expect
import io.github.yyan115.opentune.core.FaultRow
import io.github.yyan115.opentune.core.NetworkFault
import io.github.yyan115.opentune.core.NetworkFaults
import io.github.yyan115.opentune.core.Outcome
import io.github.yyan115.opentune.core.Track
import kotlin.random.Random
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The cover that goes into the tags of a downloaded FLAC file, under every fault of the network. A
 * cover that cannot be fetched leaves the file without one, and a cover that arrived in part is
 * never put into a file.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class CoverFaultsTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val picture = Random(3).nextBytes(40_000)
    private val track = Track(
        "2500401",
        "Cover Song",
        "Cover Artist",
        artwork = "https://resources.tidal.com/images/a/b/640x640.jpg"
    )

    private val cover = FaultRow(
        "GET /images/a/b/640x640.jpg",
        "GET /images/a/b/640x640.jpg",
        { MockResponse().setHeader("Content-Type", "image/jpeg").setBody(Buffer().write(picture)) },
        base = { Expect.Anything }
    ) { wire ->
        // The address of the cover is that of TIDAL, and every request of the exporter goes to the
        // server of the case instead.
        val server = wire.server.url("/").toHttpUrl()
        val client = wire.http.newBuilder().addInterceptor(
            Interceptor { chain ->
                val url = chain.request().url.newBuilder().scheme("http").host(server.host)
                    .port(server.port).build()
                chain.proceed(chain.request().newBuilder().url(url).build())
            }
        ).build()
        val field = OpenTuneApp::class.java.getDeclaredField("http\$delegate")
        field.isAccessible = true
        field.set(app, lazyOf(client))
        val outcome = NetworkFaults.attempt { app.exporter.cover(track)?.data?.size ?: "none" }
        Done(outcome, left(outcome, wire.fault))
    }

    private fun left(outcome: Outcome, fault: NetworkFault?): String? {
        val value = (outcome as? Outcome.Returned)?.value
        return when {
            value == null -> "the call failed: ${(outcome as Outcome.Failed).error}"

            fault == null || fault == NetworkFault.SLOW_BODY ->
                "the cover came whole".takeIf { value != "${picture.size}" }

            value != "none" -> "a cover of $value bytes came although the answer was damaged"

            else -> null
        }
    }

    @Test fun aCoverIsWholeOrNotThere() {
        for (fault in NetworkFault.entries) {
            val problems = NetworkFaults.problems(listOf(cover), fault)
            assertEquals(fault.toString(), emptyList<String>(), problems)
        }
    }
}
