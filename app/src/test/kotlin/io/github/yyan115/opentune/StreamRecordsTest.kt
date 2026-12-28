package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.playback.AudioSources
import io.github.yyan115.opentune.playback.StreamRecord
import io.github.yyan115.opentune.playback.StreamRecords
import io.github.yyan115.opentune.playback.manifestAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The records of the streams that a player has forgotten, as they are written and read back. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class StreamRecordsTest {
    @get:Rule val folder = TemporaryFolder()
    private val records by lazy { StreamRecords({ folder.root.resolve("records") }, limit = 3) }

    private val parts = StreamRecord(
        manifestAddress("<MPD>Ein Lied für dich</MPD>"),
        "application/dash+xml",
        "FLAC 24-bit / 96 kHz",
        AudioSources.Gains(-7.5, 0.98, null, null)
    )
    private val oneFile =
        StreamRecord("https://audio.example.test/song.m4a?token=1", null, null, null)

    @Test fun aRecordIsReadAsItWasWritten() {
        records.keep("1", parts)
        records.keep("2", oneFile)
        assertEquals(parts, records.find("1"))
        assertEquals(oneFile, records.find("2"))
        assertNull(records.find("3"))
    }

    @Test fun onlyTheRecordsOfTheSongsWrittenLastStay() {
        repeat(5) { records.keep("$it", oneFile) }
        assertEquals(3, folder.root.resolve("records").list()?.size)
        assertEquals(oneFile, records.find("4"))
        records.clear()
        assertNull(records.find("4"))
    }
}
