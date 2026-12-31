package io.github.yyan115.opentune

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.SeekMap
import androidx.media3.test.utils.FakeExtractorOutput
import androidx.media3.test.utils.TestUtil
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.playback.SongExtractors
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The file that a download of AAC writes gets an index behind its description, which the readers
 * of the player library understand without the help of the app. The audio stays as TIDAL sent it.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class AacDownloadIndexTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before fun startTheWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(context)

    private fun download(
        name: String,
        picked: Boolean = false,
        codec: String = if (name == FragmentedSongs.LOW) "mp4a.40.5" else "mp4a.40.2",
        prepare: DownloadStage.() -> Unit = {}
    ): ByteArray {
        val parts = FragmentedSongs.parts(FragmentedSongs.bytes(name))
        return DownloadStage(segments = true, picked = picked, renames = true, parts).use {
            it.codec = { codec }
            it.prepare()
            it.queue()
            it.run()
            if (!it.saved) it.run()
            assertTrue("$name: ${it.log()}", it.saved)
            it.storage.files().single().bytes
        }
    }

    private fun seekMap(bytes: ByteArray): SeekMap {
        val file = File(context.filesDir, "written.m4a").also { it.writeBytes(bytes) }
        val uri = Uri.fromFile(file)
        // The readers without the cure for files that have no index.
        return SongExtractors().createExtractors(uri, emptyMap()).firstNotNullOf { reader ->
            val source = FileDataSource()
            val length = source.open(DataSpec(uri))
            val fits = runCatching {
                reader.sniff(DefaultExtractorInput(source, 0, length))
            }.getOrDefault(false)
            source.close()
            if (!fits) return@firstNotNullOf null
            TestUtil.extractSeekMap(reader, FakeExtractorOutput(), FileDataSource(), uri)
        }
    }

    private fun places(bytes: ByteArray, type: String) =
        FragmentedSongs.boxes(bytes).filter { it.first == type }.map { it.second.toLong() }

    private fun assertIndexed(name: String, written: ByteArray) {
        val sent = FragmentedSongs.untagged(FragmentedSongs.bytes(name))
        val indexes = places(written, "sidx")
        val described = FragmentedSongs.untagged(written)
        assertEquals("$name: the indexes of the file", 1, indexes.size)
        val index = indexes.single()
        val first = places(written, "moof").first()
        // The index stands behind the description, and all else is as it was sent, except for
        // the tags of the song in the description.
        val cut = written.size - described.size
        assertArrayEquals(
            name,
            sent,
            described.copyOf(index.toInt() - cut) +
                described.copyOfRange(first.toInt() - cut, described.size)
        )
        val map = seekMap(written)
        assertTrue(name, map.isSeekable)
        val length = map.durationUs / 1_000
        assertTrue("$name lasts $length ms", length in 9_000..9_200)
        assertEquals(
            name,
            places(written, "moof"),
            (0L..9_000L step 500).map { map.getSeekPoints(it * 1_000).first.position }.distinct()
        )
    }

    // Fixes: Seek bar without effect in songs downloaded in AAC
    // Fixes the kind (table): Seek bar without effect in songs downloaded in AAC
    @Test fun aDownloadOfAacGetsAnIndexThatTheReadersUnderstand() {
        for (name in FragmentedSongs.both) {
            for (picked in listOf(false, true)) {
                assertIndexed(name, download(name, picked))
            }
        }
    }

    // Fixes: Seek bar without effect in songs downloaded in AAC
    @Test fun aDownloadThatWasInterruptedGetsTheSameFile() {
        val whole = download(FragmentedSongs.HIGH)
        val broke = AtomicBoolean()
        val asked = mutableListOf<String>()
        val again = download(FragmentedSongs.HIGH) {
            trouble = { request ->
                val part = request.url.pathSegments.last()
                synchronized(asked) { asked += part }
                (503 to "").takeIf { part == "seg3.m4s" && !broke.getAndSet(true) }
            }
        }
        assertTrue("The download broke off", broke.get())
        assertEquals("Sent once: $asked", 1, asked.count { it == "seg1.m4s" })
        assertArrayEquals(whole, again)
        assertIndexed(FragmentedSongs.HIGH, again)
    }

    @Test fun segmentsThatHaveAnIndexOfTheirOwnGetOneIndexForTheFile() {
        val name = FragmentedSongs.HIGH
        val parts = FragmentedSongs.parts(FragmentedSongs.bytes(name))
        val own = Mp4Boxes.box("sidx", ByteArray(32))
        val named = listOf(parts.first()) + parts.drop(1).map { own + it }
        val written = DownloadStage(segments = true, picked = false, renames = true, named).use {
            it.queue()
            it.run()
            assertTrue("${it.log()}", it.saved)
            it.storage.files().single().bytes
        }
        assertEquals(1, places(written, "sidx").size)
        assertIndexed(name, written)
    }
}
