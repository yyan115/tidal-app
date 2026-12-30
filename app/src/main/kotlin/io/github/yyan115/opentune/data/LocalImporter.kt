package io.github.yyan115.opentune.data

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.AudioFormatInfo
import io.github.yyan115.opentune.core.AudioHeaders
import io.github.yyan115.opentune.core.BackupBounds
import io.github.yyan115.opentune.core.DEVICE_ID_PREFIX
import io.github.yyan115.opentune.core.DocumentKey
import io.github.yyan115.opentune.core.SameFile
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.SongFileReader
import io.github.yyan115.opentune.playback.SongFormat
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Ends a scan whose folder was removed while one of its files was read. */
private class FolderRemoved : CancellationException("The folder was removed.")

/**
 * Reads audio files from the device into the library. A file is known by its document, so it is
 * never stored twice.
 */
@UnstableApi
class LocalImporter(
    private val context: Context,
    private val library: LibraryStore,
    // A test passes its own, to hold a reading at the moment at which it picks its song.
    private val waiting: (size: Long) -> List<Track> = library::missingSongs
) {
    private val reader = SongFileReader(context)

    /**
     * Adds a file, or reads it again when it changed. [modified] and [size] come from the document
     * provider. [cover] is a picture in the folder of the file. It stands in for artwork that the
     * file does not carry. A file that the listener [direct]ly added stays in the library when the
     * folder that holds it is removed. The scan of a [folder] names it, so that the song is of
     * that folder from the moment in which it is stored.
     */
    suspend fun import(
        uri: Uri,
        modified: Long = 0,
        size: Long = 0,
        cover: Uri? = null,
        direct: Boolean = false,
        folder: String? = null
    ): Track = withContext(Dispatchers.IO) {
        val key = keyOf(uri)
        // A file that a download became is a track already. Every route, a folder scan and a file
        // that the listener adds by hand, returns that track and adds nothing, so the same song is
        // never listed twice.
        library.downloadTrackIdFor(key)?.let { id ->
            library.get(id)?.let { return@withContext it }
        }
        val known = library.sourceFor(key)
        val id = known?.trackId ?: freeId(key)
        val previous = library.get(id)
        val address = address(uri, direct, known, previous)
        val (name, bytes) = context.contentResolver.nameAndSize(uri) ?: (null to 0L)
        val filename = name ?: context.getString(R.string.import_default_title)
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            // Android gives no length for a file whose kind of audio it does not know.
            val told = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION
            )?.toLongOrNull()?.takeIf { it > 0 }
            val (head, song) = read(uri, lengthKnown = told != null)
            val duration = told ?: song?.durationMs ?: 0
            val header = AudioHeaders.flac(head) ?: AudioHeaders.wav(head)
            val format = header
                ?.copy(bitrateKbps = averageKbps(size, duration))
                ?: formatOf(checkNotNull(song), retriever, size, duration)
            val art =
                retriever.embeddedPicture?.let(::storeEmbeddedCover) ?: cover?.let(::copyCover)
            val read = Track(
                id,
                retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_TITLE
                )?.takeIf(String::isNotBlank)
                    ?: filename.substringBeforeLast('.'),
                retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_ARTIST
                )?.takeIf(String::isNotBlank)
                    ?: retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST
                    )?.takeIf(String::isNotBlank)
                    ?: context.getString(R.string.import_unknown_artist),
                album = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_ALBUM
                ).orEmpty(),
                artwork = art ?: previous?.artwork?.takeIf {
                    File(Uri.parse(it).path.orEmpty()).exists()
                },
                durationMs = duration, localUri = address.toString(),
                quality = format.label.ifBlank { null },
                addedAt = previous?.addedAt ?: System.currentTimeMillis(),
                trackNumber = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER
                )?.substringBefore('/')?.trim()?.toIntOrNull()
                    ?: 0,
                discNumber = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER
                )?.substringBefore('/')?.trim()?.toIntOrNull()
                    ?: 0,
                albumArtist = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST
                )?.trim().orEmpty(),
                fileName = name.orEmpty(),
                fileSize = if (size > 0) size else bytes
            )
            val source =
                LocalSource(key, id, modified, size, VERSION, direct || known?.direct == true)
            store(read, source, folder)
        } finally {
            retriever.release()
        }
    }

    /**
     * Stores the song that was [read] from a file, and the record [source] of the file. A file
     * that is new to the library can be the one that a restored song waits for. It then takes the
     * place of that song in its playlists and in the history. Files are read side by side, as by
     * the scans of two folders, so each one picks its song and is stored before the next one does.
     */
    private fun store(read: Track, source: LocalSource, folder: String?): Track =
        synchronized(library.filing) {
            // A file can carry a tag that is longer than the library can read.
            val bounded = BackupBounds.track(read)
            // Another reading of this document can have ended since this one began.
            val id = library.sourceFor(source.key)?.trackId ?: freeId(source.key)
            val stored = library.get(id)
            val waited =
                if (stored == null) SameFile.pick(bounded, waiting(bounded.fileSize)) else null
            val song = waited?.let { bounded.copy(id = it.id, addedAt = it.addedAt) }
                ?: bounded.copy(id = id, addedAt = stored?.addedAt ?: bounded.addedAt)
            // The song and the record of its file are stored together.
            library.atomically {
                if (folder != null) {
                    // A folder that was removed while its file was read takes no song.
                    if (!library.hasFolder(folder)) throw FolderRemoved()
                    library.addToFolder(folder, song.id)
                }
                library.save(song)
                library.recordSource(source.copy(trackId = song.id))
            }
            song
        }

    /**
     * The id for a file that has no record under [key]. A renamed file keeps the id that was made
     * from its old place, so a new file at that place takes another one.
     */
    fun freeId(key: String): String = (0..Int.MAX_VALUE).asSequence()
        // A record holds each id that is taken, so one of the first numbers is free. No name of a
        // file holds the character 0, so no file has a key that ends this way.
        .map { idFor(if (it == 0) key else "$key${Char(0)}$it") }
        .first { !library.holdsAnotherFile(it, key) }

    /** A file that was added by hand keeps its own address when a scan finds it again. */
    private fun address(uri: Uri, direct: Boolean, known: LocalSource?, previous: Track?): Uri {
        val kept = previous?.localUri.takeIf { !direct && known?.direct == true }
        return kept?.let(Uri::parse) ?: uri
    }

    /** The key of the file at [uri], see [MediaPlaces]. */
    fun keyOf(uri: Uri): String = MediaPlaces.keyOf(context, uri)

    /**
     * Whether the player cannot read the file at [uri] for as long as the file stays as it is. A
     * file that cannot be opened now, such as one on a card that is away, is not refused.
     */
    fun refuses(uri: Uri): Boolean = try {
        val _ = reader.read(uri)
        false
    } catch (error: IOException) {
        //noinspection SilentCatch: the import that failed before this question wrote the failure to the log
        error is ParserException || error is EOFException
    }

    /**
     * The codec, the bit depth, the sample rate and the bit rate of a file. A value that the file
     * does not tell stays empty.
     */
    private fun formatOf(
        song: SongFormat,
        retriever: MediaMetadataRetriever,
        size: Long,
        durationMs: Long
    ): AudioFormatInfo {
        // Android gives the bit rate of the first block of an MP3 file, which can differ from that
        // of the song, so the reader of the player is asked first.
        val bitrate = song.bitrateKbps ?: retriever.extractMetadata(
            MediaMetadataRetriever.METADATA_KEY_BITRATE
        )?.toIntOrNull()?.let { it / 1000 } ?: averageKbps(size, durationMs)
        val codec = codecName(song.format.sampleMimeType.orEmpty())
        return AudioFormatInfo(codec, song.bits, song.sampleRate, bitrate)
    }

    private fun averageKbps(size: Long, durationMs: Long): Int? = if (size > 0 && durationMs > 0) {
        (size * 8 / durationMs).toInt()
    } else {
        null
    }

    /**
     * The first bytes of the file and what the player finds in it. The start of a FLAC file tells
     * its format, and the player reads every FLAC file, so the player is not asked for one.
     */
    private fun read(uri: Uri, lengthKnown: Boolean): Pair<ByteArray, SongFormat?> {
        var head = ByteArray(0)
        val song = reader.read(uri, lengthKnown) { start ->
            head = start
            AudioHeaders.flac(start) != null
        }
        return head to song
    }

    /**
     * Stores a picture that sits inside a file. The name comes from the picture, so the files of
     * one album share one copy.
     */
    private fun storeEmbeddedCover(bytes: ByteArray): String {
        val name = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            "%02x".format(it)
        }.take(24)
        val file = File(context.filesDir, "artwork").apply {
            mkdirs()
        }.resolve("embedded_$name.jpg")
        if (!file.exists()) file.writeBytes(bytes)
        return Uri.fromFile(file).toString()
    }

    /**
     * Copies a cover picture next to the artwork of other files. Files of one folder share one
     * copy.
     */
    private fun copyCover(cover: Uri): String? = runCatching {
        val directory = File(context.filesDir, "artwork").apply { mkdirs() }
        val name = MessageDigest.getInstance(
            "SHA-256"
        ).digest(DocumentKey.of(cover.toString()).toByteArray()).joinToString("") {
            "%02x".format(it)
        }.take(24)
        val file = directory.resolve("cover_$name.jpg")
        if (!file.exists()) {
            context.contentResolver.openInputStream(cover)?.use { input ->
                val bytes = input.readBytes()
                if (bytes.size in 1..MAX_COVER_BYTES) file.writeBytes(bytes)
            }
        }
        if (file.exists()) Uri.fromFile(file).toString() else null
    }.onFailure {
        context.logFault(Fault.COVER_READ_FAILED, "cover file of a folder", it)
    }.getOrNull()

    companion object {
        /**
         * Raise this when the importer reads more from a file, so that the next scan reads every
         * file again. 2 reads the disc and the album artist. 3 reads the format with the reader of
         * the player.
         */
        const val VERSION = 3
        private const val MAX_COVER_BYTES = 8 * 1024 * 1024

        /** The library id of a file. The same document always gives the same id. */
        fun idFor(key: String): String = DEVICE_ID_PREFIX +
            MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") {
                "%02x".format(it)
            }.take(24)

        fun codecName(mime: String): String = when (mime.lowercase().substringBefore(';')) {
            "audio/flac", "audio/x-flac" -> "FLAC"

            "audio/mpeg", "audio/mp3", "audio/mpeg3" -> "MP3"

            "audio/mp4a-latm",
            "audio/aac",
            "audio/aacp",
            "audio/mp4",
            "audio/x-m4a",
            "audio/m4a" -> "AAC"

            "audio/alac" -> "ALAC"

            // Samples that are stored as they are.
            "audio/raw" -> "PCM"

            "audio/g711-alaw", "audio/g711-mlaw" -> "G.711"

            "audio/mpeg-l1" -> "MP1"

            "audio/mpeg-l2" -> "MP2"

            "audio/3gpp", "audio/amr" -> "AMR"

            "audio/true-hd" -> "TrueHD"

            "audio/vnd.dts", "audio/vnd.dts.hd", "audio/vnd.dts.uhd" -> "DTS"

            "audio/vorbis", "audio/ogg", "audio/x-vorbis" -> "Vorbis"

            "audio/opus" -> "Opus"

            "audio/wav", "audio/x-wav", "audio/vnd.wave" -> "WAV"

            "audio/aiff", "audio/x-aiff" -> "AIFF"

            "audio/x-ms-wma", "audio/wma" -> "WMA"

            "audio/ape", "audio/x-ape" -> "APE"

            "audio/x-wavpack" -> "WavPack"

            "" -> ""

            else -> mime.substringAfter('/').substringAfter("x-").uppercase()
        }
    }
}
