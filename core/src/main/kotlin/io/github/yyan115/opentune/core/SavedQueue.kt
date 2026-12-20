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
        val repeat: Int
    )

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
            values["repeat"] as? Int ?: 0
        )
    }
}
