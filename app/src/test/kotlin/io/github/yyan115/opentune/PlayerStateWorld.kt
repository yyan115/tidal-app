package io.github.yyan115.opentune

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.playback.skipBack

/** The events that the listener, the clock and the system send to the player of the app. */
enum class PlayerEvent(val label: String) {
    /** A new queue of one song of 16 bits. */
    QUEUE1("queue1"),

    /** A new queue of two songs, the first of 16 bits and the second of 24 bits. */
    QUEUE2("queue2"),

    /** A new queue of a file that no decoder reads. */
    DAMAGED("damaged"),
    PLAY("play"),
    PAUSE("pause"),
    SEEK("seek"),
    NEXT("next"),
    PREVIOUS("previous"),

    /** The listener empties the queue. */
    CLEAR("clear"),

    /** The clock runs on until every song played to its end, if the player plays. */
    TO_END("toEnd"),

    /** The service ends and starts again, and the player gets the saved queue. */
    REBUILD("rebuild");

    companion object {
        fun of(label: String) = entries.first { it.label == label }
    }
}

/**
 * The states of the player as the tables name them, and the events as actions on a harness. A
 * state is "empty" for no queue, "empty+" for no queue with the player set to play, "paused" and
 * "playing" for a queue that is ready, "ended" for a queue that played to its end, and "fault"
 * for a player that stopped with an error.
 */
@UnstableApi
class PlayerStateWorld(private val h: PlayerHarness, private val rules: PlayerRules) {
    private val run = PlayerRun(h, rules, "states")
    val trace = mutableListOf<String>()

    /** The faults that the rules found, one text each. */
    val faults get() = run.faults

    fun state(): String = nameOf(Seen(h))

    private fun nameOf(seen: Seen) = when {
        h.player.playerError != null -> "fault"
        seen.queue.isEmpty() -> if (seen.playWhenReady) "empty+" else "empty"
        seen.state == Player.STATE_ENDED -> "ended"
        seen.state == Player.STATE_READY -> if (seen.isPlaying) "playing" else "paused"
        seen.state == Player.STATE_BUFFERING -> "buffering"
        else -> "idle"
    }

    private fun queue(vararg numbers: Int) = Step(
        "queue " + numbers.toList(),
        Effect.MOVES,
        numbers.map { h.songs.tracks[it].id }
    ) { setQueue(numbers.map { songs.tracks[it] }) }

    private fun step(event: PlayerEvent): Step {
        val queue = h.ids()
        return when (event) {
            PlayerEvent.QUEUE1 -> queue(0)

            PlayerEvent.QUEUE2 -> queue(0, 1)

            PlayerEvent.DAMAGED -> Step("damaged", Effect.MOVES, listOf(h.songs.damaged.id)) {
                setQueue(listOf(songs.damaged))
            }

            PlayerEvent.PLAY -> Step("play", Effect.NONE, queue) { player.play() }

            PlayerEvent.PAUSE -> Step("pause", Effect.NONE, queue) { player.pause() }

            PlayerEvent.SEEK -> Step("seek", Effect.MOVES, queue) { player.seekTo(SEEK_MS) }

            PlayerEvent.NEXT -> Step("next", Effect.MOVES, queue) { player.seekToNextMediaItem() }

            PlayerEvent.PREVIOUS -> Step("previous", Effect.MOVES, queue) { player.skipBack() }

            PlayerEvent.CLEAR -> Step("clear", Effect.MOVES, emptyList()) {
                player.clearMediaItems()
            }

            PlayerEvent.TO_END -> Step("to end", Effect.NONE, queue) { idle(TO_END_MS) }

            PlayerEvent.REBUILD -> Step("rebuild", Effect.REBUILD, queue) {
                stop()
                val _ = restore()
            }
        }
    }

    /** Sends [event] and settles the player, with the rules checked after it. */
    fun send(event: PlayerEvent) {
        trace += event.label
        run.run(step(event))
    }

    companion object {
        const val SEEK_MS = 1_000L
        const val TO_END_MS = 10_000L
    }
}
