package io.github.yyan115.opentune.core

import com.code_intelligence.jazzer.junit.FuzzTest

/**
 * The first bytes of a song file that the listener adds from the phone. The readers of the headers
 * give a format or nothing, and they declare no failure.
 */
class FuzzAudioHeaders {
    @FuzzTest fun flac(head: ByteArray?) = Reader.reading(head) { AudioHeaders.flac(it)?.label }

    @FuzzTest fun wav(head: ByteArray?) = Reader.reading(head) { AudioHeaders.wav(it)?.label }
}
