package io.github.yyan115.opentune

/**
 * The states of the output of the player, written down. A row says which state an event leads to,
 * or that the caller cannot send the event in that state. The states are those of [SinkProbe]. Each
 * row holds with the player paused and with the player playing, and a play event only changes
 * which output is told to play, never the state.
 *
 * What the code does for each row is in OutputSink: configure and startWaiting for cfg16, cfgF and
 * cfg24, handleBuffer and decide for data, dataFull and bad, deliverWaiting for pass, and the
 * methods of the same name for the others. The check of the decoder is StreamGuard, which decides
 * after two buffers whose sizes agree with their time.
 */
object OutputStateTable {
    /** What an event does in a state: a new state, or a reason why it is not sent. */
    class Row(val event: SinkEvent, val from: String, val to: String) {
        val forbidden get() = to.startsWith(CALLER)
        override fun toString() = "$from + ${event.label} = $to"
    }

    const val CALLER = "caller:"

    // The streams. A stream that is configured while buffers are held waits, so that none is lost.
    // A stream of more than 16 bits goes to the float output only while the phone is not marked.
    // The output of a stream that follows a dropped one is the integer output, for the phone is
    // marked by then.
    private const val STREAMS = """
cfg16 | i.none f.none i.open f.open f.c3 | i.open
cfg16 | i.full | i.w16
cfg16 | f.full f.c2 f.c1 | f.w16
cfg16 | f.drop | i.open!
cfgF | i.none f.none i.open f.open f.c3 | f.c3
cfgF | i.full | i.wF
cfgF | f.full f.c2 f.c1 | f.wF
cfgF | f.drop | i.open!
cfg24 | i.none f.none i.open f.open f.c3 | f.open
cfg24 | i.full | i.w24
cfg24 | f.full f.c2 f.c1 | f.w24
cfg24 | f.drop | i.open!
"""

    // A buffer is handed over once a stream is configured. The end of a stream comes also with no
    // stream, as when a seek goes to the end of a song and no sample is left to decode. The first
    // buffers of a stream of float samples are held while the check of the decoder needs them. A
    // buffer that the output does not take is held, and a second one is refused until the output
    // takes the first.
    private const val BUFFERS = """
data | i.none f.none | caller:before a stream is configured
data | i.open i.full | i.open
data | f.open f.full | f.open
data | f.c3 | f.c2
data | f.c2 | f.c1
data | f.c1 | f.open
data | f.drop | f.drop
dataFull | i.none f.none | caller:before a stream is configured
dataFull | i.open i.full | i.full
dataFull | f.open f.full | f.full
dataFull | f.c3 | f.c2
dataFull | f.c2 | f.c1
dataFull | f.c1 | f.full
dataFull | f.drop | f.drop
bad | i.none f.none | caller:before a stream is configured
bad | i.open i.full | i.open
bad | f.open f.full | f.open
bad | f.c3 f.c2 f.c1 | f.drop
bad | f.drop | f.drop
"""

    // A seek empties what is held. The check of the decoder keeps what it learned, and only loses
    // the buffer that it compares the next one with. A dropped stream stays dropped, because the
    // decoder that returned the wrong buffers is still the same.
    private const val TIME = """
flush | i.none f.none i.open f.open f.c3 f.drop | =
flush | i.full | i.open
flush | f.full | f.open
flush | f.c2 | f.c3
flush | f.c1 | f.c2
jump | i.none f.none i.open f.open f.c3 f.drop i.full f.full | =
jump | f.c2 | f.c3
jump | f.c1 | f.c2
end | i.none f.none i.open f.open f.drop | =
end | i.full | i.open
end | f.full f.c3 f.c2 f.c1 | f.open
reset | i.none i.open i.full | i.none
reset | f.none f.open f.full f.c3 f.c2 f.c1 | f.none
reset | f.drop | f.none!
"""

    private const val PLAYING = """
play | i.none f.none i.open f.open f.c3 f.c2 f.c1 f.drop i.full f.full | =
pause | i.none f.none i.open f.open f.c3 f.c2 f.c1 f.drop i.full f.full | =
"""

    // The player does its work every few milliseconds, also when it has no buffer to hand over. A
    // buffer that is held because the output was full is given to it then. The check of the decoder
    // and a stream that waits go on with the next buffer.
    private const val PASSING = """
pass | i.none f.none i.open f.open f.c3 f.c2 f.c1 f.drop | =
pass | i.full | i.open
pass | f.full | f.open
"""

    // A phone that is marked for 16 bits sends every stream to the integer output.
    private const val MARKED = """
cfg16 | i.none! f.none! i.open! f.open! | i.open!
cfgF | i.none! f.none! i.open! f.open! | i.open!
cfg24 | i.none! f.none! i.open! f.open! | i.open!
data | f.open! | f.open!
"""

    // The next stream waits while buffers are held (w) or after they were dropped (v). It starts at
    // the next buffer, the end of the stream, or another stream.
    private const val WAITING = """
data | i.w16 f.w16 i.v16 f.v16 | i.open
data | i.wF f.wF i.vF f.vF | f.c2
data | i.w24 f.w24 i.v24 f.v24 | f.open
dataFull | i.w16 f.w16 i.wF f.wF i.w24 f.w24 | =
dataFull | i.v16 f.v16 | i.full
dataFull | i.vF f.vF | f.c2
dataFull | i.v24 f.v24 | f.full
bad | i.w16 f.w16 i.v16 f.v16 | i.open
bad | i.w24 f.w24 i.v24 f.v24 | f.open
bad | i.wF f.wF i.vF f.vF | f.drop
end | i.w16 f.w16 i.v16 f.v16 | i.open
end | i.wF f.wF i.w24 f.w24 i.vF f.vF i.v24 f.v24 | f.open
flush | i.w16 | i.v16
flush | f.w16 | f.v16
flush | i.wF | i.vF
flush | f.wF | f.vF
flush | i.w24 | i.v24
flush | f.w24 | f.v24
flush | i.v16 f.v16 i.vF f.vF i.v24 f.v24 | =
reset | i.w16 i.wF i.w24 i.v16 i.vF i.v24 | i.none
reset | f.w16 f.wF f.w24 f.v16 f.vF f.v24 | f.none
jump | i.w16 f.w16 i.wF f.wF i.w24 f.w24 i.v16 f.v16 i.vF f.vF i.v24 f.v24 | =
cfg16 | i.w16 i.wF i.w24 | i.w16
cfg16 | f.w16 f.wF f.w24 | f.w16
cfg16 | i.v16 f.v16 i.vF f.vF i.v24 f.v24 | i.open
cfgF | i.w16 i.wF i.w24 | i.wF
cfgF | f.w16 f.wF f.w24 | f.wF
cfgF | i.v16 f.v16 i.vF f.vF i.v24 f.v24 | f.c3
cfg24 | i.w16 i.wF i.w24 | i.w24
cfg24 | f.w16 f.wF f.w24 | f.w24
cfg24 | i.v16 f.v16 i.vF f.vF i.v24 f.v24 | f.open
play | i.w16 f.w16 i.wF f.wF i.w24 f.w24 i.v16 f.v16 i.vF f.vF i.v24 f.v24 | =
pause | i.w16 f.w16 i.wF f.wF i.w24 f.w24 i.v16 f.v16 i.vF f.vF i.v24 f.v24 | =
pass | i.w16 f.w16 i.wF f.wF i.w24 f.w24 i.v16 f.v16 i.vF f.vF i.v24 f.v24 | =
"""

    /** The states that a row starts from, with the events that lead to them from the start. */
    val reached: Map<String, List<SinkEvent>> = mapOf(
        "i.none" to emptyList(),
        "f.none" to listOf(SinkEvent.CFG_FLOAT, SinkEvent.RESET),
        "i.open" to listOf(SinkEvent.CFG16),
        "f.open" to listOf(SinkEvent.CFG24),
        "i.full" to listOf(SinkEvent.CFG16, SinkEvent.DATA_FULL),
        "f.full" to listOf(SinkEvent.CFG24, SinkEvent.DATA_FULL),
        "f.c3" to listOf(SinkEvent.CFG_FLOAT),
        "f.c2" to listOf(SinkEvent.CFG_FLOAT, SinkEvent.DATA),
        "f.c1" to listOf(SinkEvent.CFG_FLOAT, SinkEvent.DATA, SinkEvent.DATA),
        "f.drop" to listOf(SinkEvent.CFG_FLOAT, SinkEvent.BAD),
        "i.none!" to listOf(SinkEvent.BLOCK),
        "f.none!" to listOf(SinkEvent.CFG_FLOAT, SinkEvent.RESET, SinkEvent.BLOCK),
        "i.open!" to listOf(SinkEvent.CFG16, SinkEvent.BLOCK),
        "f.open!" to listOf(SinkEvent.CFG24, SinkEvent.BLOCK)
    ) + waiting()

    private fun waiting(): Map<String, List<SinkEvent>> {
        val kinds = mapOf(
            "16" to SinkEvent.CFG16,
            "F" to SinkEvent.CFG_FLOAT,
            "24" to SinkEvent.CFG24
        )
        val held = mapOf(
            "i" to listOf(SinkEvent.CFG16, SinkEvent.DATA_FULL),
            "f" to listOf(SinkEvent.CFG24, SinkEvent.DATA_FULL)
        )
        return buildMap {
            for ((route, before) in held) {
                for ((kind, configure) in kinds) {
                    put("$route.w$kind", before + configure)
                    put("$route.v$kind", before + configure + SinkEvent.FLUSH)
                }
            }
        }
    }

    private fun parse(text: String): List<Row> = text.trim().lines().flatMap { line ->
        val (event, from, to) = line.split(" | ")
        from.split(' ').map { state ->
            Row(
                SinkEvent.of(event),
                state,
                if (to ==
                    "="
                ) {
                    state
                } else {
                    to
                }
            )
        }
    }

    /** Every row of every table, one for each event and each state. */
    val rows: List<Row> =
        listOf(STREAMS, BUFFERS, TIME, PLAYING, PASSING, MARKED, WAITING).flatMap(::parse)
}
