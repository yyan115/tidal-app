package io.github.yyan115.opentune.core

import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The wait that a server names with Retry-After, from its answer to the failure that has it. */
class RetryAfterTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = promptServer()

    // Wed, 21 Oct 2026 07:28:00 GMT
    private val now = 1_792_567_680_000L
    private var sessionEnds = Long.MAX_VALUE

    @Before fun start() = server.start()

    @After fun stop() = server.shutdown()

    private fun read(value: String?, date: String? = null): Long? {
        val headers = Headers.Builder().apply {
            value?.let { addUnsafeNonAscii("retry-after", it) }
            date?.let { add("Date", it) }
        }.build()
        return RetryAfter.millis(headers, now)
    }

    @Test fun aNumberIsAWaitInSeconds() {
        val rows = mapOf(
            null to null,
            "0" to null,
            "1" to 1_000L,
            " 7 " to 7_000L,
            "120" to 120_000L,
            "31535999" to 31_535_999_000L,
            "31536000" to 31_536_000_000L,
            "31536001" to 31_536_000_000L,
            "9223372036854775807" to 31_536_000_000L,
            "99999999999999999999" to 31_536_000_000L
        )
        for ((value, wait) in rows) assertEquals("$value", wait, read(value))
    }

    @Test fun aDateIsAWaitFromTheDateOfTheAnswer() {
        val rows = listOf(
            Triple("Wed, 21 Oct 2026 07:28:30 GMT", null, 30_000L),
            Triple("Wed, 21 Oct 2026 07:28:01 GMT", null, 1_000L),
            Triple("Wed, 21 Oct 2026 07:28:00 GMT", null, null),
            Triple("Wed, 21 Oct 2026 07:27:59 GMT", null, null),
            // The clock of the phone is an hour behind the one of the server.
            Triple("Wed, 21 Oct 2026 08:28:30 GMT", "Wed, 21 Oct 2026 08:28:00 GMT", 30_000L),
            // The two older forms of a date that a server may still send.
            Triple("Wednesday, 21-Oct-26 07:28:30 GMT", null, 30_000L),
            Triple("Wed Oct 21 07:28:30 2026", null, 30_000L)
        )
        for ((value, date, wait) in rows) assertEquals("$value, $date", wait, read(value, date))
    }

    @Test fun aValueThatIsNeitherNamesNoWait() {
        for (value in listOf("", "-5", "+5", "1.5", "soon", "7 s", "0x10", "٣", "Wed, 21 Oct")) {
            assertNull(value, read(value))
        }
    }

    private fun client() = TidalClient(
        { ClientIdentity("id", "secret") },
        object : SessionStore {
            override fun read() = Session("access", "refresh", sessionEnds, "1", "US")
            override fun write(session: Session) = Unit
            override fun clear() = Unit
        },
        apiBase = server.url("/v1/").toString(),
        authBase = server.url("/oauth/").toString()
    )

    private val http = OkHttpClient()
    private val listens =
        ListenBrainzClient(http, { server.url("/").toString() }, { "token" })

    private fun songAsOneFile() = RangedDownload(http).fetch(
        server.url("/song").toString(),
        folder.newFile(),
        "FLAC",
        null,
        {},
        {},
        { false },
        { _, _ -> }
    )

    /** Every kind of request that is tried again by itself. */
    private val requests = mapOf<String, () -> Any?>(
        "a request to TIDAL" to {
            runBlocking { client().stream("1", AudioQuality.LOSSLESS) }
        },
        "the renewal of the session" to {
            sessionEnds = 0
            runBlocking { client().search("song") }
        },
        "a song that comes as one file" to ::songAsOneFile,
        "an upload of listens" to {
            listens.submit(listOf(listens.listenJson(Listen(1, "Artist", "Song", "Album", 1_000))))
        },
        "the song that is playing now" to { listens.playingNow("Artist", "Song", "Album", 1_000) }
    )

    private fun failure(name: String, answer: MockResponse): Exception {
        sessionEnds = Long.MAX_VALUE
        server.enqueue(answer)
        return assertThrows(name, Exception::class.java) {
            val _ = requests.getValue(name)()
        }
    }

    @Test fun aFailureKeepsTheWaitThatTheServerNamed() {
        for (name in requests.keys) {
            for (status in listOf(429, 503)) {
                val plain = MockResponse().setResponseCode(status).setBody("{}")
                val named = plain.clone().setHeader("Retry-After", "7")
                assertEquals("$name, $status", 7_000L, failure(name, named).askedWait)
                assertNull("$name, $status without a wait", failure(name, plain).askedWait)
            }
        }
    }

    /** ListenBrainz sends no Retry-After. It says with every answer when its limit starts again. */
    @Test fun aRefusedUploadKeepsTheEndOfTheLimitThatListenBrainzNames() {
        val upload = "an upload of listens"
        fun answer(status: Int, end: String) = MockResponse().setResponseCode(status).setBody("{}")
            .setHeader("X-RateLimit-Remaining", "0").setHeader("X-RateLimit-Reset-In", end)
        for ((end, wait) in mapOf("10" to 10_000L, "1" to 1_000L, "0" to null, "soon" to null)) {
            assertEquals("$end s", wait, failure(upload, answer(429, end)).askedWait)
        }
        val both = answer(429, "10").setHeader("Retry-After", "7")
        assertEquals("Retry-After comes first", 7_000L, failure(upload, both).askedWait)
        for (status in listOf(400, 428, 430, 503)) {
            assertNull("$status is no full limit", failure(upload, answer(status, "10")).askedWait)
        }
    }

    @Test fun theWaitIsFoundBehindOtherFailures() {
        val busy = ServiceException(503, "busy", askedWaitMs = 5_000)
        assertEquals(5_000L, IOException("song", IllegalStateException(busy)).askedWait)
        assertNull(IOException("song", ServiceException(503, "busy")).askedWait)
    }

    @Test fun aPauseLastsAsLongAsTheServerAsked() {
        val rows = mapOf(
            1L to 5_000L,
            5_000L to 5_000L,
            60_000L to 60_000L,
            120_000L to 120_000L,
            900_000L to 120_000L
        )
        for ((asked, wait) in rows) {
            var clock = 1_000L
            val pause = ServerPause({ clock }, Lowest)
            pause.startAfter(IOException("The connection broke."))
            assertTrue("A failure without a wait holds nothing back", pause.over)
            pause.startAfter(ServiceException(429, "busy", askedWaitMs = asked))
            assertFalse("$asked", pause.over)
            clock += wait - 1
            assertFalse("$asked, one millisecond too early", pause.over)
            clock++
            assertTrue("$asked", pause.over)
        }
    }
}
