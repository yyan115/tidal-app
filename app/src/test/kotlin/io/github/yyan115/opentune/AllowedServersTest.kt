package io.github.yyan115.opentune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The list of allowed servers, and how a host is looked up in it. */
class AllowedServersTest {
    @Test fun aPatternStandsForTheNamesBelowItsDomainAndNotForTheDomain() {
        assertTrue(AllowedServers.matches("*.tidal.com", "sp-pr-fa.audio.tidal.com"))
        assertTrue(AllowedServers.matches("*.tidal.com", "RESOURCES.tidal.com."))
        assertFalse(AllowedServers.matches("*.tidal.com", "tidal.com"))
        assertFalse(AllowedServers.matches("*.tidal.com", ".tidal.com"))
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

    @Test fun theAppMayOpenPagesOfTidalAndGitHubOnly() {
        listOf("login.tidal.com", "tidal.com", "listen.tidal.com", "github.com").forEach {
            assertTrue(it, AllowedServers.links(it))
        }
        listOf("example.com", "gist.github.com", "api.github.com", "github.com.evil.net").forEach {
            assertFalse(it, AllowedServers.links(it))
        }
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
        // The app reaches no server that belongs to nobody.
        val withoutService = entries.filter { it.service == AllowedServers.Service.NONE }
        assertTrue(withoutService.all { it.use == AllowedServers.Use.NAME_ONLY })
    }
}
