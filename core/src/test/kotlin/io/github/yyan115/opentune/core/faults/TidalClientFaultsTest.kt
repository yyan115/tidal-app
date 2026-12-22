package io.github.yyan115.opentune.core.faults

import io.github.yyan115.opentune.core.NetworkFault
import io.github.yyan115.opentune.core.NetworkFaults
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.core.TidalSteps
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Every request of the client of TIDAL, on the HTTP client of the app, under every fault of the
 * network, see [NetworkFault]. A row ends in the way the fault demands: a lost connection is an
 * IOException that the app shows as such, a status that TIDAL sends and a page that is no JSON are
 * a [ServiceException] with the problem that has its text, and a slow body gives the result of a
 * fast one. Whatever the fault is, the call ends and does not hang, it asks for its request once,
 * the saved session stays as it was, and a change of the library is reported only when the change
 * was made.
 */
@RunWith(Parameterized::class)
class TidalClientFaultsTest(private val fault: NetworkFault) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun faults(): List<NetworkFault> = NetworkFault.entries
    }

    @Test fun everyRowEndsInTheWayTheFaultDemands() {
        assertEquals(emptyList<String>(), NetworkFaults.problems(TidalSteps.all, fault))
    }
}
