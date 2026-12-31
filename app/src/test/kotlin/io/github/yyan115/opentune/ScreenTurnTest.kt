package io.github.yyan115.opentune

import org.junit.Assert.assertEquals
import org.junit.Test

/** The turns that a device test asks a screen for, on a made-up phone. */
class ScreenTurnTest {
    /**
     * A phone whose display takes a turn after [displayMs] and whose app has it [appMs] later. It
     * forgets the first [forgets] requests, and its edge shows with the turn number [edgeFrom] of
     * the display.
     */
    private class Phone(
        val displayMs: Long = 100,
        val appMs: Long = 100,
        var forgets: Int = 0,
        val edgeFrom: Int = 1
    ) {
        var time = 0L
        val requests = mutableListOf<Int>()
        private var display = 0
        private var app = 0
        private var turns = 0
        private val forDisplay = mutableListOf<Pair<Long, Int>>()
        private val forApp = mutableListOf<Pair<Long, Int>>()

        /** Whether the screen still changes without a further request. */
        val onItsWay get() = forDisplay.any { it.second != display } || forApp.isNotEmpty()

        fun turn(rotation: Int) {
            requests += rotation
            if (forgets > 0) forgets-- else forDisplay += time + displayMs to rotation
        }

        fun display() = display

        /** The turn that the app has, or null while its screen and the display do not agree. */
        fun app() = display.takeIf { it % 2 == app % 2 }

        fun edge() = display == 0 || turns >= edgeFrom

        fun pass(milliseconds: Long) {
            time += milliseconds
            forDisplay.filter { it.first <= time }.forEach { (at, rotation) ->
                if (rotation != display) {
                    display = rotation
                    if (rotation != 0) turns++
                    forApp += at + appMs to rotation
                }
            }
            forDisplay.removeAll { it.first <= time }
            forApp.filter { it.first <= time }.forEach { app = it.second }
            forApp.removeAll { it.first <= time }
        }
    }

    /** Waits as a test does, for 20 seconds, and gives what the phone was asked for. */
    private fun turned(phone: Phone, rotation: Int = 1): List<Int> {
        val turn = ScreenTurn(rotation, phone::turn, phone::display) { phone.time }
        while (!turn.arrived(phone.app(), phone.edge())) {
            check(phone.time < 20_000) { "Not turned after ${phone.time} ms: ${phone.requests}" }
            phone.pass(10)
        }
        assertEquals("The turn of the app", rotation, phone.app())
        assertEquals("A turn is still on its way: ${phone.requests}", false, phone.onItsWay)
        return phone.requests
    }

    @Test fun aScreenCountsAsTurnedOnlyWhenNoTurnIsOnItsWay() {
        val phones = mapOf(
            "a fast phone" to Pair(Phone(), listOf(1)),
            "a display that is slow" to Pair(Phone(displayMs = 5_000), listOf(1, 1)),
            "an app that is slow" to Pair(Phone(appMs = 5_000), listOf(1)),
            "an app that is very slow" to Pair(Phone(appMs = 15_000), listOf(1)),
            "a turn that Android forgot" to Pair(Phone(forgets = 1), listOf(1, 1)),
            "an edge that comes with the next turn" to
                Pair(Phone(edgeFrom = 2), listOf(1, 0, 1))
        )
        phones.forEach { (name, case) ->
            assertEquals(name, case.second, turned(case.first))
        }
    }

    @Test fun aScreenThatStaysUprightWaitsForItsEdge() {
        assertEquals(listOf(0), turned(Phone(), rotation = 0))
    }
}
