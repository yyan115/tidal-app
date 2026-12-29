package io.github.yyan115.opentune.playback

import androidx.media3.common.C

/** The decoder of the phone took the audio of a song and returned none of it. */
class SilentDecoderException(message: String = "The decoder returned no audio") : Exception(message)

/**
 * Finds a decoder that takes the audio of a song and returns nothing. A phone can say that it
 * decodes a format and have a decoder that knows only a part of it. The FLAC decoder of Android 10
 * leaves out every block that says that its samples have 32 bits. It reports no error, so the song
 * would go to its end in silence.
 */
internal class SilentDecoder {
    private var first = C.TIME_UNSET
    private var last = C.TIME_UNSET
    private var firstRound = 0L
    private var answered = false

    /** A decoder starts, or starts again at another place of the song. */
    fun started() {
        first = C.TIME_UNSET
        last = C.TIME_UNSET
        answered = false
    }

    /** The audio that the decoder got first since it started. */
    val from get() = first

    /** The decoder returned audio. Gives whether this is the first of it. */
    fun returned(): Boolean {
        val isFirst = !answered
        answered = true
        return isFirst
    }

    /**
     * The decoder gets the audio at [timeUs] in the [round] of the player. Gives whether it has got
     * so much without an answer that none will come. A working decoder holds a few blocks before it
     * returns the first one. The player takes its answers once in each round, and then hands it as
     * many blocks as it takes, so the blocks of the first round are not judged: the decoder had no
     * chance to answer for them, and those of a file with long blocks hold more than ten seconds.
     */
    fun isSilentAfter(timeUs: Long, round: Long): Boolean {
        if (first == C.TIME_UNSET) {
            first = timeUs
            firstRound = round
        }
        last = timeUs
        return !answered && round != firstRound && last - first > PATIENCE_US
    }

    /**
     * Whether the song ended without an answer. A place right before the end of a song can hold too
     * little audio for an answer.
     */
    fun isSilentAtTheEnd(): Boolean = !answered && first != C.TIME_UNSET && last - first >= REST_US

    private companion object {
        const val PATIENCE_US = 10_000_000L
        const val REST_US = 500_000L
    }
}
