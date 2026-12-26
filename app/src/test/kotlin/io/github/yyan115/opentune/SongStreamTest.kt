package io.github.yyan115.opentune

import androidx.media3.extractor.Extractor
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.test.utils.FakeExtractorInput
import androidx.media3.test.utils.FakeExtractorOutput
import androidx.media3.test.utils.FakeTrackOutput
import io.github.yyan115.opentune.playback.SourceDepth
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The FLAC songs that a test makes itself, cut into the files of a stream, are read by the
 * extractor that the player uses. Each frame comes out as it stands in the file, also the last one,
 * which is shorter, and the depth and the rate are the ones of the song.
 */
@RunWith(RobolectricTestRunner::class)
class SongStreamTest {
    private fun extracted(stream: FlacStream): FakeTrackOutput {
        val files = stream.segments.fold(stream.initialization, ByteArray::plus)
        val input = FakeExtractorInput.Builder().setData(files).build()
        val output = FakeExtractorOutput()
        val extractor = FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED)
        extractor.init(output)
        val position = PositionHolder()
        while (extractor.read(input, position) == Extractor.RESULT_CONTINUE) {
            // The extractor reads on until the end of the data.
        }
        return output.trackOutputs.valueAt(0)
    }

    @Test fun aStreamOfAnyDepthAndRateHoldsEveryFrameOfTheSong() {
        for (bits in listOf(16, 24)) {
            for (rate in listOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000)) {
                val name = "$bits bits at $rate Hz"
                val song = KnownSong.madeUp(name, bits, rate, 10_000, seed = 1)
                val file = SongFiles.flac(bits, rate, song.frames, song.sample)
                val stream = FlacStream(file)
                assertEquals(name, listOf(4_096, 4_096, 1_808), stream.frames.map { it.samples })
                val track = extracted(stream)
                assertEquals(name, 3, track.sampleCount)
                stream.frames.forEachIndexed { index, frame ->
                    val part = file.copyOfRange(frame.offset, frame.offset + frame.size)
                    assertEquals(name, part.toList(), track.getSampleData(index).toList())
                    val time = index * 4_096 * 1_000_000L / rate
                    assertEquals(name, time, track.getSampleTimeUs(index))
                }
                val format = checkNotNull(track.lastFormat)
                assertEquals(name, bits, SourceDepth.bits(format))
                val found = SourceDepth.sampleRate(
                    format.sampleMimeType,
                    format.sampleRate,
                    format.initializationData
                )
                assertEquals(name, rate, found)
            }
        }
    }
}
