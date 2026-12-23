package io.github.yyan115.opentune.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * The files that a download writes into a folder that the listener picked, while the song is not
 * complete. Such a file has a hidden name of its own and gets the name of the song only when it is
 * whole. If the app is stopped meanwhile, the file stays in the folder. This record, kept on the
 * device, names it, so that the next start or the next download removes it and removes nothing
 * else.
 */
class CutFileRecord(private val file: File) {
    /**
     * A file in the folder [folder], the address of the folder that the listener picked. [whole] is
     * there from the moment in which the file is about to get the name of its song.
     */
    data class Entry(val folder: String, val name: String, val whole: Whole? = null)

    /**
     * How a file is found again that has the name of its song and whose address was not noted yet.
     * The length and the time of the last change stay the same when a file gets another name. A
     * file of the length 0 was made under the name of its song and is still empty.
     */
    data class Whole(val name: String, val size: Long, val modified: Long) {
        /** Whether the file is this one. The provider may have added a number to its name. */
        fun isFile(name: String, size: Long, modified: Long): Boolean = size == this.size &&
            (size == 0L || modified == this.modified) &&
            name.startsWith(this.name.substringBeforeLast('.')) &&
            name.substringAfterLast('.') == this.name.substringAfterLast('.')
    }

    @Synchronized
    fun entries(): List<Entry> {
        if (!file.exists()) return emptyList()
        return file.readLines().mapNotNull { line ->
            val parts = line.split(SEPARATOR)
            when (parts.size) {
                2 -> Entry(parts[0], parts[1])
                5 -> Entry(parts[0], parts[1], wholeOf(parts))
                else -> null
            }
        }
    }

    private fun wholeOf(parts: List<String>): Whole? {
        val size = parts[3].toLongOrNull() ?: return null
        val modified = parts[4].toLongOrNull() ?: return null
        return Whole(parts[2], size, modified)
    }

    private fun lineOf(entry: Entry): String = listOfNotNull(
        entry.folder,
        entry.name,
        entry.whole?.name,
        entry.whole?.size,
        entry.whole?.modified
    ).joinToString(SEPARATOR.toString())

    // The name of a cut file is its own, so it alone tells the entries apart.
    private fun others(entry: Entry) = entries().filter { it.name != entry.name }

    /** Puts [entry] on record, in the place of what the record says about the file so far. */
    @Synchronized
    fun add(entry: Entry) = write((others(entry) + entry).takeLast(LIMIT))

    @Synchronized
    fun remove(entry: Entry) = write(others(entry))

    // The new record replaces the old one in one step, so that a stop during the write keeps the
    // old one.
    private fun write(list: List<Entry>) {
        val next = File(file.path + ".new")
        next.writeText(list.joinToString("") { lineOf(it) + "\n" })
        try {
            Files.move(
                next.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (error: IOException) {
            val _ = next.delete()
            throw error
        }
    }

    companion object {
        private const val SEPARATOR = '\t'

        /** A folder that is gone leaves its names behind, so the record keeps only the latest. */
        private const val LIMIT = 100

        /**
         * A new name for a file that is not complete. It starts with a dot, so that a scan of the
         * folder and a file manager do not show it as a song, and no other file has it.
         */
        fun temporaryName() = ".opentune-${UUID.randomUUID()}.part"
    }
}
