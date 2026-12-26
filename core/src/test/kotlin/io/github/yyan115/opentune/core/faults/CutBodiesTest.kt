package io.github.yyan115.opentune.core.faults

import io.github.yyan115.opentune.core.DownloadSteps
import io.github.yyan115.opentune.core.ListenSteps
import io.github.yyan115.opentune.core.NetworkFaults
import io.github.yyan115.opentune.core.TidalSteps
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A body that is cut after any number of its bytes ends the call the way every cut does, and never
 * leaves a part of it as a whole. A run of a pull request tries a few lengths, and the full sweep
 * of the night, which sets FAULT_SWEEP to full, tries every length of a short body and a spread of
 * the lengths of a long one.
 */
class CutBodiesTest {
    // Fixes the kind (table): Wrong message when the connection broke during sign-in or renewal of the session
    // Fixes the kind (table): Message about an unreadable account when the connection broke at the end of sign-in
    @Test fun everyRequestOfTidalEndsTheSameWayAtEveryLength() {
        assertEquals(emptyList<String>(), NetworkFaults.cutProblems(TidalSteps.all))
    }

    @Test fun everyRequestOfTheScrobblingServerEndsTheSameWayAtEveryLength() {
        assertEquals(
            emptyList<String>(),
            NetworkFaults.cutProblems(ListenSteps.all + ListenSteps.uploads)
        )
    }

    @Test fun aDownloadThatIsCutAtAnyLengthLeavesTheStartOfTheSong() {
        assertEquals(emptyList<String>(), NetworkFaults.cutProblems(DownloadSteps.all))
    }
}
