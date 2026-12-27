package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.PositionHolder
import androidx.media3.test.utils.FakeExtractorInput
import androidx.media3.test.utils.FakeExtractorOutput
import androidx.media3.test.utils.FakeTrackOutput
import io.github.yyan115.opentune.playback.SongExtractors
import io.github.yyan115.opentune.playback.SourceDepth
import java.io.EOFException
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The song files that the tests make are what their names say, and the readers of the player find
 * the samples in them as they were put in.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SongKindsFilesTest {
    private fun readerOf(input: FakeExtractorInput): Extractor =
        SongExtractors().createExtractors().first {
            try {
                it.sniff(input)
            } catch (_: EOFException) {
                false
            } finally {
                input.resetPeekPosition()
            }
        }

    private fun tracks(kind: SongKind): List<FakeTrackOutput> {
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
        return (0 until output.numberOfTracks).map(output.trackOutputs::valueAt)
    }

    // Fixes: Some M4A files with uncompressed audio of more than 16 bits not playing
    // Fixes the kind (table): Some M4A files with uncompressed audio of more than 16 bits not playing
    @Test fun theReaderFindsTheSamplesThatWerePutIntoAFile() {
        for (kind in SongKinds.all.filter { it.readable }) {
            val track = tracks(kind).single()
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

    /** A test may change the bytes that it gets, and the next one still gets the whole file. */
    @Test fun eachCallerGetsACopyOfAFileOfItsOwn() {
        val kind = SongKinds.all.first { it.pcm != null }
        val asset = { name: String -> File("src/androidTest/assets/$name").readBytes() }
        val first = kind.file(asset)
        val whole = first.copyOf()
        first.fill(0)
        assertArrayEquals(whole, kind.file(asset))
    }

    /** A description that the player library would read as another one gives no track. */
    // Fixes: Noise when playing some M4A files with uncompressed 8-bit audio
    // Fixes the kind (table): Noise when playing some M4A files with uncompressed 8-bit audio
    @Test fun theReaderFindsNothingInAFileOfQuickTimeThatItWouldPlayWrongly() {
        val unknown = SongKinds.quickTime.filterNot { it.readable }
        assertEquals("Kinds of 8 bits", 4, unknown.count { it.bits == 8 })
        assertEquals(emptyList<SongKind>(), unknown.filter { tracks(it).isNotEmpty() })
    }
}
