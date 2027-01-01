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
    private var firstAtMs = 0L
    private var last = C.TIME_UNSET
    private var answered = false

    /** The last audio that the decoder got before the round of the player that runs now. */
    private var answerable = C.TIME_UNSET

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
        answerable = C.TIME_UNSET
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

    /** A round of the player begins: it takes the answers of the decoder, then hands it audio. */
    fun newRound() {
        answerable = last
    }

    /** The decoder gets the audio at [timeUs], at [nowMs] on the clock of the player. */
    fun got(timeUs: Long, nowMs: Long) {
        if (first == C.TIME_UNSET) {
            first = timeUs
            firstAtMs = nowMs
        }
        if (songFrom == C.TIME_UNSET) songFrom = timeUs
        last = timeUs
    }

    /**
     * Whether the decoder has got so much audio without an answer that none will come, asked once
     * the player has taken the answers of a round. A working decoder holds a few blocks before it
     * returns the first one. Only the audio of the rounds before counts: the player takes the
     * answers once at the start of a round and then hands over as many blocks as the decoder takes,
     * and one that frees its inputs at once takes a whole song then. The decoder also has half a
     * second for its first answer, as one of very long blocks is still busy with its first.
     */
    fun isSilent(nowMs: Long) = !answered && answerable != C.TIME_UNSET &&
        answerable - first > PATIENCE_US && nowMs - firstAtMs >= FIRST_ANSWER_MS

    /**
     * The decoder returned a block for the audio at [atUs], which may be empty, as many decoders
     * answer audio that they cannot read. Gives whether no block before it held audio while ten
     * seconds of it went by: a decoder answers in the order of its audio, so none will.
     */
    fun isSilentUpTo(atUs: Long) = !answered && first != C.TIME_UNSET && atUs - first > PATIENCE_US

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

        /** A decoder answers its first audio long before this, also one of very long blocks. */
        const val FIRST_ANSWER_MS = 500L

        /** A decoder that works answers long before this, and the app waits five seconds. */
        const val STILL_MS = 2_000L
    }
}
