package io.github.yyan115.opentune

/**
 * The turn of a screen until the app has it, with its edge in its place. Every request waits until
 * the app has what the one before asked for, so no turn is on its way when the screen counts as
 * turned.
 *
 * Android 10 forgets a turn while it changes the edge, and it can show a new camera only with the
 * next turn. So a turn that the display did not take is asked for again, and a screen that the app
 * has turned without the edge turns back first. An app that is slow to take a turn is waited for.
 *
 * [turn] asks for a turn by a number of quarters, [display] is the turn that the display has, and
 * [now] is the time in milliseconds.
 */
internal class ScreenTurn(
    private val rotation: Int,
    private val turn: (Int) -> Unit,
    private val display: () -> Int,
    private val now: () -> Long
) {
    private var asked: Long? = null
    private var back = false

    /**
     * Whether the screen is turned and has its edge. [app] is the turn that the app has, or null
     * while its screen and the display do not agree, and [edge] whether the edge is in its place.
     */
    fun arrived(app: Int?, edge: Boolean): Boolean {
        val since = asked
        if (since == null) {
            ask(rotation)
            return false
        }
        val late = now() - since > AGAIN_MS
        if (back) {
            if (app == 0) {
                back = false
                ask(rotation)
            } else if (late) {
                ask(0)
            }
            return false
        }
        if (app == rotation && edge) return true
        if (late && display() != rotation) {
            ask(rotation)
        } else if (late && app == rotation) {
            back = rotation != 0
            ask(0)
        }
        return false
    }

    private fun ask(quarters: Int) {
        asked = now()
        turn(quarters)
    }

    companion object {
        /** How long a request has to bring its turn before it is made again. */
        const val AGAIN_MS = 4_000L
    }
}
