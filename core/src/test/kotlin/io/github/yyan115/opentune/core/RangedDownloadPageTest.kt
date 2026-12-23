package io.github.yyan115.opentune.core

import java.io.File
import java.io.IOException
import kotlin.random.Random
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A network that asks for a login answers a request for a song with a page and the status 200. The
 * page is no song, so it is not saved as the song, in a first try and in a try that goes on with a
 * part. A part that an earlier try kept stays as it was.
 */
class RangedDownloadPageTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = promptServer()
    private val song = Random(5).nextBytes(60_000)
    private val page = "<html><body>Log in to use this network.</body></html>"
    private val quality = "FLAC 16-bit 44.1 kHz"
    private lateinit var part: File
    private var described: PartInfo? = null

    @Before fun setUp() {
        server.start()
        part = File(folder.root, "song.part")
    }

    @After fun tearDown() {
        server.shutdown()
    }

    private fun fetch(earlier: PartInfo?): Long = RangedDownload(OkHttpClient()).fetch(
        server.url("/song.flac").toString(),
        part,
        quality,
        earlier,
        { described = it },
        {},
        { false }
    ) { _, _ -> }

    private fun answer(type: String?, body: ByteArray) = MockResponse().apply {
        type?.let { setHeader("Content-Type", it) }
        setBody(Buffer().write(body))
    }

    private val pages = listOf(
        "text/html",
        "text/html; charset=utf-8",
        "TEXT/HTML",
        "application/xhtml+xml",
        "text/plain",
        "text/xml",
        "application/xml",
        "application/json"
    )

    private val songs = listOf(
        "audio/flac",
        "audio/x-flac",
        "audio/mp4",
        "application/octet-stream",
        "binary/octet-stream",
        null
    )

    // Fixes: Login page of a network saved as a song
    // Fixes the kind (table): Login page of a network saved as a song
    @Test fun aPageThatAnswersInPlaceOfTheSongIsNotSavedAsTheSongInAFirstTry() {
        for (type in pages) {
            server.enqueue(answer(type, page.toByteArray()))
            val error = assertThrows(type, IOException::class.java) { val _ = fetch(null) }
            assertFalse("$type: $error", part.exists())
            assertNull("$type: nothing is described", described)
        }
    }

    // Fixes: Login page of a network saved as a song
    @Test fun aPageThatAnswersInPlaceOfTheSongLeavesTheEarlierPartAsItWas() {
        val kept = song.copyOf(30_000)
        for (type in pages) {
            part.writeBytes(kept)
            server.enqueue(answer(type, page.toByteArray()))
            assertThrows(type, IOException::class.java) {
                val _ = fetch(PartInfo(quality, song.size.toLong()))
            }
            assertArrayEquals(type, kept, part.readBytes())
            assertNull("$type: nothing is described", described)
        }
    }

    @Test fun aSongIsSavedWhateverTypeItHas() {
        for (type in songs) {
            part.delete()
            server.enqueue(answer(type, song))
            assertEquals("$type", song.size.toLong(), fetch(null))
            assertArrayEquals("$type", song, part.readBytes())
        }
    }
}
