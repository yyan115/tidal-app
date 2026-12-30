package io.github.yyan115.opentune.data

import android.content.Context
import android.net.Uri
import io.github.yyan115.opentune.core.DocumentKey
import io.github.yyan115.opentune.core.Track
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * A picture that lies in the folder of audio files. [modified] and [size] come from the document
 * provider, and they tell one picture from the one that replaced it at the same address.
 */
data class FolderCover(val uri: Uri, val modified: Long = 0, val size: Long = 0)

/**
 * The pictures of the artwork folder that files of the listener carry. A picture is written under
 * another name and renamed when it is whole, so that a stop of the app or a full storage leaves no
 * half of one, which would be shown for good.
 */
class CoverFiles(
    private val context: Context,
    // A test passes its own, to stop a write in its middle.
    private val writeBytes: (File, ByteArray) -> Unit = File::writeBytes
) {
    private val directory get() = File(context.filesDir, "artwork").apply { mkdirs() }

    /**
     * Stores a picture that sits inside a file. The name comes from the picture, so the files of
     * one album share one copy. A copy that an earlier version cut short is written again.
     */
    fun ofSong(bytes: ByteArray): String {
        val file = directory.resolve("embedded_${digest(bytes)}.jpg")
        synchronized(WRITING) {
            if (file.length() != bytes.size.toLong()) {
                write(file, bytes)
            } else {
                val _ = takeAgain(file)
            }
        }
        return Uri.fromFile(file).toString()
    }

    /**
     * The copy of the picture [cover], which the files of one folder share. Null when the picture
     * cannot be read or is too large. One that its provider calls too large is not opened.
     */
    fun ofFolder(cover: FolderCover): String? = runCatching {
        val file = directory.resolve(nameOf(cover))
        if (!takeAgain(file) && cover.size <= MAX_COVER_BYTES) {
            context.contentResolver.openInputStream(cover.uri)?.use { input ->
                val bytes = input.readBytes()
                if (bytes.size in 1..MAX_COVER_BYTES) write(file, bytes)
            }
        }
        if (file.exists()) Uri.fromFile(file).toString() else null
    }.onFailure {
        context.logFault(Fault.COVER_READ_FAILED, "cover file of a folder", it)
    }.getOrNull()

    /**
     * Whether [artwork], the picture that a song has, is none, or a copy of the picture of a folder
     * that is not [cover] as it is now.
     */
    fun isOutdated(artwork: String?, cover: FolderCover): Boolean {
        val file = artwork?.let { Uri.parse(it).path }?.let(::File) ?: return true
        return file.name.startsWith(OF_A_FOLDER) && file.name != nameOf(cover) &&
            !isEarlierCopy(file, cover)
    }

    // An earlier version named the copy after the address of the picture alone. It is the picture
    // as it is now while it has its size and is not older than it, so it stays, and the first scan
    // after an update writes no song anew.
    private fun isEarlierCopy(file: File, cover: FolderCover) =
        file.name == nameOf(DocumentKey.of(cover.uri.toString())) &&
            file.length() == cover.size && file.lastModified() >= cover.modified

    private fun nameOf(cover: FolderCover) =
        nameOf("${DocumentKey.of(cover.uri.toString())} ${cover.modified} ${cover.size}")

    private fun nameOf(which: String) = "$OF_A_FOLDER${digest(which.toByteArray())}.jpg"

    // A format call for each byte takes long on a phone, and a scan asks for many names.
    private fun digest(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHexString().take(24)

    // A copy that lies there counts as written now, so that the clean-up at the start of the app
    // leaves it to the import that takes it.
    private fun takeAgain(file: File) = synchronized(WRITING) {
        file.exists().also { there ->
            if (there) {
                val _ = file.setLastModified(System.currentTimeMillis())
            }
        }
    }

    // Two scans can write the same picture at the same time.
    private fun write(file: File, bytes: ByteArray) = synchronized(WRITING) {
        val part = File(file.parentFile, "${file.name}.part")
        try {
            writeBytes(part, bytes)
            if (!part.renameTo(file)) throw IOException("The picture could not be kept.")
        } finally {
            val _ = part.delete()
        }
    }

    companion object {
        private const val OF_A_FOLDER = "cover_"
        private const val MAX_COVER_BYTES = 8 * 1024 * 1024
        private val WRITING = Any()

        /** Deletes those of [files] that no import has written or taken since [time]. */
        fun deleteWrittenBefore(files: Collection<File>, time: Long) = synchronized(WRITING) {
            files.filter { it.lastModified() < time }.forEach(File::delete)
        }
    }
}

/**
 * The pictures of folders that a scan gives to the files that did not change. [before] notes the
 * pictures that the songs had after the scan before this one, and such a picture is not looked at
 * again while its date and size stay. [changed] names the new picture of each song, and the library
 * takes them together at the end of the scan.
 */
internal class ShownCovers(private val covers: CoverFiles, private val before: Set<String>) {
    // A picture is described, compared and copied once for all songs that share it.
    private inner class Picture(entry: TreeEntry, describe: () -> FolderCover) {
        val note = "${entry.documentId}|${entry.modified}|${entry.size}"
        val settled = note in before
        val cover by lazy(describe)
        val outdated = HashMap<String?, Boolean>()
        val copy by lazy { covers.ofFolder(cover) }
        var missing = false
    }

    private val pictures = HashMap<String, Picture>()
    val changed = LinkedHashMap<String, String>()

    /** The notes of the pictures that the songs of this scan have now. */
    val notes: Set<String>
        get() = pictures.values.filterNot { it.missing }.mapTo(HashSet()) { it.note }

    /** Takes note of [song], whose folder holds the picture [entry]. */
    fun show(entry: TreeEntry, song: Track, describe: () -> FolderCover) {
        val picture = pictures.getOrPut(entry.documentId) { Picture(entry, describe) }
        if (picture.settled) return
        val artwork = song.artwork
        if (picture.outdated.getOrPut(artwork) { covers.isOutdated(artwork, picture.cover) }) {
            val copy = picture.copy
            if (copy == null) picture.missing = true else changed[song.id] = copy
        }
    }
}
