package io.github.yyan115.opentune.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class SwitchesTest {
    private val switches = Switches()
    private var followed = emptyList<String>()

    /** A tap on Follow of artist 1, for which the service needs a while to answer. */
    private suspend fun follow() = switches.flip("follow:1", { "1" in followed }) { follow ->
        delay(50)
        followed = followed.withSaved("1", follow) { it }
    }

    private suspend fun taps(count: Int) = coroutineScope {
        repeat(count) { launch { follow() } }
    }

    // Fixes: Artist added twice after two quick taps on Follow
    @Test fun twoQuickTapsOnASwitchEndInTheStateOfTheLastTap() = runBlocking {
        taps(2)
        assertEquals(emptyList<String>(), followed)
    }

    // Fixes: Artist added twice after two quick taps on Follow
    @Test fun anOddNumberOfQuickTapsLeavesTheItemInTheListOnce() = runBlocking {
        taps(3)
        assertEquals(listOf("1"), followed)
        taps(4)
        assertEquals(listOf("1"), followed)
    }

    @Test fun aTapReadsTheStateWhenItsTurnComes() = runBlocking {
        val states = mutableListOf<Boolean>()
        var state = false
        coroutineScope {
            repeat(3) {
                launch {
                    switches.flip("heart:1", { state }) { saved ->
                        delay(20)
                        states += saved
                        state = saved
                    }
                }
            }
        }
        assertEquals(listOf(true, false, true), states)
    }

    @Test fun tapsOnOtherSwitchesDoNotWaitForEachOther() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        val other = CompletableDeferred<Unit>()
        withTimeout(5_000) {
            coroutineScope {
                launch {
                    switches.flip("follow:1", { false }) {
                        started.complete(Unit)
                        other.await()
                    }
                }
                launch {
                    switches.flip("follow:2", { false }) {
                        started.await()
                        other.complete(Unit)
                    }
                }
            }
        }
    }

    // Fixes: Artist added twice after two quick taps on Follow
    @Test fun anItemIsNeverInAListTwice() {
        assertEquals(listOf("a", "b"), listOf("a", "b").withSaved("a", true) { it })
        assertEquals(listOf("a", "b"), listOf("b", "a", "a").withSaved("a", true) { it })
        assertEquals(listOf("b"), listOf("a", "b", "a").withSaved("a", false) { it })
        assertEquals(listOf("c", "a"), listOf("a").withSaved("c", true) { it })
    }
}
