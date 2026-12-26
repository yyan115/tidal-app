package io.github.yyan115.opentune.data

import io.github.yyan115.opentune.core.Track

/**
 * Tells a song that TIDAL cannot give from a time in which TIDAL gives no song, such as an outage
 * or the end of a subscription. One song alone cannot tell the two apart. So a song that did not
 * arrive is set aside, and others are asked. When one of them gets through, the songs that were set
 * aside have failed by themselves. When none does, the run ends, and every song keeps waiting.
 *
 * The first song that is asked is the next one in the queue. The second one is any other song that
 * waits, because the songs of an album stand together and can be missing together.
 */
class DownloadDoubts {
    /**
     * A song that was set aside at [percent] after [error]. It is [refused] when TIDAL gave a clear
     * answer, and it had [allTries] when it cannot be tried again.
     */
    class Doubt(
        val track: Track,
        val error: Exception,
        val percent: Int,
        val refused: Boolean,
        val allTries: Boolean
    )

    enum class Next { ASK_ANOTHER, ALL_FAILED, HOLD }

    private val doubts = LinkedHashMap<String, Doubt>()

    /** The songs that did not arrive while another one did. Nothing else can be at fault. */
    private val passedOver = HashSet<String>()

    /** The songs that were set aside, in their order. */
    val songs: Set<String> get() = doubts.keys

    val first: Doubt? get() = doubts.values.firstOrNull()

    /** Sets a song aside and says how the run goes on, with [others] songs that were not asked. */
    fun add(doubt: Doubt, others: Int): Next {
        doubts[doubt.track.id] = doubt
        val few = doubts.size <= OTHERS_ASKED
        return when {
            few && others > 0 -> Next.ASK_ANOTHER

            // A clear answer to one or two songs is about these songs.
            few && doubts.values.all { it.refused || it.track.id in passedOver } -> Next.ALL_FAILED

            else -> Next.HOLD
        }
    }

    /**
     * Forgets the songs that were set aside and gives the ones that are to be marked as failed. The
     * others have all of their tries before them.
     */
    fun settle(): List<Doubt> {
        val (failed, others) = doubts.values.partition { it.refused || it.allTries }
        others.mapTo(passedOver) { it.track.id }
        doubts.clear()
        return failed
    }

    private companion object {
        /** The songs that are asked after the first one that did not arrive. */
        const val OTHERS_ASKED = 2
    }
}
