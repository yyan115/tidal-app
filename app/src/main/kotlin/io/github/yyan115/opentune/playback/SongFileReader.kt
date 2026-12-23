package io.github.yyan115.opentune.playback

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.PlaceholderDataSource
import androidx.media3.exoplayer.source.BundledExtractorsAdapter
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import java.io.IOException

/** What the player finds in a song file: the [format] of the audio, and the length when known. */
@UnstableApi
class SongFormat(val format: Format, val durationMs: Long?) {
    /** The bits of a sample, for audio that keeps every one of them. */
    val bits: Int? get() = SourceDepth.bits(format)
    val sampleRate: Int? get() = SourceDepth.sampleRate(
        format.sampleMimeType,
        format.sampleRate,
        format.initializationData
    )

    /** Samples that are stored as they are have one bit rate. Not every file says it. */
    val bitrateKbps: Int? get() {
        val samples = format.sampleMimeType == MimeTypes.AUDIO_RAW && format.sampleRate > 0
        val told = if (samples) {
            Util.getPcmFrameSize(format.pcmEncoding, format.channelCount) * 8 * format.sampleRate
        } else {
            format.averageBitrate
        }
        return told.takeIf { it > 0 }?.let { it / 1_000 }
    }
}

/**
 * Reads a song file with the readers that the player uses, up to the point where the format of its
 * audio and its length are known. So the library says about a file what the player finds in it, on
 * every version of Android, and it takes no file that the player cannot read.
 */
@UnstableApi
class SongFileReader(private val context: Context) {
    /** Throws an [IOException] for a file without audio that the player can read. */
    fun read(uri: Uri): SongFormat {
        val found = Found()
        val reader = BundledExtractorsAdapter(SongExtractors())
        // The file is on the device, so an address of a server is refused.
        val source = DefaultDataSource.Factory(context, PlaceholderDataSource.FACTORY)
            .createDataSource()
        val next = PositionHolder()
        try {
            var result = Extractor.RESULT_SEEK
            var jumps = 0
            // A real file needs a few jumps, and a damaged one could ask for them without end.
            while (result == Extractor.RESULT_SEEK && !found.complete && jumps++ < MAX_JUMPS) {
                val start = next.position
                val left = source.open(DataSpec.Builder().setUri(uri).setPosition(start).build())
                val length = if (left == C.LENGTH_UNSET.toLong()) left else start + left
                reader.init(source, uri, emptyMap(), start, length, found)
                do {
                    result = reader.read(next)
                } while (result == Extractor.RESULT_CONTINUE && !found.complete)
                source.close()
            }
        } catch (failed: RuntimeException) {
            throw IOException("The file is damaged", failed)
        } catch (failed: OutOfMemoryError) {
            // A damaged file can name any size. The player ends such a song in the same way.
            throw IOException("The file asks for more memory than there is", failed)
        } finally {
            reader.release()
            source.close()
        }
        val format = found.audio.firstNotNullOfOrNull { it.format }
            ?: throw NoPlayableAudioException("The player finds no audio in this file")
        val duration = found.seekMap?.durationUs?.takeIf { it != C.TIME_UNSET }
        return SongFormat(format, duration?.let { it / 1_000 })
    }

    private companion object {
        const val MAX_JUMPS = 100
    }

    /** What the reader of a file has told so far. The audio itself is not kept. */
    private class Found : ExtractorOutput {
        private val tracks = LinkedHashMap<Int, Track>()
        private var ended = false
        var seekMap: SeekMap? = null
            private set
        val audio get() = tracks.values.filter { it.type == C.TRACK_TYPE_AUDIO }
        val complete get() = ended && seekMap != null && audio.all { it.format != null }

        override fun track(id: Int, type: Int): TrackOutput = tracks.getOrPut(id) { Track(type) }

        override fun endTracks() {
            ended = true
        }

        override fun seekMap(seekMap: SeekMap) {
            this.seekMap = seekMap
        }
    }

    private class Track(val type: Int) : ForwardingTrackOutput(DiscardingTrackOutput()) {
        var format: Format? = null
            private set

        override fun format(format: Format) {
            this.format = format
        }
    }
}
