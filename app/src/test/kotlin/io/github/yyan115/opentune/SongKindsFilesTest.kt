package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.PositionHolder
import androidx.media3.test.utils.FakeExtractorInput
import androidx.media3.test.utils.FakeExtractorOutput
import androidx.media3.test.utils.FakeTrackOutput
import io.github.yyan115.opentune.playback.SourceDepth
import java.io.EOFException
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The song files that the tests make are what their names say. The player library reads each one,
 * and the samples come out as they were put in.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SongKindsFilesTest {
    private fun readerOf(input: FakeExtractorInput): Extractor =
        DefaultExtractorsFactory().createExtractors().first {
            try {
                it.sniff(input)
            } catch (_: EOFException) {
                false
            } finally {
                input.resetPeekPosition()
            }
        }

    private fun track(kind: SongKind): FakeTrackOutput {
        val file = kind.file { File("src/androidTest/assets/$it").readBytes() }
        val input = FakeExtractorInput.Builder().setData(file).build()
        val output = FakeExtractorOutput()
        val reader = readerOf(input)
        reader.init(output)
        val position = PositionHolder()
        var result = Extractor.RESULT_CONTINUE
        while (result != Extractor.RESULT_END_OF_INPUT) {
            result = reader.read(input, position)
            if (result == Extractor.RESULT_SEEK) input.setPosition(position.position.toInt())
        }
        assertEquals("$kind: tracks", 1, output.numberOfTracks)
        return output.trackOutputs.valueAt(0)
    }

    @Test fun theReaderFindsTheSamplesThatWerePutIntoAFile() {
        for (kind in SongKinds.all.filter { it.readable }) {
            val track = track(kind)
            val format = checkNotNull(track.lastFormat)
            assertEquals("$kind: type", kind.codec ?: "audio/raw", format.sampleMimeType)
            val rate = SourceDepth.sampleRate(
                format.sampleMimeType,
                format.sampleRate,
                format.initializationData
            )
            assertEquals("$kind: rate", kind.rate, rate)
            // The two laws have eight bits for a sample, and the library names no depth for them.
            val bits = kind.bits.takeUnless { kind.codec.orEmpty().startsWith("audio/g711") }
            assertEquals("$kind: bits", bits, SourceDepth.bits(format))
            val pcm = kind.pcm ?: continue
            val samples = (0 until track.sampleCount).map(track::getSampleData)
                .fold(ByteArray(0), ByteArray::plus)
            val count = kind.rate * SongKinds.MILLIS / 1_000 * 2
            assertArrayEquals("$kind: samples", pcm.bytes(count, SongKinds::sample), samples)
        }
    }
}
