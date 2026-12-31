package io.github.yyan115.opentune.core

/**
 * The queue as it is written to the device so that the next start continues where playback stopped.
 */
data class QueueSnapshot(
    /** The tracks as JSON texts, one for each item of the queue, in queue order. */
    val tracks: List<String>,
    /** For each item, whether the listener added it to the queue by hand. */
    val manual: List<Boolean>,
    val index: Int,
    val positionMs: Long,
    val shuffle: Boolean,
    val repeat: Int,
    /**
     * While shuffle is on, the places in [tracks] of the songs in the order that they had before
     * it, so that turning shuffle off puts them back after a restart.
     */
    val order: List<Int> = emptyList(),
    /** For each item, whether Autoplay added it after the songs that the listener started. */
    val similar: List<Boolean> = List(tracks.size) { false }
) {
    /**
     * The queue as one JSON array. The texts of the tracks are used as they are, so that a long
     * queue is not decoded and encoded again. A half of a sign in a title becomes the sign for an
     * unreadable one, as in every other text that the device stores.
     */
    fun tracksJson(): String {
        // The text has its full length from the start, so that it is not copied while it grows.
        val whole = StringBuilder(tracks.sumOf { it.length + 1 } + 1)
        return tracks.joinTo(whole, separator = ",", prefix = "[", postfix = "]").toString()
            .wellFormed()
    }

    /** The marks of the queue as text, in the form that [QueueOrder.decode] reads. */
    fun manualMarks(): String = QueueOrder.encode(manual)

    fun similarMarks(): String = QueueOrder.encode(similar)

    /** The order from before shuffle as text, which [SavedQueue] reads. */
    fun orderText(): String = buildString {
        // A number is added to the text without a text of its own, for a queue of thousands.
        for (place in order) {
            if (isNotEmpty()) append(',')
            append(place)
        }
    }
}
