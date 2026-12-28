package io.github.yyan115.opentune.playback

/** A source of a song that the player has prepared, see [PlayedSources]. */
interface PlayedSource {
    /** Lets the source of the player library go and keeps the address of the stream. */
    fun letGo()

    /** Lets the address go from the memory as well, so that the song is resolved again. */
    fun forget()
}

/**
 * What the player keeps of the songs that it has played. The player library keeps the source of
 * every song that it prepared until the song leaves the queue, and a source of a stream holds the
 * parsed manifest of the stream. Over a long queue that adds up.
 *
 * So the last [whole] songs that no period reads keep their source, and going back or forward among
 * them costs nothing. The [known] songs before them let their source go and keep the address of
 * their stream, from which the source is made again at once, without a request to TIDAL. An older
 * song keeps neither. A record of its stream is written to the storage, and the song is resolved
 * again when it plays: from the record, without a request, when the whole stream is in the cache of
 * the streams, and else like a song that never played.
 *
 * All calls come from the thread of the player.
 */
class PlayedSources(private val whole: Int = WHOLE, private val known: Int = KNOWN) {
    private val idle = LinkedHashSet<PlayedSource>()
    private val addressOnly = LinkedHashSet<PlayedSource>()

    /** A period reads [source], or the player has released it: it counts against no limit. */
    fun remove(source: PlayedSource) {
        val _ = idle.remove(source)
        val _ = addressOnly.remove(source)
    }

    /** No period reads [source] any more. It counts as the one that was used last. */
    fun idle(source: PlayedSource) {
        remove(source)
        val _ = idle.add(source)
    }

    /**
     * Brings what is kept down to its limits, the ones that were used longest ago first. The
     * sources ask for this when they publish a timeline.
     */
    fun trim() {
        while (idle.size > whole) {
            val source = idle.first()
            val _ = idle.remove(source)
            val _ = addressOnly.add(source)
            source.letGo()
        }
        while (addressOnly.size > known) {
            val source = addressOnly.first()
            val _ = addressOnly.remove(source)
            source.forget()
        }
    }

    companion object {
        /** The songs whose source stays: a few presses of Back or a second listen of an album. */
        const val WHOLE = 5

        /** The songs before those whose address stays: about two hours of music. */
        const val KNOWN = 30
    }
}
