package io.github.yyan115.opentune.playback

import androidx.media3.common.C

/** The decoder of the phone took the audio of a song and returned none of it. */
class SilentDecoderException(message: String = "The decoder returned no audio") : Exception(message)

/**
 * Finds a decoder that takes the audio of a song and returns nothing, from its start or from a
 * place in it on. A phone can say that it decodes a format and have a decoder that knows only a
 * part of it. The FLAC decoder of Android 10 leaves out every block that says that its samples have
 * 32 bits. It reports no error, so the song would go to its end in silence. The FLAC decoders of
 * Android also return nothing from a damaged block on.
 */
internal class SilentDecoder {
    private var first = C.TIME_UNSET
    private var last = C.TIME_UNSET
    private var firstRound = 0L
    private var answered = false

    /** The first audio of the song whose audio the decoder gets. */
    private var songFrom = C.TIME_UNSET

    /** The audio of the answer that came last. */
    private var heard = C.TIME_UNSET

    /** When the decoder took or returned audio last, on the clock of the player. */
    var movedAtMs = 0L

    /**
     * Whether the output has yet to take an answer. The decoder cannot go on then, so its silence
     * says nothing.
     */
    var waits = false

    /** A decoder starts, or starts again at another place of the song. */
    fun started() {
        first = C.TIME_UNSET
        last = C.TIME_UNSET
        answered = false
        heard = C.TIME_UNSET
        waits = false
        anotherSong()
    }

    /** The audio that follows is of another song, and the decoder goes on without a new start. */
    fun anotherSong() {
        songFrom = C.TIME_UNSET
    }

    /** The audio that the decoder got first since it started. */
    val from get() = first

    /** The decoder returned the audio at [atUs]. Gives whether this is the first of it. */
    fun returned(atUs: Long = C.TIME_UNSET): Boolean {
        val isFirst = !answered
        answered = true
        heard = atUs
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
        if (songFrom == C.TIME_UNSET) songFrom = timeUs
        last = timeUs
        return !answered && round != firstRound && last - first > PATIENCE_US
    }

    /**
     * Whether the song ended without an answer, or without one for a long part at its end. A place
     * right before the end of a song can hold too little audio for an answer.
     */
    fun isSilentAtTheEnd(): Boolean =
        if (answered) stopped() else first != C.TIME_UNSET && last - first >= REST_US

    /**
     * Whether a decoder that answered has stopped in the song: it took a long part of it and
     * returned none of that, and has done nothing for a while at [nowMs]. The player reads the next
     * song once less than ten seconds of this one are left, so it never gets to the end of a song
     * that stands at a damaged part before that.
     */
    fun hasStopped(nowMs: Long): Boolean = answered && nowMs - movedAtMs >= STILL_MS && stopped()

    /**
     * Whether the decoder answered for this song, and then for none of its last [TAIL_US]. A stream
     * that needs no decoder gives a decoder no audio of its own, so it is never judged.
     */
    private fun stopped() = !waits && songFrom != C.TIME_UNSET && heard != C.TIME_UNSET &&
        heard >= songFrom && last - heard > TAIL_US

    private companion object {
        const val PATIENCE_US = 10_000_000L
        const val REST_US = 500_000L

        /** A block can start a little before the last ten seconds of its song. */
        const val TAIL_US = 9_500_000L

        /** A decoder that works answers long before this, and the app waits five seconds. */
        const val STILL_MS = 2_000L
    }
}
