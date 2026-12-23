package io.github.yyan115.opentune

import io.github.yyan115.opentune.SeenServers.Way
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.UnknownHostException
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** What the device tests see of the servers that the app reaches, and how a failure names them. */
class ConnectionRecorderTest {
    private var before: ProxySelector? = null

    @Before fun rememberTheSelector() {
        before = ProxySelector.getDefault()
    }

    @After fun putTheSelectorBack() {
        ProxySelector.setDefault(before)
    }

    /**
     * What a client without a network asks for, one request for each of [urls]. The test that asks
     * may reach real servers when [realOnes] is true.
     */
    private fun requested(
        vararg urls: String,
        listener: String? = null,
        realOnes: Boolean = true
    ): List<SeenServers.Seen> {
        val servers = SeenServers { listener }
        servers.moment = "during a test"
        servers.realOnes = realOnes
        ProxySelector.setDefault(ConnectionRecorder(before, servers))
        val client = OkHttpClient.Builder().dns { throw UnknownHostException(it) }.build()
        urls.forEach {
            val _ = runCatching {
                client.newCall(Request.Builder().url(it).build()).execute().close()
            }
        }
        return servers.take()
    }

    private fun refused(servers: List<SeenServers.Seen>) =
        servers.filterNot { it.allowed }.map { it.host }

    @Test fun aRequestToAnotherHostFailsWithTheHostTheTestAndTheCode() {
        val servers = requested("https://planted.invalid/a", "https://planted.invalid/b")
        assertEquals(listOf("planted.invalid"), refused(servers))
        val problem = SeenServers.problem(servers).orEmpty()
        listOf("planted.invalid: a connection", "during a test", "ConnectionRecorderTest").forEach {
            assertTrue(problem, it in problem)
        }
    }

    @Test fun aHostOfTheListAndTheServerOfTheListenerAreNoProblem() {
        val servers = requested(
            "https://api.tidal.com/v1/x",
            "https://scrobble.example/1/submit-listens",
            listener = "scrobble.example"
        )
        assertEquals(listOf("api.tidal.com", "scrobble.example"), servers.map { it.host })
        assertNull(SeenServers.problem(servers))
    }

    @Test fun aTestThatMayNotReachRealServersReachesNoneOfTheList() {
        val servers = requested(
            "https://api.tidal.com/v1/x",
            "https://scrobble.example/1/submit-listens",
            listener = "scrobble.example",
            realOnes = false
        )
        assertEquals(listOf("api.tidal.com", "scrobble.example"), refused(servers))
    }

    @Test fun theServerOfTheListenerIsAProblemOnceItIsNotSetAnyMore() {
        var listener: String? = "scrobble.example"
        val servers = SeenServers { listener }
        servers.realOnes = true
        servers.note("scrobble.example", Way.CONNECTION)
        servers.note("scrobble.example", Way.CONNECTION)
        listener = null
        servers.note("scrobble.example", Way.CONNECTION)
        assertEquals(listOf(true, false), servers.take().map { it.allowed })
    }

    @Test fun aServerOfTheTestIsNotWrittenDown() {
        assertEquals(0, requested("http://127.0.0.1:1/", "http://localhost:1/").size)
    }

    @Test fun aConnectionOfHttpURLConnectionIsSeenAndTheOldSelectorStillAnswers() {
        val asked = mutableListOf<URI?>()
        val previous = object : ProxySelector() {
            // A proxy that refuses, so that nothing looks the name up.
            override fun select(uri: URI?): List<Proxy> {
                asked += uri
                return listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", 1)))
            }

            override fun connectFailed(uri: URI?, address: SocketAddress?, e: IOException?) = Unit
        }
        val servers = SeenServers()
        servers.realOnes = true
        ProxySelector.setDefault(ConnectionRecorder(previous, servers))
        val address = URI("http://planted.invalid/")
        val _ = runCatching { address.toURL().openConnection().connect() }
        assertEquals(listOf("planted.invalid"), servers.take().map { it.host })
        assertEquals(address.host, asked.first()?.host)
    }

    @Test fun aPageIsAllowedOnlyOnAHostThatTheAppLinksTo() {
        val servers = SeenServers()
        listOf("github.com", "api.github.com", "planted.invalid").forEach {
            servers.note(it, Way.PAGE)
        }
        assertEquals(listOf("api.github.com", "planted.invalid"), refused(servers.take()))
        assertEquals("What was taken is gone", 0, servers.take().size)
    }

    @Test fun aSocketWithoutAClientIsAlwaysAProblem() {
        val servers = SeenServers()
        servers.note("api.tidal.com", Way.SOCKET)
        assertEquals(listOf("api.tidal.com"), refused(servers.take()))
    }
}
