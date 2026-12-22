package io.github.yyan115.opentune.core.faults

import io.github.yyan115.opentune.core.NetworkFaults
import io.github.yyan115.opentune.core.TidalSteps
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The connection can break while the answer about the account is on its way, at the end of a
 * sign-in. That is a lost connection and it is told as such. The sign-in is not finished, and no
 * session is saved.
 */
class AccountAnswerCutTest {
    private val rows = TidalSteps.all.filter { it.name == "GET v1 sessions" }

    // Fixes: Message about an unreadable account when the connection broke at the end of sign-in
    @Test fun anAccountAnswerThatTheConnectionCutIsALostConnectionWhereverItIsCut() {
        assertEquals(1, rows.size)
        assertEquals(emptyList<String>(), NetworkFaults.cutProblems(rows))
    }
}
