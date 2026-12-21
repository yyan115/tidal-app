package io.github.yyan115.opentune

/**
 * The states of the player of the app, written down. A state is "empty" for no queue, "empty+" for
 * no queue while the player is set to play, "paused" and "playing" for a queue that is ready,
 * "ended" for a queue that played to its end, and "fault" for a player that stopped with an error.
 * A row says which state an event leads to. The player takes every event in every state: a row
 * whose state stays the same is an event that it ignores, and the test shows that it changes
 * nothing of the queue. The caller can send every event, so no row is for an event that must not
 * come.
 *
 * What decides each row is Media3. A new queue keeps the setting to play, so a queue that is set
 * while the player plays plays at once, also after the queue was emptied. A song that ended stays
 * ended until a seek, a skip back or a new queue. An error ends with a new queue, and a queue that
 * is emptied.
 */
object PlayerStateTable {
    class Row(val event: PlayerEvent, val from: String, val to: String) {
        val ignored get() = from == to
        override fun toString() = "$from + ${event.label} = $to"
    }

    private const val TABLE = """
queue1 | ended playing empty+ | playing
queue1 | empty paused fault | paused
queue2 | ended playing empty+ | playing
queue2 | empty paused fault | paused
damaged | empty empty+ paused playing ended fault | fault
play | empty | empty+
play | empty+ playing ended fault | =
play | paused | playing
pause | empty empty+ | empty
pause | paused playing | paused
pause | ended fault | =
seek | empty empty+ paused playing fault | =
seek | ended | playing
next | empty empty+ paused playing ended fault | =
previous | empty empty+ paused playing fault | =
previous | ended | playing
clear | empty paused fault | empty
clear | playing ended empty+ | empty+
toEnd | empty empty+ paused ended fault | =
toEnd | playing | ended
rebuild | empty empty+ | empty
rebuild | paused playing ended | paused
rebuild | fault | =
"""

    /** The events that lead to each state from the start, an empty player. */
    val reached: Map<String, List<PlayerEvent>> = mapOf(
        "empty" to emptyList(),
        "empty+" to listOf(PlayerEvent.QUEUE2, PlayerEvent.PLAY, PlayerEvent.CLEAR),
        "paused" to listOf(PlayerEvent.QUEUE2),
        "playing" to listOf(PlayerEvent.QUEUE2, PlayerEvent.PLAY),
        "ended" to listOf(PlayerEvent.QUEUE2, PlayerEvent.PLAY, PlayerEvent.TO_END),
        "fault" to listOf(PlayerEvent.DAMAGED)
    )

    /** Every row, one for each event and each state. */
    val rows: List<Row> = TABLE.trim().lines().flatMap { line ->
        val (event, from, to) = line.split(" | ")
        from.split(' ').map { Row(PlayerEvent.of(event), it, if (to == "=") it else to) }
    }
}
