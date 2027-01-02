package io.github.yyan115.opentune.core

import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class ListenBrainzTest {
    private lateinit var server: MockWebServer
    private lateinit var client: ListenBrainzClient
    private var token: String? = "secret-token"

    @Before fun setUp() {
        server = promptServer()
        server.start()
        client = ListenBrainzClient(OkHttpClient(), {
            server.url("/").toString().trimEnd('/') + "/"
        }, { token }, "1.2.3")
    }

    @After fun tearDown() {
        server.shutdown()
    }

    @Test fun singleListenIsSentWithTheTokenAndOpenTuneMetadata() {
        server.enqueue(MockResponse().setBody("""{"status":"ok"}"""))
        client.submit(
            listOf(client.listenJson(Listen(1_700_000_000, "Artist", "Title", "Album", 200_000, 3)))
        )
        val request = server.takeRequest()
        assertEquals("/1/submit-listens", request.path)
        assertEquals("Token secret-token", request.getHeader("Authorization"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals("single", body.getString("listen_type"))
        val listen = body.getJSONArray("payload").getJSONObject(0)
        assertEquals(1_700_000_000L, listen.getLong("listened_at"))
        val metadata = listen.getJSONObject("track_metadata")
        assertEquals("Artist", metadata.getString("artist_name"))
        assertEquals("Album", metadata.getString("release_name"))
        assertEquals(
            "OpenTune",
            metadata.getJSONObject("additional_info").getString("submission_client")
        )
        assertEquals(3, metadata.getJSONObject("additional_info").getInt("tracknumber"))
    }

    @Test fun severalListensAreImportedTogether() {
        server.enqueue(MockResponse().setBody("""{"status":"ok"}"""))
        client.submit(listOf(1L, 2L).map { client.listenJson(Listen(it, "A", "T$it", "", 0)) })
        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("import", body.getString("listen_type"))
        assertEquals(2, body.getJSONArray("payload").length())
        assertFalse(
            body.getJSONArray(
                "payload"
            ).getJSONObject(0).getJSONObject("track_metadata").has("release_name")
        )
    }

    @Test fun playingNowHasNoTimestamp() {
        server.enqueue(MockResponse().setBody("""{"status":"ok"}"""))
        client.playingNow("A", "T", "", 100)
        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("playing_now", body.getString("listen_type"))
        assertFalse(body.getJSONArray("payload").getJSONObject(0).has("listened_at"))
    }

    @Test fun rejectionsAndOutagesAreTold() {
        server.enqueue(MockResponse().setResponseCode(401))
        try {
            client.submit(listOf(client.listenJson(Listen(1, "A", "T", "", 0))))
            fail()
        } catch (error: ServiceException) {
            assertEquals(401, error.status)
        }
        server.enqueue(MockResponse().setResponseCode(503))
        try {
            client.submit(listOf(client.listenJson(Listen(1, "A", "T", "", 0))))
            fail()
        } catch (_: IOException) { }
    }

    @Test fun validationReportsTheUserOrNull() {
        server.enqueue(MockResponse().setBody("""{"valid":true,"user_name":"someone"}"""))
        assertEquals("someone", client.validate())
        server.enqueue(MockResponse().setBody("""{"valid":false}"""))
        assertNull(client.validate())
    }

    // Fixes: Crash on Check in the scrobbling settings
    // Fixes the kind (table): Crash on Check in the scrobbling settings
    @Test fun aCheckAnsweredWithAnythingButAJsonObjectIsAFailedCheck() {
        val answers =
            listOf("<html>Welcome to nginx</html>", "", "[1,2]", "\"valid\"", "null", "{\"valid\":")
        for (body in answers) {
            server.enqueue(MockResponse().setBody(body))
            try {
                val _ = client.validate()
                fail("The answer \"$body\" was taken for a result")
            } catch (error: ServiceException) {
                assertEquals(Problem.SCROBBLE_CHECK_FAILED, error.problem)
                assertEquals(200, error.status)
            }
        }
    }

    // Fixes the kind (table): App closing on Check token when the pasted token holds a special character
    @Test fun aTokenThatNoRequestCanCarryIsARejectedToken() {
        // A curly quote, an accent, invisible spaces and joiners, a line break inside and an emoji.
        val characters = listOf(0x201C, 0xE9, 0x200B, 0x2060, 0xFEFF, 0x0A, 0x00, 0x1F3B5)
        for (character in characters) {
            token = "0f" + String(Character.toChars(character)) + "1c"
            for (request in listOf<() -> Unit>(
                { val _ = client.validate() },
                { client.submit(listOf(client.listenJson(Listen(1, "A", "T", "", 0)))) }
            )) {
                val error = assertThrows(ServiceException::class.java) { request() }
                assertEquals(Problem.SCROBBLE_TOKEN_REJECTED, error.problem)
            }
        }
        assertEquals("Nothing is sent", 0, server.requestCount)
    }

    @Test fun aMissingTokenIsReportedBeforeAnyRequest() {
        token = null
        try {
            val _ = client.validate()
            fail()
        } catch (error: ServiceException) {
            assertEquals(401, error.status)
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun anInvalidServerAddressIsReported() {
        val broken = ListenBrainzClient(OkHttpClient(), { "not a url" }, { "t" })
        try {
            val _ = broken.validate()
            fail()
        } catch (error: ServiceException) {
            assertEquals(400, error.status)
        }
    }
}
