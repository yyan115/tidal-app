package io.github.yyan115.opentune.playback

import androidx.media3.common.C
import androidx.media3.common.MediaItem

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

    /** Whether the decoder has returned audio since it started. */
    var answered = false
        private set

    /** A decoder starts, or starts again at another place of the song. */
    fun started() {
        first = C.TIME_UNSET
        last = C.TIME_UNSET
        answered = false
    }

    /** How much audio the decoder got since it started. */
    val takenUs: Long get() = if (first == C.TIME_UNSET) 0 else last - first

    /**
     * The decoder returned the audio at [timeUs]. Gives how far that is behind the place where it
     * started when it is the first answer, and null for a later one.
     */
    fun returned(timeUs: Long): Long? {
        if (answered) return null
        answered = true
        return if (first == C.TIME_UNSET) null else timeUs - first
    }

    /**
     * The decoder gets the audio at [timeUs]. Gives whether it has got so much without an answer
     * that none will come. A working decoder holds a few blocks before it returns the first one.
     */
    fun isSilentAfter(timeUs: Long): Boolean {
        if (first == C.TIME_UNSET) first = timeUs
        last = timeUs
        return !answered && takenUs > PATIENCE_US
    }

    /**
     * Whether the song ended without an answer. A place right before the end of a song can hold too
     * little audio for an answer.
     */
    fun isSilentAtTheEnd(): Boolean = !answered && takenUs >= REST_US

    private companion object {
        const val PATIENCE_US = 10_000_000L
        const val REST_US = 500_000L
    }
}

/**
 * The songs that are decoded to 16 bits because the decoder returned nothing when it was asked for
 * float samples. The phone may know such a song in the usual form only, so the song gets a second
 * try with 16 bits:
 * - When it sounds, the phone returns no float samples for songs of its [Kind]. The next ones start
 *   with 16 bits at once.
 * - When it is silent again, the phone cannot read the file. That says nothing about the phone, and
 *   every other song is asked for in float samples as before.
 *
 * This is forgotten with the player. A phone that returns samples of the wrong size is marked for
 * good, see [OutputPolicyState].
 */
internal class SongsWithoutFloat {
    /** What a decoder can treat in a way of its own. */
    data class Kind(val type: String?, val sampleRate: Int, val channels: Int, val bits: Int?)

    data class Song(val item: MediaItem?, val kind: Kind)

    private val kinds = mutableSetOf<Kind>()

    /** The song on its second try, and how much of it brought no float samples. */
    private var second: Song? = null
    private var silentUs = 0L

    /** Whether the decoder is asked for float samples of [song]. */
    fun allows(song: Song): Boolean = song.kind !in kinds && song != second

    /**
     * The decoder got [takenUs] of [song] and returned nothing, as [float] samples or not. Gives
     * whether the song gets another try.
     */
    fun silent(song: Song, float: Boolean, takenUs: Long): Boolean {
        val again = float && song != second
        second = song.takeIf { again }
        silentUs = takenUs
        return again
    }

    /**
     * The decoder returned the first audio of [song], from a place [afterUs] behind the start. When
     * the file is damaged there, both forms begin to sound behind the damage. So only audio from
     * the first half of what was silent before tells that the phone knows 16 bits alone.
     */
    fun answered(song: Song, afterUs: Long) {
        if (song != second) return
        if (afterUs <= silentUs / 2) kinds += song.kind
        second = null
    }
}
