package io.github.yyan115.opentune

import io.github.yyan115.opentune.playback.PlayerSteps
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Test

/** The steps of the listener reach the player in their order, also while a long queue is built. */
class PlayerStepsTest {
    private val done = mutableListOf<String>()
    private val steps = PlayerSteps(CoroutineScope(Dispatchers.Unconfined))

    @Test fun aStepRunsInTheCallWhenNothingIsBefore() {
        steps.now { done += "pause" }
        assertEquals(listOf("pause"), done)
        steps.later { done += "queue" }
        steps.now { done += "play" }
        assertEquals(listOf("pause", "queue", "play"), done)
    }

    @Test fun theStepsAfterAQueueThatIsBuiltWaitForIt() {
        val built = CompletableDeferred<Unit>()
        steps.later {
            built.await()
            done += "queue"
        }
        steps.now { done += "add" }
        steps.now { done += "move" }
        assertEquals(emptyList<String>(), done)
        built.complete(Unit)
        assertEquals(listOf("queue", "add", "move"), done)
        steps.now { done += "remove" }
        assertEquals(listOf("queue", "add", "move", "remove"), done)
    }

    @Test fun aSecondQueueFollowsTheFirst() {
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        steps.later {
            first.await()
            done += "first"
        }
        steps.later {
            second.await()
            done += "second"
        }
        steps.now { done += "shuffle" }
        second.complete(Unit)
        assertEquals(emptyList<String>(), done)
        first.complete(Unit)
        assertEquals(listOf("first", "second", "shuffle"), done)
    }
}
