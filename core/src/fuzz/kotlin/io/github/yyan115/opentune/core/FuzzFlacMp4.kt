package io.github.yyan115.opentune.core

import com.code_intelligence.jazzer.junit.FuzzTest
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * The files that the download of a song fetches from the service, which the app writes as a FLAC
 * file. The readers declare an IOException for a file that cannot be used.
 */
class FuzzFlacMp4 {
    /**
     * The first byte chooses whether the header gets tags and a cover picture. The other bytes are
     * the initialization segment.
     */
    @FuzzTest fun flacHeader(data: ByteArray?) = Reader.reading(data, IOException::class) {
        if (it.isEmpty()) return@reading null
        val tags = if (it[0].toInt() and 1 != 0) mapOf("TITLE" to "Song") else emptyMap()
        val picture = if (it[0].toInt() and 2 != 0) {
            FlacMp4.Picture("image/jpeg", ByteArray(10))
        } else {
            null
        }
        FlacMp4.flacHeader(it.copyOfRange(1, it.size), tags, picture)
    }

    @FuzzTest fun segment(data: ByteArray?) = Reader.reading(data, IOException::class) {
        FlacMp4.copyFrames(it.inputStream(), ByteArrayOutputStream())
    }
}
