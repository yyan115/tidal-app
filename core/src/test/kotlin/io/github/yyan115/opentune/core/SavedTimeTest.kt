package io.github.yyan115.opentune.core

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test

/** The time a track was saved on TIDAL, which names the parts of the saved tracks in the order of that time. */
class SavedTimeTest {
    @Test fun aTimeOfTidalIsReadWithItsOffset() {
        assertEquals(
            java.time.Instant.parse("2026-11-19T07:05:30.375Z").toEpochMilli(),
            JsonCodec.time("2026-11-19T07:05:30.375+0000")
        )
        assertEquals(
            java.time.Instant.parse("2026-11-19T05:05:30Z").toEpochMilli(),
            JsonCodec.time("2026-11-19T07:05:30+02:00")
        )
    }

    @Test fun aTimeWithoutOffsetIsUtc() {
        assertEquals(
            java.time.Instant.parse("2026-11-25T10:00:00Z").toEpochMilli(),
            JsonCodec.time("2026-11-25T10:00:00")
        )
    }

    @Test fun aTimeThatCannotBeReadIsNoTime() {
        assertEquals(0, JsonCodec.time("today"))
        assertEquals(0, JsonCodec.time(""))
    }

    @Test fun aSavedTrackKeepsTheTimeItWasSaved() {
        val server = MockWebServer().apply { start() }
        try {
            server.enqueue(
                MockResponse().setBody(
                    """{"totalNumberOfItems":1,"items":[{"created":"2026-11-19T07:05:30.375+0000","item":{"id":555,"title":"Song"}}]}"""
                )
            )
            val sessions = object : SessionStore {
                var session: Session? = Session(
                    "access",
                    "refresh",
                    System.currentTimeMillis() + 3_600_000,
                    "7",
                    "US"
                )
                override fun read() = session
                override fun write(session: Session) {
                    this.session = session
                }
                override fun clear() {
                    session = null
                }
            }
            val client =
                TidalClient(
                    {
                        ClientIdentity("test-client", "test-secret")
                    },
                    sessions,
                    OkHttpClient(),
                    apiBase = server.url("/v1/").toString(),
                    authBase = server.url("/oauth/").toString(),
                    apiBaseV2 = server.url("/v2/").toString()
                )
            val saved = kotlinx.coroutines.runBlocking { client.favorites() }.single()
            assertEquals(
                java.time.Instant.parse("2026-11-19T07:05:30.375Z").toEpochMilli(),
                saved.addedAt
            )
        } finally {
            server.shutdown()
        }
    }
}
