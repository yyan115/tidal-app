package io.github.yyan115.opentune.core.faults

import io.github.yyan115.opentune.core.NetworkFaults
import io.github.yyan115.opentune.core.TidalSteps
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The connection can break while the answer of the token address is on its way. That is a lost
 * connection and it is told as such, in a sign-in and in a renewal. It is not a failed sign-in,
 * which would make the listener start again, and the session stays as it was.
 */
class TokenAnswerCutTest {
    private val rows = TidalSteps.all.filter { it.name.startsWith("POST auth token") }

    // Fixes: Wrong message when the connection broke during sign-in or renewal of the session
    @Test fun aTokenAnswerThatTheConnectionCutIsALostConnectionWhereverItIsCut() {
        assertEquals(2, rows.size)
        assertEquals(emptyList<String>(), NetworkFaults.cutProblems(rows))
    }
}
