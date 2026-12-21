package io.github.yyan115.opentune.core.faults

import io.github.yyan115.opentune.core.ListenSteps
import io.github.yyan115.opentune.core.NetworkFault
import io.github.yyan115.opentune.core.NetworkFaults
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * The requests of the ListenBrainz client under every fault, and the upload of the listens that
 * wait: a server that does not take the listens leaves them in the queue for the next upload.
 */
@RunWith(Parameterized::class)
class ScrobblerFaultsTest(private val fault: NetworkFault) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun faults(): List<NetworkFault> = NetworkFault.entries
    }

    @Test fun everyRequestEndsInTheWayTheFaultDemands() {
        assertEquals(emptyList<String>(), NetworkFaults.problems(ListenSteps.all, fault))
    }

    @Test fun theListensThatWaitAreLostToNoFault() {
        assertEquals(emptyList<String>(), NetworkFaults.problems(ListenSteps.uploads, fault))
    }
}
