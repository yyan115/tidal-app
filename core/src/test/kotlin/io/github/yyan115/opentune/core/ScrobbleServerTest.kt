package io.github.yyan115.opentune.core

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ScrobbleServerTest {
    private val current = "https://listenbrainz.example"

    // Fixes: Scrobbling server taken from a backup without a check
    @Test fun aServerOfABackupThatIsNoAddressOfAWebServerIsNotTaken() {
        for (text in listOf(
            "not a server",
            "ftp://server.example",
            "https://",
            "javascript:alert(1)"
        )) {
            val restored = ScrobbleServer.restored(current, text)
            assertEquals(text, current, restored.server)
            assertFalse(text, restored.changed)
            assertTrue(text, restored.refused)
        }
        assertFalse(ScrobbleServer.restored(current, "https://other.example").refused)
    }

    // Fixes: Scrobbling server taken from a backup without a check
    @Test fun aRestoreUsesTheCheckOfTheClientThatSendsTheListens() {
        for (text in listOf(
            "not a server",
            "https://",
            "https://server.example",
            "http://127.0.0.1:9"
        )) {
            val client = ListenBrainzClient(OkHttpClient(), { text }, { null })
            val valid = try {
                val _ = client.validate()
                true
            } catch (error: ServiceException) {
                error.problem != Problem.SCROBBLE_ADDRESS_INVALID
            }
            assertEquals(text, valid, ScrobbleServer.address(text) != null)
        }
    }

    // Fixes: Scrobbling server taken from a backup without a check
    @Test fun aServerThatIsNotTheCurrentOneTakesTheTokenAway() {
        val restored = ScrobbleServer.restored(current, "https://other.example")
        assertEquals("https://other.example", restored.server)
        assertTrue(restored.changed)
        assertTrue(ScrobbleServer.restored(current, "http://other.example:8080/api/").changed)
        assertTrue(ScrobbleServer.restored(current, "").changed)
        assertEquals(ScrobbleServer.DEFAULT, ScrobbleServer.restored(current, "  ").server)
    }

    // Fixes: Scrobbling server taken from a backup without a check
    @Test fun theSameServerWrittenInAnotherWayKeepsTheToken() {
        for (text in listOf(
            "https://listenbrainz.example/",
            " https://listenbrainz.example ",
            "HTTPS://ListenBrainz.Example",
            "https://listenbrainz.example:443"
        )) {
            assertFalse(text, ScrobbleServer.restored(current, text).changed)
        }
        assertFalse(ScrobbleServer.restored(ScrobbleServer.DEFAULT, "").changed)
        assertTrue(ScrobbleServer.restored("https://listenbrainz.example/a", current).changed)
    }

    @Test fun noAddressIsGivenForABlankText() {
        assertNull(ScrobbleServer.address("  "))
        if (ScrobbleServer.address("https://server.example/") != "https://server.example") fail()
    }
}
