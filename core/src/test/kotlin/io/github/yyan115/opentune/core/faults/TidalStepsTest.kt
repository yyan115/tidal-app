package io.github.yyan115.opentune.core.faults

import io.github.yyan115.opentune.core.NetworkFault
import io.github.yyan115.opentune.core.NetworkFaults
import io.github.yyan115.opentune.core.TidalSteps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rows of the table of faults are right: each works without a fault and is sent once. */
class TidalStepsTest {
    @Test fun everyRowWorksWithoutAFaultAndSendsItsRequest() {
        assertEquals(emptyList<String>(), NetworkFaults.problemsWithoutFault(TidalSteps.all))
    }

    @Test fun everyRowHasItsOwnName() {
        assertEquals(TidalSteps.all.size, TidalSteps.all.map { it.name }.toSet().size)
    }

    @Test fun everyFaultIsTriedOnMostRows() {
        for (fault in NetworkFault.entries) {
            val rows = TidalSteps.all.count { fault in it.covers }
            assertTrue("$fault is tried on $rows rows", rows >= TidalSteps.all.size - 3)
        }
    }
}
