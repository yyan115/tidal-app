package io.github.yyan115.opentune.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Writes [text] into this file in one step. The text goes into [next] first and takes the place of
 * the old one after it reached the storage. So a stop of the app or an empty battery at any moment
 * leaves the old text or the new one, and never a part of one.
 */
internal fun File.writeWhole(text: String, next: File) {
    try {
        FileOutputStream(next).use { output ->
            output.write(text.toByteArray())
            output.fd.sync()
        }
        Files.move(
            next.toPath(),
            toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING
        )
    } catch (error: IOException) {
        val _ = next.delete()
        throw error
    }
}
