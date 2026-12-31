package io.github.yyan115.opentune

import io.github.yyan115.opentune.playback.onOwnSessionWhenHeld
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Another app can hold the equalizer of the shared audio session. The app then reads it on a
 * session of its own.
 */
class EqualizerSessionTest {
    /** The sessions that were asked, and the one that answered, when [refusing] ones refuse. */
    private fun asked(refusing: Set<Int>): Pair<List<Int>, Int?> {
        val asked = mutableListOf<Int>()
        var next = FIRST_OWN
        val answered = runCatching {
            onOwnSessionWhenHeld({ next++ }) { session ->
                asked += session
                check(session !in refusing)
                session
            }
        }.getOrNull()
        return asked to answered
    }

    // Fixes: Equalizer unavailable while another app uses it for all sound
    // Fixes the kind (table): Equalizer unavailable while another app uses it for all sound
    @Test fun aSessionOfTheAppIsAskedWhenTheSharedOneRefuses() {
        val own = listOf(FIRST_OWN, FIRST_OWN + 1, FIRST_OWN + 2)
        val cases = listOf(
            emptySet<Int>() to (listOf(0) to 0),
            setOf(0) to (listOf(0, own[0]) to own[0]),
            setOf(0, own[0]) to (listOf(0, own[0], own[1]) to own[1]),
            setOf(0, own[0], own[1]) to (listOf(0) + own to own[2]),
            (own + 0).toSet() to (listOf(0) + own to null)
        )
        for ((refusing, expected) in cases) {
            assertEquals("Refusing $refusing", expected, asked(refusing))
        }
    }

    private companion object {
        const val FIRST_OWN = 41
    }
}
