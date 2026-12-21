package io.github.yyan115.opentune.core

import java.io.File
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A part that holds every byte of the file when a try starts, because the last try stopped after
 * the last byte and before the part became a file. The range that the part asks for starts at the
 * end of the file, and the server answers 416.
 */
class RangedDownloadCompleteTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = MockWebServer()
    private val quality = "FLAC"
    private val ranges = mutableListOf<String?>()
    private val notes = mutableListOf<String>()

    /** The file on the server. */
    private var whole = ByteArray(1_000) { it.toByte() }

    /** The Content-Range of a 416 answer, for the file that the server holds now. */
    private var unsatisfiable: () -> String? = { "bytes */${whole.size}" }

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")
                ranges += range
                val start = range?.removePrefix("bytes=")?.removeSuffix("-")?.toLongOrNull()
                return when {
                    start == null -> MockResponse().setBody(Buffer().write(whole))

                    start >= whole.size -> MockResponse().setResponseCode(416).apply {
                        unsatisfiable()?.let { setHeader("Content-Range", it) }
                    }

                    else -> MockResponse().setResponseCode(206).setHeader(
                        "Content-Range",
                        "bytes $start-${whole.size - 1}/${whole.size}"
                    ).setBody(Buffer().write(whole.copyOfRange(start.toInt(), whole.size)))
                }
            }
        }
        server.start()
    }

    @After fun stop() = server.shutdown()

    private fun part(): File = folder.root.resolve("song.part")

    /** Fetches with a part of [bytes], which an earlier try described as a file of [length]. */
    private fun fetch(bytes: ByteArray, length: Long): Long {
        part().writeBytes(bytes)
        return RangedDownload(OkHttpClient()).fetch(
            server.url("/song").toString(),
            part(),
            quality,
            PartInfo(quality, length),
            {},
            { notes += it },
            { false }
        ) { _, _ -> }
    }

    // Fixes: Download failing when it was interrupted at its last byte
    @Test fun aPartThatHoldsTheWholeFileNeedsNoMoreBytes() {
        val kept = whole.copyOf()
        assertEquals(1_000L, fetch(kept, 1_000))
        assertEquals("One request, for the bytes after the end", listOf("bytes=1000-"), ranges)
        assertArrayEquals("The part is kept as it is", kept, part().readBytes())
        assertTrue(notes.toString(), notes.any { it.startsWith("download complete") })
    }

    @Test fun aServerThatDoesNotSayHowLongTheFileIsStartsItOver() {
        unsatisfiable = { null }
        assertEquals(1_000L, fetch(whole.copyOf(), 1_000))
        assertEquals(listOf("bytes=1000-", null), ranges)
        assertArrayEquals(whole, part().readBytes())
    }

    // Fixes: Song file cut when the song changed on the server during a pause of the download
    @Test fun aFileThatGrewSinceTheEarlierTryStartsItOver() {
        val kept = whole.copyOf()
        whole = ByteArray(1_200) { (it * 3).toByte() }
        assertEquals("The whole new file", 1_200L, fetch(kept, 1_000))
        assertEquals(listOf("bytes=1000-", null), ranges)
        assertArrayEquals("The part of the old file is not kept", whole, part().readBytes())
    }

    @Test fun aFileThatShrankSinceTheEarlierTryStartsItOver() {
        val kept = whole.copyOf()
        whole = ByteArray(800) { (it * 5).toByte() }
        assertEquals(800L, fetch(kept, 1_000))
        assertEquals(listOf("bytes=1000-", null), ranges)
        assertArrayEquals(whole, part().readBytes())
    }

    @Test fun aPartLongerThanTheFileStartsItOver() {
        val kept = ByteArray(1_200) { 9 }
        assertEquals(1_000L, fetch(kept, 1_200))
        assertEquals(listOf("bytes=1200-", null), ranges)
        assertArrayEquals(whole, part().readBytes())
    }

    @Test fun aPartThatIsLongerThanItsEarlierLengthStartsItOver() {
        // The server says 1,000, the same as the part, but the first try was told another length.
        assertEquals(1_000L, fetch(whole.copyOf(), 1_100))
        assertEquals(listOf("bytes=1000-", null), ranges)
        assertArrayEquals(whole, part().readBytes())
    }

    @Test fun aPartOfUnknownLengthIsNeverKeptAsWhole() {
        assertEquals(1_000L, fetch(whole.copyOf(), -1))
        assertEquals(listOf("bytes=1000-", null), ranges)
        assertArrayEquals(whole, part().readBytes())
    }
}
