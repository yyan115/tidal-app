package io.github.yyan115.opentune.playback

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorInput
import androidx.media3.extractor.ForwardingExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import io.github.yyan115.opentune.core.QuickTimeSamples

/**
 * The readers of song files. They are the ones of the player library, and the one for MP4 gets the
 * descriptions of samples in a file of QuickTime in the words that it knows, see
 * [QuickTimeSamples]. With [context], the one for fragmented MP4 finds the places of the segments
 * of a file of the device that has no index, so that the player can seek in it.
 */
@UnstableApi
class SongExtractors(private val context: Context? = null) :
    ForwardingExtractorsFactory(DefaultExtractorsFactory()) {
    override fun createExtractors(): Array<Extractor> =
        adapted(super.createExtractors(), address = null)

    override fun createExtractors(
        uri: Uri,
        responseHeaders: Map<String, List<String>>
    ): Array<Extractor> = adapted(super.createExtractors(uri, responseHeaders), uri)

    private fun adapted(readers: Array<Extractor>, address: Uri?): Array<Extractor> =
        Array(readers.size) {
            val reader = readers[it]
            when (reader.underlyingImplementation) {
                is Mp4Extractor -> QuickTimeExtractor(reader)
                is FragmentedMp4Extractor -> indexed(reader, address)
                else -> reader
            }
        }

    private fun indexed(reader: Extractor, address: Uri?): Extractor =
        if (context == null || address == null) {
            reader
        } else {
            IndexedExtractor(reader) { SegmentIndex.of(context, address) }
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
