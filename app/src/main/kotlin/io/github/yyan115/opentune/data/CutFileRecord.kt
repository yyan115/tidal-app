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
 * device, names it, so that the next download removes it and removes nothing else.
 */
class CutFileRecord(private val file: File) {
    /** A file in the folder [folder], the address of the folder that the listener picked. */
    data class Entry(val folder: String, val name: String)

    @Synchronized
    fun entries(): List<Entry> {
        if (!file.exists()) return emptyList()
        return file.readLines().mapNotNull { line ->
            line.split(SEPARATOR, limit = 2).takeIf { it.size == 2 }?.let { Entry(it[0], it[1]) }
        }
    }

    @Synchronized
    fun add(entry: Entry) = write((entries() - entry + entry).takeLast(LIMIT))

    @Synchronized
    fun remove(entry: Entry) = write(entries() - entry)

    // The new record replaces the old one in one step, so that a stop during the write keeps the
    // old one.
    private fun write(list: List<Entry>) {
        val next = File(file.path + ".new")
        next.writeText(list.joinToString("") { "${it.folder}$SEPARATOR${it.name}\n" })
        try {
            Files.move(
                next.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (error: IOException) {
            next.delete()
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
