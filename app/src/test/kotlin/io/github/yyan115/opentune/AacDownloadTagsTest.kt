package io.github.yyan115.opentune

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.FileDataSource
import androidx.media3.extractor.metadata.id3.ApicFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.test.utils.FakeExtractorOutput
import androidx.media3.test.utils.TestUtil
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Track
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The file that a download in High or Low quality writes names its song for every music player, as
 * a download in FLAC does. The tags are read with the reader of the player library.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class AacDownloadTagsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val picture = byteArrayOf(-1, -40, -1, -32) + ByteArray(2_000) { it.toByte() }

    @Before fun startTheWorkManager() = WorkManagerTestInitHelper.initializeTestWorkManager(context)

    private fun download(name: String, song: Track.() -> Track): ByteArray {
        val parts = FragmentedSongs.parts(FragmentedSongs.bytes(name))
        return DownloadStage(segments = true, picked = false, renames = true, parts).use {
            it.codec = { if (name == FragmentedSongs.LOW) "mp4a.40.5" else "mp4a.40.2" }
            it.picture = picture
            it.app.downloads.add(listOf(it.song.song()))
            it.run()
            assertTrue("$name: ${it.log()}", it.saved)
            it.storage.files().single().bytes
        }
    }

    /** What the reader of the player library finds about the song in the file. */
    private fun tags(bytes: ByteArray): Map<String, String> {
        val file = File(context.filesDir, "tagged.m4a").also { it.writeBytes(bytes) }
        val uri = Uri.fromFile(file)
        val output = FakeExtractorOutput()
        val reader = FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED)
        val _ = TestUtil.extractSeekMap(reader, output, FileDataSource(), uri)
        val metadata = output.trackOutputs.valueAt(0).lastFormat?.metadata ?: return emptyMap()
        return (0 until metadata.length()).mapNotNull { index ->
            when (val entry = metadata[index]) {
                is TextInformationFrame -> entry.id to entry.values.first()
                is ApicFrame -> "cover" to entry.pictureData.contentEquals(picture).toString()
                else -> null
            }
        }.toMap()
    }

    @Test fun theMoveOfADownloadOfAnEarlierVersionGivesItsFileTheCover() {
        val parts = FragmentedSongs.parts(FragmentedSongs.bytes(FragmentedSongs.both.first()))
        DownloadStage(segments = true, picked = false, renames = true, parts).use {
            it.picture = picture
            it.makeOld()
            val song = checkNotNull(it.app.library.get(it.song.id))
            it.app.library.save(
                song.copy(artwork = "https://resources.tidal.com/images/a/b/c/320x320.jpg")
            )
            val _ = it.migrate()
            assertEquals("true", tags(it.storage.files().single().bytes)["cover"])
        }
    }

    // Fixes: Downloads in High and Low quality without title, artist, album and cover
    // Fixes the kind (table): Downloads in High and Low quality without title, artist, album and cover
    @Test fun aDownloadOfEveryAacQualityNamesItsSong() {
        val expected = mapOf(
            "TIT2" to "Stop Song",
            "TPE1" to "Stop Artist",
            "TALB" to "Stop Album",
            "TRCK" to "3",
            "cover" to "true"
        )
        val written = FragmentedSongs.both.associateWith { name ->
            tags(
                download(name) {
                    copy(
                        album = "Stop Album",
                        trackNumber = 3,
                        artwork = "https://resources.tidal.com/images/a/b/c/320x320.jpg"
                    )
                }
            )
        }
        assertEquals(FragmentedSongs.both.associateWith { expected }, written)
    }
}
