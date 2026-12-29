package io.github.yyan115.opentune.core

import com.code_intelligence.jazzer.junit.FuzzTest
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Fragmented MP4 files of the phone, and the files of a download that become one. The readers give
 * nothing for what makes no sense to them, and the copy declares an IOException.
 */
class FuzzMp4Fragments {
    @FuzzTest fun file(data: ByteArray?) = Reader.reading(data) {
        Mp4Fragments.read(it.inputStream())
    }

    @FuzzTest fun segment(data: ByteArray?) = Reader.reading(data, IOException::class) {
        val track = Mp4Fragments.Track(1, 44_100, 1_024)
        val _ = Mp4Fragments.segment(track, it.inputStream())
        val _ = Mp4Fragments.track(it.inputStream())
        Mp4Fragments.copyWithoutIndex(it.inputStream(), ByteArrayOutputStream())
    }
}
