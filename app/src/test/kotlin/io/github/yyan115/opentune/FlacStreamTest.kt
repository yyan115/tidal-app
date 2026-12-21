package io.github.yyan115.opentune

import androidx.media3.extractor.Extractor
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.test.utils.FakeExtractorInput
import androidx.media3.test.utils.FakeExtractorOutput
import androidx.media3.test.utils.FakeTrackOutput
import io.github.yyan115.opentune.playback.SourceDepth
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The files of a stream for the long play run are read by the extractor that the player uses, so a
 * song of the fake service reaches the decoder as a real one does.
 */
@RunWith(RobolectricTestRunner::class)
class FlacStreamTest {
    private val flac = File("src/androidTest/assets/night-walk.flac").readBytes()
    private val stream = FlacStream(flac)

    private fun extracted(vararg files: ByteArray): FakeTrackOutput {
        val extractor = FragmentedMp4Extractor()
        val output = FakeExtractorOutput()
        extractor.init(output)
        val input = FakeExtractorInput.Builder().setData(files.reduce(ByteArray::plus)).build()
        val position = PositionHolder()
        while (extractor.read(input, position) == Extractor.RESULT_CONTINUE) {
            // The extractor reads on until the end of the data.
        }
        return output.trackOutputs.valueAt(0)
    }

    @Test fun theFramesTileTheAudioOfTheFileAndHoldItsSamples() {
        assertEquals(96_000, stream.sampleRate)
        assertEquals(24, stream.bitsPerSample)
        assertEquals(30.0, stream.seconds, 0.0)
        val frames = stream.frames
        frames.zipWithNext().forEach { (before, after) ->
            assertEquals(before.offset + before.size, after.offset)
        }
        assertEquals(flac.size, frames.last().offset + frames.last().size)
        assertEquals(stream.totalSamples, frames.sumOf { it.samples.toLong() })
    }

    @Test fun theExtractorOfThePlayerReadsEveryFrameAsASampleWithItsTime() {
        val track = extracted(stream.initialization, *stream.segments.toTypedArray())
        assertEquals(stream.frames.size, track.sampleCount)
        val format = checkNotNull(track.lastFormat)
        assertEquals("audio/flac", format.sampleMimeType)
        assertEquals(1, format.channelCount)
        // As in a stream of TIDAL, the container holds no rate above 65,535, and the STREAMINFO
        // block has the real one, which the app reads from there.
        val data = format.initializationData
        val rate = SourceDepth.sampleRate(format.sampleMimeType, format.sampleRate, data)
        assertEquals(96_000, rate)
        assertEquals(24, SourceDepth.bits(format))
        val times = (0 until track.sampleCount).map(track::getSampleTimeUs)
        assertEquals(0L, times.first())
        assertTrue(times.zipWithNext().all { (before, after) -> after > before })
        val lastSamples = stream.frames.last().samples
        assertEquals(
            (stream.totalSamples - lastSamples) * 1_000_000L / stream.sampleRate,
            times.last()
        )
    }

    @Test fun theSecondSegmentStartsWhereTheFirstOneEnds() {
        val track = extracted(stream.initialization, stream.segments[1])
        val expected = stream.segmentSamples * 1_000_000L / stream.sampleRate
        assertEquals(expected, track.getSampleTimeUs(0))
    }

    @Test fun theManifestGivesTheLengthOfTheFileAndTheNamesOfTheFiles() {
        val manifest = stream.manifest("http://localhost:1/audio/")
        assertTrue(manifest, "mediaPresentationDuration=\"PT30.000S\"" in manifest)
        assertTrue(
            manifest,
            "timescale=\"96000\" duration=\"${stream.segmentSamples}\"" in manifest
        )
        assertTrue(manifest, "<BaseURL>http://localhost:1/audio/</BaseURL>" in manifest)
        assertEquals(setOf("init.mp4", "seg1.m4s", "seg2.m4s"), stream.files().keys)
    }

    @Test(expected = IllegalArgumentException::class)
    fun aFileThatIsNoFlacFileIsRefused() {
        FlacStream(ByteArray(100))
    }
}
