package io.github.yyan115.opentune

import java.net.ProxySelector
import java.net.URL
import java.net.UnknownHostException
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The list of allowed servers, and the recorder that the device tests check against it. */
class AllowedServersTest {
    private var before: ProxySelector? = null

    @Before fun rememberTheSelector() {
        before = ProxySelector.getDefault()
    }

    @After fun putTheSelectorBack() {
        ProxySelector.setDefault(before)
    }

    /** A recorder that sees a request of a client that has no network, one for each of [urls]. */
    private fun requested(vararg urls: String, listener: String? = null): ConnectionRecorder {
        val recorder = ConnectionRecorder(before) { listener }
        ProxySelector.setDefault(recorder)
        val client = OkHttpClient.Builder().dns { throw UnknownHostException(it) }.build()
        urls.forEach {
            runCatching { client.newCall(Request.Builder().url(it).build()).execute().close() }
        }
        return recorder
    }

    @Test fun aPatternStandsForTheNamesBelowItsDomainAndNotForTheDomain() {
        assertTrue(AllowedServers.matches("*.tidal.com", "sp-pr-fa.audio.tidal.com"))
        assertTrue(AllowedServers.matches("*.tidal.com", "RESOURCES.tidal.com."))
        assertFalse(AllowedServers.matches("*.tidal.com", "tidal.com"))
        assertFalse(AllowedServers.matches("*.tidal.com", "evil-tidal.com"))
        assertFalse(AllowedServers.matches("*.tidal.com", "tidal.com.evil.net"))
        assertTrue(AllowedServers.matches("api.github.com", "API.GitHub.com"))
        assertFalse(AllowedServers.matches("api.github.com", "github.com"))
    }

    @Test fun theAppMayConnectToTidalTheScrobblingServerAndGitHubOnly() {
        listOf(
            "api.tidal.com",
            "auth.tidal.com",
            "resources.tidal.com",
            "lgf.audio.tidal.com",
            "api.listenbrainz.org",
            "api.github.com"
        ).forEach { assertTrue(it, AllowedServers.connects(it)) }
        listOf(
            "example.com",
            "github.com",
            "tidal.com",
            "google-analytics.com",
            "firebase.googleapis.com",
            "tidal.com.evil.net"
        ).forEach { assertFalse(it, AllowedServers.connects(it)) }
    }

    @Test fun theScrobblingServerOfTheListenerIsAllowedWhileItIsSet() {
        assertFalse(AllowedServers.connects("scrobble.example"))
        assertTrue(AllowedServers.connects("Scrobble.Example", "scrobble.example"))
        assertFalse(AllowedServers.connects("other.example", "scrobble.example"))
    }

    @Test fun onlyTheComputerOfTheTestIsATestServer() {
        listOf("localhost", "127.0.0.1", "127.0.0.2", "[::1]", "LOCALHOST").forEach {
            assertTrue(it, AllowedServers.isTestServer(it))
        }
        listOf("10.0.2.2", "localhost.evil.net", "127.0.0.1.evil.net", "192.168.1.1").forEach {
            assertFalse(it, AllowedServers.isTestServer(it))
        }
    }

    @Test fun everyEntryGivesItsReasonAndNamesOneHost() {
        val entries = AllowedServers.entries
        val hosts = entries.mapNotNull { it.host }
        assertEquals("A host stands twice", hosts.size, hosts.toSet().size)
        assertTrue(entries.all { it.reason.length >= 20 })
        assertTrue(hosts.all { it == it.lowercase() && !it.endsWith(".") })
        // A pattern needs a domain of its own below it, so that it never stands for a whole suffix
        // such as com.
        val patterns = hosts.filter { it.contains("*") }
        assertTrue(patterns.all { it.startsWith("*.") && it.removePrefix("*.").contains('.') })
        assertTrue(entries.none { it.host == null && it.origin == AllowedServers.Origin.FIXED })
    }

    @Test fun theRecorderSeesAnOkHttpClientThatPlansAConnectionToAnotherHost() {
        val offences = requested("https://planted.invalid/a").offences()
        assertEquals(listOf("planted.invalid"), offences.map { it.host })
        val report = ConnectionRecorder.report(offences).orEmpty()
        assertTrue(report, "planted.invalid" in report && "AllowedServersTest" in report)
        assertNull(ConnectionRecorder.report(emptyList()))
    }

    @Test fun theRecorderSeesAConnectionThroughHttpURLConnection() {
        val recorder = ConnectionRecorder(before)
        ProxySelector.setDefault(recorder)
        runCatching { URL("http://localhost:1/").openConnection().connect() }
        assertEquals(listOf("localhost"), recorder.take().map { it.host })
    }

    @Test fun aTestServerAndTheServerOfTheListenerAreNoOffence() {
        val recorder = requested(
            "http://127.0.0.1:1/",
            "https://scrobble.example/1/submit-listens",
            listener = "scrobble.example"
        )
        assertEquals(emptyList<String>(), recorder.offences().map { it.host })
    }

    @Test fun theServerOfTheListenerIsAnOffenceOnceItIsNotSetAnyMore() {
        val recorder = requested("https://scrobble.example/", listener = "other.example")
        assertEquals(listOf("scrobble.example"), recorder.offences().map { it.host })
    }

    @Test fun theRecorderIsInstalledOnceAndKeepsTheSelectorThatWasThere() {
        val first = ConnectionRecorder.install()
        assertTrue(ProxySelector.getDefault() === first)
        assertTrue(ConnectionRecorder.install() === first)
        assertTrue(ConnectionRecorder.current() === first)
    }
}
