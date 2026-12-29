package io.github.yyan115.opentune.playback

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.extractor.ChunkIndex
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import io.github.yyan115.opentune.core.Mp4Fragments
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream

/**
 * A fragmented MP4 without an index, such as a download of AAC of version 0.8.5 or earlier, names
 * no place to seek to, so the player cannot seek in it. [index] gives the places of its segments,
 * or null when the file cannot be read for them.
 *
 * A file that was cut ends in the middle of a segment. It ends the song there, as a cut FLAC file
 * does. The player reads the whole of a short file ahead, and an error from its end would stop the
 * song at the first seek.
 */
@UnstableApi
internal class IndexedExtractor(reader: Extractor, private val index: () -> SeekMap?) :
    ForwardingExtractor(reader) {
    /** Whether the player seeks by the places that [index] found. */
    private var indexed = false

    override fun init(output: ExtractorOutput) = super.init(
        object : ExtractorOutput by output {
            override fun seekMap(seekMap: SeekMap) {
                val found = if (seekMap.isSeekable) null else index()
                indexed = found != null
                output.seekMap(found ?: seekMap)
            }
        }
    )

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = try {
        super.read(input, seekPosition)
    } catch (cut: EOFException) {
        //noinspection SilentCatch: a file that was cut ends the song there
        if (!indexed) throw cut
        Extractor.RESULT_END_OF_INPUT
    }
}

/** Reads where the segments lie in the files of the device, from box to box. */
@UnstableApi
internal object SegmentIndex {
    /**
     * The places of the segments of the file at [address]. Null for an address that is no file of
     * the device, for a file that can only be read from its start, and for one that is no
     * fragmented MP4 of one track of sound.
     */
    fun of(context: Context, address: Uri): SeekMap? = try {
        open(context, address)?.use { Mp4Fragments.read(it.buffered()) }?.let(::seekMap)
    } catch (_: IOException) {
        //noinspection SilentCatch: the player reads the file without the places and reports faults
        null
    } catch (_: RuntimeException) {
        //noinspection SilentCatch: a provider of files can fail in any way, and the player reports it
        null
    }

    private fun open(context: Context, address: Uri): InputStream? {
        if (Util.isLocalFileUri(address)) {
            return address.path?.let { FileInputStream(File(it)) }
        }
        if (!SongDataSource.isFile(address)) return null
        val file = context.contentResolver.openAssetFileDescriptor(address, "r") ?: return null
        // A pipe has no size. It would have to be read as a whole.
        if (file.parcelFileDescriptor.statSize < 0) {
            file.close()
            return null
        }
        return file.createInputStream()
    }

    private fun seekMap(index: Mp4Fragments.Index): SeekMap {
        val segments = index.segments
        val offsets = LongArray(segments.size)
        var place = index.firstByte
        segments.forEachIndexed { at, segment ->
            offsets[at] = place
            place += segment.size
        }
        fun micros(time: Long) =
            Util.scaleLargeTimestamp(time, C.MICROS_PER_SECOND, index.timescale)
        val times = LongArray(segments.size) { micros(segments[it].start) }
        val end = segments.last().let { micros(it.start + it.duration) }
        return ChunkIndex(
            IntArray(segments.size) {
                segments[it].size.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            },
            offsets,
            LongArray(segments.size) { (times.getOrNull(it + 1) ?: end) - times[it] },
            times
        )
    }
}
