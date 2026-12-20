package io.github.yyan115.opentune.core

import java.io.IOException
import kotlin.random.Random
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A file that TIDAL sends whole goes on where an interrupted try stopped, and starts over when the server or the part does not fit. */
class RangedDownloadTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = MockWebServer()
    private val file = Random(7).nextBytes(400_000)
    private val ranges = mutableListOf<String?>()

    /** The tries that break off in the middle of the body. */
    private var breaks = 0
    private var honoursRanges = true

    private val http = OkHttpClient()
    private val notes = mutableListOf<String>()
    private var info: PartInfo? = null

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")
                ranges += range
                val start = range?.removePrefix("bytes=")?.removeSuffix("-")?.toIntOrNull()
                val response = if (start != null &&
                    honoursRanges
                ) {
                    MockResponse().setResponseCode(206)
                        .setHeader(
                            "Content-Range",
                            "bytes $start-${file.size - 1}/${file.size}"
                        ).setBody(Buffer().write(file.copyOfRange(start, file.size)))
                } else {
                    MockResponse().setBody(Buffer().write(file))
                }
                if (breaks >
                    0
                ) {
                    breaks--
                    response.socketPolicy =
                        SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY
                }
                return response
            }
        }
        server.start()
    }

    @After fun stop() = server.shutdown()

    private fun fetch(quality: String = "FLAC 16-bit 44.1 kHz") = RangedDownload(http).fetch(
        server.url("/whole.flac").toString(),
        folder.root.resolve("song.part"),
        quality,
        info,
        { info = it },
        { notes += it },
        { false }
    ) { _, _ -> }

    private fun part() = folder.root.resolve("song.part")

    // Fixes: Interrupted downloads starting over from the beginning
    @Test fun anInterruptedFileGoesOnWhereItStopped() {
        breaks = 1
        try {
            fetch()
            fail("The first try did not break off")
        } catch (expected: IOException) { }
        val kept = part().length()
        assertTrue("The first try kept a part: $kept bytes", kept in 1 until file.size)
        assertEquals(PartInfo("FLAC 16-bit 44.1 kHz", file.size.toLong()), info)
        assertEquals(file.size.toLong(), fetch())
        assertEquals("The second try asks only for the rest", listOf(null, "bytes=$kept-"), ranges)
        assertArrayEquals(file, part().readBytes())
        assertTrue(notes.toString(), notes.any { it.startsWith("download resumed at ") })
    }

    @Test fun aServerThatSendsTheWholeFileStartsItOver() {
        breaks = 1
        runCatching { fetch() }
        honoursRanges = false
        assertEquals(file.size.toLong(), fetch())
        assertArrayEquals("The part is not appended to a whole file", file, part().readBytes())
        assertTrue(
            notes.toString(),
            notes.any {
                it.startsWith("download restarted: server sent 200")
            }
        )
    }

    @Test fun aPartOfAnotherQualityStartsOver() {
        breaks = 1
        runCatching { fetch(quality = "FLAC 24-bit 96 kHz") }
        assertEquals(file.size.toLong(), fetch(quality = "FLAC 16-bit 44.1 kHz"))
        assertNull("A part of another quality is never continued", ranges.last())
        assertArrayEquals(file, part().readBytes())
    }

    @Test fun aWholeFileOnTheFirstTryAsksForNoRange() {
        assertEquals(file.size.toLong(), fetch())
        assertEquals(listOf<String?>(null), ranges)
        assertArrayEquals(file, part().readBytes())
    }
}
