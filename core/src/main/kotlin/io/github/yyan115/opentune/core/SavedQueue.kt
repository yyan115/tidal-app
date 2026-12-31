package io.github.yyan115.opentune.core

/**
 * The queue of the last session as the playback service wrote it, with the place in it. Playback
 * that starts without a screen, such as from a headset, a car or the widget, brings it back.
 */
object SavedQueue {
    /** What a saved queue holds. [manual] marks the tracks that the listener added by hand. */
    data class Restored(
        val tracks: List<Track>,
        val manual: List<Boolean>,
        val index: Int,
        val positionMs: Long,
        val shuffle: Boolean,
        val repeat: Int,
        /** The places of the songs in the order from before shuffle, see [QueueSnapshot.order]. */
        val order: List<Int> = emptyList(),
        /** The songs that Autoplay added after the ones that the listener started with. */
        val similar: List<Boolean> = List(tracks.size) { false }
    ) {
        /** Whether the place is at the end of the last song, where a queue without repeat ends. */
        val atItsEnd: Boolean
            get() {
                val length = tracks[index].durationMs
                // The value of Player.REPEAT_MODE_OFF.
                return repeat == 0 && index == tracks.lastIndex && length > 0 &&
                    positionMs >= length - END_OF_SONG_MS
            }
    }

    /**
     * Reads the queue from the saved [values]. [decode] reads the tracks from their text and gives
     * null for a text that cannot be read. The result is null when nothing usable is saved.
     */
    fun read(values: Map<String, *>, decode: (String) -> List<Track>?): Restored? {
        val saved = values["queue"] as? String ?: return null
        val tracks = decode(saved).orEmpty()
        if (tracks.isEmpty()) return null
        return Restored(
            tracks,
            QueueOrder.decode(values["manual"] as? String, tracks.size),
            (values["index"] as? Int ?: 0).coerceIn(tracks.indices),
            values["position"] as? Long ?: 0,
            values["shuffle"] as? Boolean ?: false,
            // The value of Player.REPEAT_MODE_OFF.
            values["repeat"] as? Int ?: 0,
            order(values["order"] as? String, tracks.size),
            QueueOrder.decode(values["similar"] as? String, tracks.size)
        )
    }

    /**
     * The places that [text] names in a queue of [size] songs, each of them once. The text is read
     * in one pass, for a queue of thousands.
     */
    private fun order(text: String?, size: Int): List<Int> {
        if (text.isNullOrEmpty()) return emptyList()
        val named = BooleanArray(size)
        val places = IntArray(size)
        var count = 0
        var start = 0
        while (start < text.length) {
            val comma = text.indexOf(',', start)
            val end = if (comma < 0) text.length else comma
            val place = placeIn(text, start, end, size)
            if (place != null && !named[place]) {
                named[place] = true
                places[count++] = place
            }
            start = end + 1
        }
        return places.copyOf(count).asList()
    }

    /** The number from [start] to [end] of [text] when it is a place below [size]. */
    private fun placeIn(text: String, start: Int, end: Int, size: Int): Int? {
        var number = 0
        for (at in start until end) {
            val digit = text[at] - '0'
            if (digit < 0 || digit >= DECIMAL || number >= size) return null
            number = number * DECIMAL + digit
        }
        return number.takeIf { end > start && it < size }
    }

    private const val DECIMAL = 10

    /** The length that a record gives is in whole seconds, so the end is this wide. */
    private const val END_OF_SONG_MS = 1_000L
}
