package io.github.yyan115.opentune.data

import android.content.Context
import android.net.Uri
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import io.github.yyan115.opentune.core.DocumentKey
import io.github.yyan115.opentune.core.DocumentLocation

/**
 * The place of a file that the picker names by a number, as under Audio, or by a path, as under
 * Downloads. A folder scan knows a file by its place, so that one file is one song however it was
 * picked.
 */
object MediaPlaces {
    const val MEDIA_DOCUMENTS = "com.android.providers.media.documents"
    const val DOWNLOADS = "com.android.providers.downloads.documents"
    private const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"
    private const val RAW_PATH = "raw:/storage/"
    private const val MAIN_PATH = "emulated/0/"

    /** The place of the file behind [uri], or null when it is no such address or cannot be told. */
    fun of(context: Context, uri: Uri): DocumentLocation? = when (uri.authority) {
        MEDIA_DOCUMENTS -> ofNumber(context, uri)
        DOWNLOADS -> ofPath(DocumentsContract.getDocumentId(uri))
        else -> null
    }

    /** The key of the file at [uri], which is the one of a folder scan where that can be told. */
    fun keyOf(context: Context, uri: Uri): String = of(context, uri)
        ?.let { "$EXTERNAL_STORAGE|${it.volume}:${it.segments.joinToString("/")}" }
        ?: DocumentKey.of(uri.toString())

    private fun ofPath(id: String): DocumentLocation? {
        if (!id.startsWith(RAW_PATH)) return null
        val path = id.removePrefix(RAW_PATH)
        val main = path.startsWith(MAIN_PATH)
        val rest = if (main) path.removePrefix(MAIN_PATH) else path.substringAfter('/')
        val volume = if (main) "primary" else path.substringBefore('/')
        return DocumentLocation(volume, rest.split('/').filter(String::isNotEmpty))
    }

    private fun ofNumber(context: Context, uri: Uri): DocumentLocation? = try {
        MediaStore.getMediaUri(context, uri)?.let { media ->
            context.contentResolver.query(
                media,
                arrayOf(
                    MediaStore.MediaColumns.VOLUME_NAME,
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    MediaStore.MediaColumns.DISPLAY_NAME
                ),
                null,
                null,
                null
            )?.use {
                if (it.moveToFirst()) {
                    DocumentKey.fromPath(
                        volume(context, it.getString(0).orEmpty()),
                        it.getString(1).orEmpty(),
                        it.getString(2).orEmpty()
                    )
                } else {
                    null
                }
            }
        }
    } catch (error: RuntimeException) {
        // The access to the file can be gone, and a provider of a phone can refuse the question.
        context.logLine(
            DebugLog.Category.APP,
            "place of a picked file not told: ${DebugLog.describe(error)}"
        )
        null
    }

    // The media store names a memory card by its number in small letters, and the storage provider
    // as the card has it.
    private fun volume(context: Context, name: String): String =
        if (name == MediaStore.VOLUME_EXTERNAL_PRIMARY) {
            "primary"
        } else {
            context.getSystemService(StorageManager::class.java).storageVolumes
                .mapNotNull { it.uuid }.firstOrNull { it.equals(name, ignoreCase = true) } ?: name
        }
}

/**
 * Version 0.8.5 and earlier knew a file that was picked under Audio by its number, and one under
 * Downloads by the address that names its path, so that a folder scan listed it a second time.
 * Each such record takes the key of the place of its file, and a second song of the file joins the
 * one that stays. A download of the file is joined by
 * [LibraryStore.mergeFilesIntoDownloads] after this. [queued] gives the songs of the saved queue.
 */
internal fun LibraryStore.joinFilesOfTheAudioList(context: Context, queued: () -> Set<String>) {
    // Read for the first pair of songs only, because a long queue takes a while.
    val held by lazy(queued)
    val records = recordsOf(MediaPlaces.MEDIA_DOCUMENTS) + recordsOf(MediaPlaces.DOWNLOADS)
    for ((key, trackId) in records) {
        val song = get(trackId) ?: continue
        val address = song.localUri?.let(Uri::parse) ?: continue
        val place = MediaPlaces.keyOf(context, address)
        if (place == key) continue
        atomically {
            val other = sourceFor(place)?.trackId?.takeIf { it != trackId }?.let(::get)
            if (other == null) {
                moveRecord(key, place)
            } else {
                // The song of the scan stays, unless the queue holds the picked one alone.
                val pickedStays = song.id in held && other.id !in held
                val (kept, gone) = if (pickedStays) song to other else other to song
                val into = mapOf(gone.id to kept.id)
                moveFiles(into)
                moveRecord(key, place)
                absorb(into)
                // The song has the address that the listener picked.
                save(song.copy(id = kept.id, addedAt = kept.addedAt))
            }
        }
    }
}
