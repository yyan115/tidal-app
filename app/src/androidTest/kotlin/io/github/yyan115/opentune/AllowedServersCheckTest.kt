package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The check of the servers sees what the app connects to: its client, the player, a default data
 * source of Media3 and the image loader. Each test plants a request to a host that is not on the
 * list (the domain invalid never resolves), takes the offence out of the recorder so that the
 * check of the test does not fail, and asserts that it was seen. A test of another class fails the
 * same way when the app connects to such a host while it runs.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class AllowedServersCheckTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val app get() = context.applicationContext as OpenTuneApp

    private fun offendingHosts() = ConnectionRecorder.current()!!.offences().map { it.host }

    private fun getWithTheClientOfTheApp(url: String) = runCatching {
        app.http.newCall(Request.Builder().url(url).build()).execute().close()
    }

    @Test fun aRequestOfTheClientOfTheAppToAnotherHostIsSeen() {
        getWithTheClientOfTheApp("https://planted-client.invalid/")
        assertEquals(listOf("planted-client.invalid"), offendingHosts())
    }

    @Test fun aReadOfTheDataSourceOfThePlayerFromAnotherHostIsSeen() {
        val source = app.sources.dataSource().createDataSource()
        runCatching { source.open(DataSpec(Uri.parse("https://planted-player.invalid/a.flac"))) }
        source.close()
        assertEquals(listOf("planted-player.invalid"), offendingHosts())
    }

    @Test fun aReadOfTheDefaultDataSourceOfMedia3FromAnotherHostIsSeen() {
        val source = DefaultDataSource.Factory(context).createDataSource()
        runCatching { source.open(DataSpec(Uri.parse("https://planted-media3.invalid/v.m3u8"))) }
        source.close()
        assertEquals(listOf("planted-media3.invalid"), offendingHosts())
    }

    @Test fun aCoverFromAnotherHostIsSeen() {
        val request = ImageRequest.Builder(context).data("https://planted-cover.invalid/c.jpg")
            .build()
        runBlocking { SingletonImageLoader.get(context).execute(request) }
        assertEquals(listOf("planted-cover.invalid"), offendingHosts())
    }

    @Test fun theFakeServerOfATestIsNoOffence() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("ok"))
        server.start()
        try {
            assertTrue(server.hostName, AllowedServers.isTestServer(server.hostName))
            app.http.newCall(Request.Builder().url(server.url("/")).build()).execute().use {
                assertEquals("ok", it.body.string())
            }
            assertEquals(emptyList<String>(), offendingHosts())
        } finally {
            server.shutdown()
        }
    }

    @Test fun theScrobblingServerThatTheListenerTypedIsNoOffenceWhileItIsSet() {
        val before = app.settings.state.value.scrobbleServer
        try {
            app.settings.update { it.copy(scrobbleServer = "https://planted-scrobble.invalid") }
            getWithTheClientOfTheApp("https://planted-scrobble.invalid/1/validate-token")
            assertEquals(emptyList<String>(), offendingHosts())
        } finally {
            app.settings.update { it.copy(scrobbleServer = before) }
        }
    }
}
