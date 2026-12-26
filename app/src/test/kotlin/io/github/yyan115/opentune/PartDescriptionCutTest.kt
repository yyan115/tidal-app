package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.PartInfo
import io.github.yyan115.opentune.core.RangedDownload
import io.github.yyan115.opentune.core.promptServer
import io.github.yyan115.opentune.data.PartialDownload
import io.github.yyan115.opentune.playback.AudioSources
import java.io.File
import java.io.IOException
import kotlin.random.Random
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A kill can cut the description of a part, which says what the part belongs to, while the
 * description is written. A song with such a description starts over, or goes on with the
 * description that it had before, and it never fails for good.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class PartDescriptionCutTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val info = PartInfo("LOSSLESS", 1_000)
    private val id = "401"
    private val file get() = File(app.filesDir, "downloads/${AudioSources.safeId(id)}.part.json")
    private val next get() = File(file.path + ".new")

    /** A song with a part and the description of that part. Returns the text of the description. */
    private fun kept(): Pair<PartialDownload, String> {
        val kept = PartialDownload(app, id)
        kept.part.writeText("half of a song")
        kept.describePart(info)
        return kept to file.readText()
    }

    // Fixes: Download failing for good after the app was stopped while saving the part of a song
    // Fixes the kind (table): Download failing for good after the app was stopped while saving the part of a song
    @Test fun aDescriptionThatWasCutWhileItWasWrittenIsNoDescription() {
        val (kept, whole) = kept()
        for (length in 0 until whole.length) {
            file.writeText(whole.take(length))
            assertNull("cut after $length of ${whole.length} signs", kept.partOf())
        }
        file.writeText(whole)
        assertEquals(info, kept.partOf())
    }

    // Fixes: Download failing for good after the app was stopped while saving the part of a song
    @Test fun aSongWhoseDescriptionWasCutStartsOverAndIsDownloaded() {
        val (kept, whole) = kept()
        file.writeText(whole.take(whole.length / 2))
        val song = Random(4).nextBytes(5_000)
        promptServer().use { server ->
            server.enqueue(MockResponse().setBody(Buffer().write(song)))
            server.start()
            val _ = RangedDownload(OkHttpClient()).fetch(
                server.url("/song.flac").toString(),
                kept.part,
                info.quality,
                kept.partOf(),
                kept::describePart,
                {},
                { false }
            ) { _, _ -> }
        }
        assertArrayEquals(song, kept.part.readBytes())
        assertEquals(PartInfo(info.quality, song.size.toLong()), kept.partOf())
    }

    @Test fun aNewDescriptionThatWasCutWhileItWasWrittenLeavesTheEarlierOne() {
        val (kept, whole) = kept()
        // The writer writes the new description under another name and moves it over the old one,
        // so a kill leaves the other name behind, cut.
        for (length in 0 until whole.length) {
            next.writeText(whole.take(length))
            assertEquals("cut after $length signs", info, kept.partOf())
        }
    }

    @Test fun aWriteOfTheDescriptionThatFailsLeavesTheEarlierOne() {
        val (kept, _) = kept()
        // A folder under the other name makes the write fail.
        assertFalse(next.exists())
        next.mkdir()
        assertThrows(IOException::class.java) { kept.describePart(PartInfo("HI_RES", 2_000)) }
        assertEquals(info, kept.partOf())
    }

    @Test fun aNewDescriptionReplacesTheEarlierOneAndLeavesNothingBehind() {
        val (kept, _) = kept()
        val newer = PartInfo("HI_RES", 2_000)
        kept.describePart(newer)
        assertEquals(newer, kept.partOf())
        assertFalse(next.exists())
        kept.dropPart()
        assertFalse(file.exists())
        assertFalse(next.exists())
    }
}
