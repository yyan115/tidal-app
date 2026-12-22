package io.github.yyan115.opentune.playback

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorInput
import androidx.media3.extractor.ForwardingExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.mp4.Mp4Extractor
import io.github.yyan115.opentune.core.QuickTimeSamples

/**
 * The readers of song files. They are the ones of the player library, and the one for MP4 gets the
 * descriptions of samples in a file of QuickTime in the words that it knows, see
 * [QuickTimeSamples].
 */
@UnstableApi
class SongExtractors : ForwardingExtractorsFactory(DefaultExtractorsFactory()) {
    override fun createExtractors(): Array<Extractor> = withQuickTime(super.createExtractors())

    override fun createExtractors(
        uri: Uri,
        responseHeaders: Map<String, List<String>>
    ): Array<Extractor> = withQuickTime(super.createExtractors(uri, responseHeaders))

    private fun withQuickTime(readers: Array<Extractor>): Array<Extractor> = Array(readers.size) {
        val reader = readers[it]
        if (reader.underlyingImplementation is Mp4Extractor) QuickTimeExtractor(reader) else reader
    }
}

@UnstableApi
private class QuickTimeExtractor(mp4: Extractor) : ForwardingExtractor(mp4) {
    private var read: ExtractorInput? = null
    private var translated: ExtractorInput? = null

    // The player hands over the same input until it opens the file at another place.
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (input !== read) {
            read = input
            translated = TranslatedInput(input)
        }
        return super.read(checkNotNull(translated), seekPosition)
    }
}

/**
 * Changes the box stsd when the reader has taken it. The reader keeps a box in one piece, with its
 * size and its name in front.
 */
@UnstableApi
private class TranslatedInput(input: ExtractorInput) : ForwardingExtractorInput(input) {
    override fun readFully(target: ByteArray, offset: Int, length: Int) {
        super.readFully(target, offset, length)
        if (offset == BOX_HEADER && String(target, 4, 4, Charsets.ISO_8859_1) == "stsd") {
            QuickTimeSamples.translate(target, offset, offset + length)
        }
    }

    private companion object {
        const val BOX_HEADER = 8
    }
}
