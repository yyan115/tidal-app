package io.github.yyan115.opentune

import androidx.media3.extractor.Extractor
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.test.utils.FakeExtractorInput
import androidx.media3.test.utils.FakeExtractorOutput
import androidx.media3.test.utils.FakeTrackOutput

/** What the extractor of the player reads from the [files] of a stream, one after the other. */
fun readStream(vararg files: ByteArray): FakeTrackOutput {
    val input = FakeExtractorInput.Builder().setData(files.reduce(ByteArray::plus)).build()
    val output = FakeExtractorOutput()
    val extractor = FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED)
    extractor.init(output)
    val position = PositionHolder()
    while (extractor.read(input, position) == Extractor.RESULT_CONTINUE) {
        // The extractor reads on until the end of the data.
    }
    return output.trackOutputs.valueAt(0)
}
