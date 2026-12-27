package io.github.yyan115.opentune.data

import java.io.IOException
import java.io.OutputStream

/**
 * Passes everything on to [output] and keeps the error of a write in [failure]. A song that is read
 * and written in one step can end with an error of either side, and this tells them apart.
 */
class WatchedOutput(private val output: OutputStream) : OutputStream() {
    var failure: IOException? = null
        private set

    override fun write(byte: Int) = watch { output.write(byte) }

    override fun write(bytes: ByteArray, offset: Int, length: Int) =
        watch { output.write(bytes, offset, length) }

    override fun flush() = watch(output::flush)

    private inline fun watch(write: () -> Unit) = try {
        write()
    } catch (error: IOException) {
        failure = error
        throw error
    }
}
