package io.github.yyan115.opentune.core

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The limits that a client of a service keeps: which statuses count as an answer, how long a login
 * lasts, how many bytes a download may have. Each is tested with nothing, one, the limit itself and
 * one above it.
 */
class LimitsClientTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = promptServer()

    private class Memory(var value: Session?) : SessionStore {
        override fun read() = value
        override fun write(session: Session) {
            value = session
        }
        override fun clear() {
            value = null
        }
    }

    private lateinit var client: TidalClient

    @Before fun setUp() {
        server.start()
        client = TidalClient(
            { ClientIdentity("test-client", "test-secret") },
            Memory(Session("access", "refresh", System.currentTimeMillis() + 3_600_000, "1", "IN")),
            apiBase = server.url("/v1/").toString(),
            authBase = server.url("/oauth/").toString(),
            apiBaseV2 = server.url("/v2/").toString()
        )
    }

    @After fun tearDown() {
        server.shutdown()
    }

    @Test fun anAnswerOfTheServiceIsGoodFromTwoHundredToTwoHundredNinetyNine() {
        for (status in listOf(200, 299, 300, 400, 499, 500, 599, 600)) {
            server.enqueue(MockResponse().setResponseCode(status).setBody("{}"))
            if (status in 200..299) {
                assertEquals("$status", 0, runBlocking { client.pageJson("page").length() })
            } else {
                val error = assertThrows(ServiceException::class.java) {
                    runBlocking { val _ = client.pageJson("page") }
                }
                assertEquals(status, error.status)
                assertEquals(Problem.forStatus(status), error.problem)
                assertEquals(
                    "$status",
                    status in 500..599,
                    error.message!!.contains("temporarily unavailable")
                )
            }
        }
    }

    @Test fun theClientOfTheAppWaitsTwentySecondsToConnectAndFortyFiveForTheNextBytes() {
        val http = AppHttp.builder().build()
        assertEquals(20_000, http.connectTimeoutMillis)
        assertEquals(45_000, http.readTimeoutMillis)
    }

    /** The time that each call through the client of [watched] may take in all, in milliseconds. */
    private val callLimits = CopyOnWriteArrayList<Long>()

    private fun watched() = OkHttpClient.Builder().addInterceptor { chain ->
        callLimits += TimeUnit.NANOSECONDS.toMillis(chain.call().timeout().timeoutNanos())
        chain.proceed(chain.request())
    }.build()

    // Fixes: Endless wait for a very slow answer of TIDAL
    @Test fun aCallToTidalMayTakeAMinuteInAll() {
        val token = """{"access_token":"fresh","refresh_token":"renewed","expires_in":3600}"""
        val tidal = TidalClient(
            { ClientIdentity("test-client", "test-secret") },
            Memory(Session("old", "refresh", System.currentTimeMillis() - 1_000, "1", "IN")),
            watched(),
            apiBase = server.url("/v1/").toString(),
            authBase = server.url("/oauth/").toString()
        )
        for (body in listOf(token, "{}", token, """{"userId":456,"countryCode":"IN"}""")) {
            server.enqueue(MockResponse().setBody(body))
        }
        runBlocking {
            // The session ran out, so a renewal comes before the request.
            val _ = tidal.pageJson("page")
            val login = tidal.beginPkce()
            val answer = "${TidalClient.PKCE_REDIRECT}?code=one-time-code&state=${login.state}"
            // The exchange of the code and the account request.
            tidal.completePkce(login, answer)
        }
        assertEquals(List(4) { 60_000L }, callLimits)
    }

    @Test fun aLoginLastsFifteenMinutesAndAnEndedLoginIsRefused() {
        val before = System.currentTimeMillis()
        val login = client.beginPkce()
        val after = System.currentTimeMillis()
        assertTrue(login.expiresAt in before + 900_000..after + 900_000)
        assertTrue("A verifier has 43 to 128 signs", login.verifier.length in 43..128)
        for (ended in listOf(0L, 1L, System.currentTimeMillis() - 1)) {
            val old = PkceLogin(login.authorizationUrl, login.verifier, login.state, "key", ended)
            assertThrows("ended at $ended", ServiceException::class.java) {
                runBlocking { client.completePkce(old, "https://tidal.com/callback") }
            }
        }
    }

    @Test fun moreItemsOfAModuleAreAskedFiftyAtATimeUnlessTheCallerSaysOtherwise() {
        server.enqueue(MockResponse().setBody("{}"))
        server.enqueue(MockResponse().setBody("{}"))
        runBlocking { client.moduleItems("modules/1", 0) }
        runBlocking { client.moduleItems("modules/1", 0, limit = 20) }
        assertEquals("50", server.takeRequest().requestUrl!!.queryParameter("limit"))
        assertEquals("20", server.takeRequest().requestUrl!!.queryParameter("limit"))
    }

    private val scrobbler by lazy {
        ListenBrainzClient(
            OkHttpClient(),
            { server.url("/").toString().trimEnd('/') + "/" },
            { "token" },
            "1.0"
        )
    }
    private val listen by lazy {
        scrobbler.listenJson(Listen(1_700_000_000, "Artist", "Title", "Album", 1_000, 1))
    }

    // Fixes: Endless wait for a very slow answer of the scrobbling server
    @Test fun aCallToTheScrobblingServerMayTakeAMinuteInAll() {
        val client =
            ListenBrainzClient(watched(), { server.url("/").toString() }, { "token" }, "1.0")
        server.enqueue(MockResponse().setBody("""{"valid":true,"user_name":"someone"}"""))
        server.enqueue(MockResponse().setBody("""{"status":"ok"}"""))
        val _ = client.validate()
        client.submit(listOf(listen))
        assertEquals(List(2) { 60_000L }, callLimits)
    }

    @Test fun noListenIsSentForNoneOneIsSingleAndMoreAreAnImport() {
        scrobbler.submit(emptyList())
        assertEquals(0, server.requestCount)
        for (count in 1..2) {
            server.enqueue(MockResponse().setBody("""{"status":"ok"}"""))
            scrobbler.submit(List(count) { listen })
        }
        for (type in listOf("single", "import")) {
            val sent = JSONObject(server.takeRequest().body.readUtf8())
            assertEquals(type, sent.getString("listen_type"))
        }
    }

    @Test fun aServerThatRejectsAListenAnswersByTheStatus() {
        // OkHttp itself answers 407 and sends a request again after 408, so those are left out.
        val statuses = listOf(200, 299, 300, 399) + (400..499) - setOf(407, 408) + listOf(500, 599)
        for (status in statuses) {
            val failure = when {
                status < 300 -> null
                status in listOf(400, 401, 409, 413, 422, 429) -> ServiceException::class.java
                else -> BusyServerException::class.java
            }
            val answer = if (failure == null) """{"status":"ok"}""" else """{"error":"No"}"""
            server.enqueue(MockResponse().setResponseCode(status).setBody(answer))
            if (failure == null) {
                scrobbler.submit(listOf(listen))
            } else {
                val error = assertThrows("$status", Exception::class.java) {
                    scrobbler.submit(listOf(listen))
                }
                assertEquals("$status", failure, error.javaClass)
                if (error is ServiceException) {
                    assertEquals(
                        "$status",
                        if (status == 401) {
                            Problem.SCROBBLE_TOKEN_REJECTED
                        } else {
                            Problem.SCROBBLE_LISTEN_REJECTED
                        },
                        error.problem
                    )
                }
            }
        }
    }

    @Test fun anAnswerAboutListensIsReadUpToItsLimit() {
        val limit = 65_536
        val head = """{"status":"ok","padding":""""
        val tail = "\"}"
        for (size in listOf(limit - 1, limit, limit + 1)) {
            val answer = head + "x".repeat(size - head.length - tail.length) + tail
            server.enqueue(MockResponse().setBody(answer))
            if (size <= limit) {
                scrobbler.submit(listOf(listen))
            } else {
                assertThrows("$size bytes", BusyServerException::class.java) {
                    scrobbler.submit(listOf(listen))
                }
            }
        }
    }

    private val http = OkHttpClient()

    private fun download(body: ByteArray, limit: Long): Long {
        server.enqueue(MockResponse().setBody(okio.Buffer().write(body)))
        return RangedDownload(http, limit).fetch(
            server.url("/song").toString(),
            folder.newFile(),
            "FLAC",
            null,
            {},
            {},
            { false }
        ) { _, _ -> }
    }

    @Test fun aDownloadMayHoldUpToItsLimitInBytes() {
        val limit = 1_000L
        for (size in edges(limit)) {
            val body = ByteArray(size.toInt())
            when {
                size == 0L -> assertThrows(IOException::class.java) {
                    val _ = download(body, limit)
                }

                size > limit -> assertThrows(IllegalStateException::class.java) {
                    val _ = download(body, limit)
                }

                else -> assertEquals(size, download(body, limit))
            }
        }
    }

    @Test fun aPartOfLessThanTheWholeFileIsFinishedWithTheBytesThatAreLeft() {
        val whole = ByteArray(1_000) { it.toByte() }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")
                val start = range?.removePrefix("bytes=")?.removeSuffix("-")?.toLongOrNull()
                return when {
                    start == null -> MockResponse().setBody(okio.Buffer().write(whole))

                    start >= whole.size -> MockResponse().setResponseCode(416)
                        .setHeader("Content-Range", "bytes */${whole.size}")

                    else -> MockResponse().setResponseCode(206).setHeader(
                        "Content-Range",
                        "bytes $start-${whole.size - 1}/${whole.size}"
                    ).setBody(okio.Buffer().write(whole.copyOfRange(start.toInt(), whole.size)))
                }
            }
        }
        for (have in listOf(0, 1, 999)) {
            val part = folder.newFile().also { it.writeBytes(whole.copyOf(have)) }
            val earlier = PartInfo("FLAC", whole.size.toLong())
            val total = RangedDownload(http).fetch(
                server.url("/song").toString(),
                part,
                "FLAC",
                earlier,
                {},
                {},
                { false }
            ) { _, _ -> }
            assertEquals("a part of $have bytes", whole.size.toLong(), total)
            assertArrayEquals("a part of $have bytes", whole, part.readBytes())
        }
    }
}
