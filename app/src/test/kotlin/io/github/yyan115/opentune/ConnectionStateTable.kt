package io.github.yyan115.opentune

/**
 * The states of the bit-perfect connection, written down. A state is the setting (on or off), then
 * the USB device (none, or "dac" that plays) with the format that Android holds for it ("h16" and
 * "h24"). A row says which state an event leads to and what became of a song: "mixer" when its
 * output opened as the player asked, "bp16" and "bp24" when it opened on a bit-perfect connection
 * of that depth, "stop:unavailable", "stop:refused" and "stop:open" when no output opened. An event
 * that the caller cannot send has no state.
 *
 * What the code does is in BitPerfectControl.request, which asks Android for a format and reads it
 * back, and in BitPerfectOutputProvider.getAudioOutput, which opens nothing when Android has no
 * format, refuses it or does not keep it. The device is gone, with what Android held for it, when
 * it is unplugged.
 */
object ConnectionStateTable {
    class Row(val event: ConnectionEvent, val from: String, val to: String, val outcome: String) {
        val forbidden get() = to.startsWith(CALLER)
        override fun toString() = "$from + ${event.label} = $to $outcome"
    }

    const val CALLER = "caller:"

    // The setting changes only when it is switched, so no event comes for the setting it has. A
    // device that is plugged in plays, and one that is unplugged takes what Android held with it.
    private const val SETTING = """
setOn | off.none | on.none | -
setOn | off.dac | on.dac | -
setOn | on.none on.dac on.h16 on.h24 | caller:only a change of the setting is sent | -
setOff | on.none | off.none | -
setOff | on.dac on.h16 on.h24 | off.dac | -
setOff | off.none off.dac | caller:only a change of the setting is sent | -
plug | off.none | off.dac | -
plug | on.none | on.dac | -
plug | off.dac on.dac on.h16 on.h24 | caller:the device is there | -
unplug | off.dac | off.none | -
unplug | on.dac on.h16 on.h24 | on.none | -
unplug | off.none on.none | caller:no device | -
release | off.none off.dac on.none on.dac | = | -
release | on.h16 on.h24 | on.dac | -
"""

    // A song goes out on a connection of its own depth or wider, or nothing opens. The song does
    // not go through the mixer while the setting is on and a USB device plays. A connection takes
    // no offloaded song. When Android cannot say which device plays, the connected one counts.
    private const val SONGS = """
song16 | off.none off.dac on.none | = | mixer
song16 | on.dac on.h16 on.h24 | on.h16 | bp16
song24 | off.none off.dac on.none | = | mixer
song24 | on.dac on.h16 on.h24 | on.h24 | bp24
songHi | off.none off.dac on.none | = | mixer
songHi | on.dac | = | stop:unavailable
songHi | on.h16 on.h24 | on.dac | stop:unavailable
songOffload | off.none off.dac on.none | = | mixer
songOffload | on.dac on.h16 on.h24 | on.dac | stop:unavailable
song24Refused | off.none off.dac on.none | = | mixer
song24Refused | on.dac on.h16 on.h24 | = | stop:refused
song24Forgot | off.none off.dac on.none | = | mixer
song24Forgot | on.dac on.h16 | = | stop:refused
song24Forgot | on.h24 | = | bp24
song24Broken | off.none off.dac on.none | = | mixer
song24Broken | on.dac on.h16 on.h24 | on.h24 | bp24
song24OpenFails | off.none off.dac on.none | = | stop:open
song24OpenFails | on.dac on.h16 on.h24 | on.h24 | stop:open
"""

    /** The events that lead to each state from the start, the setting off and no device. */
    val reached: Map<String, List<ConnectionEvent>> = mapOf(
        "off.none" to emptyList(),
        "off.dac" to listOf(ConnectionEvent.PLUG),
        "on.none" to listOf(ConnectionEvent.SET_ON),
        "on.dac" to listOf(ConnectionEvent.SET_ON, ConnectionEvent.PLUG),
        "on.h16" to listOf(ConnectionEvent.SET_ON, ConnectionEvent.PLUG, ConnectionEvent.SONG16),
        "on.h24" to listOf(ConnectionEvent.SET_ON, ConnectionEvent.PLUG, ConnectionEvent.SONG24)
    )

    private fun parse(text: String): List<Row> = text.trim().lines().flatMap { line ->
        val (event, from, to, outcome) = line.split(" | ")
        from.split(' ').map { state ->
            Row(ConnectionEvent.of(event), state, if (to == "=") state else to, outcome)
        }
    }

    /** Every row, one for each event and each state. */
    val rows: List<Row> = listOf(SETTING, SONGS).flatMap(::parse)
}
