package io.github.yyan115.opentune

import io.github.yyan115.opentune.data.FreezeWatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The watch runs on its own thread, with a clock and a wait that the test moves. A busy machine can
 * hold a thread for longer than a short freeze, and the real clock would count that as one.
 */
class FreezeWatchTest {
    private val faults = mutableListOf<String>()
    private val lines = mutableListOf<String>()

    /** The tasks that wait for the main thread while it is blocked. */
    private val waiting = mutableListOf<Runnable>()
    private var blocked = false
    private var time = 0L

    /** What the clock jumps beyond the next pause, as it does when the whole phone stands still. */
    private var stop = 0L

    // The watch and the test take turns, so one of the two runs at a time.
    private val looked = Semaphore(0)
    private val goOn = Semaphore(0)

    private val watch = FreezeWatch(
        post = { if (blocked) waiting += it else it.run() },
        mainStack = { arrayOf(StackTraceElement("java.lang.Thread", "sleep", "Thread.java", 7)) },
        fault = { faults += it },
        line = { lines += it },
        limitMs = 100,
        clock = { time },
        pause = { ms ->
            looked.release()
            goOn.acquire()
            time += ms + stop
            stop = 0
        }
    )

    /** Lets the watch look [times] times. */
    private fun look(times: Int) = repeat(times) {
        goOn.release()
        awaitLook()
    }

    private fun start() {
        watch.start()
        awaitLook()
    }

    /** A watch whose thread has ended looks no more, and the test would wait for it for ever. */
    private fun awaitLook() = assertTrue(
        "The watch has not looked at the main thread for 10 seconds",
        looked.tryAcquire(10, TimeUnit.SECONDS)
    )

    @After fun stop() = watch.stop()

    @Test fun aMainThreadThatAnswersIsNoFreeze() {
        start()
        look(50)
        assertEquals("No freeze is written", emptyList<String>(), faults)
    }

    @Test fun aStopOfTheWholePhoneIsNoFreeze() {
        start()
        look(3)
        // The phone stands still for five seconds, and the main thread answers once it runs again.
        blocked = true
        stop = 5_000
        look(2)
        blocked = false
        waiting.toList().forEach(Runnable::run)
        look(3)
        assertEquals("No freeze is written", emptyList<String>(), faults)
    }

    @Test fun aBlockedMainThreadIsWrittenOnceWithItsPlaceAndItsEnd() {
        start()
        look(3)
        blocked = true
        val answered = time
        look(50)
        assertEquals(
            listOf("main thread blocked for over 100 ms at Thread.sleep:7"),
            faults
        )
        assertEquals("The freeze goes on", emptyList<String>(), lines)
        blocked = false
        waiting.toList().forEach(Runnable::run)
        // The next look asks again and takes the end from that answer.
        look(1)
        val length = time - answered
        assertTrue("The freeze took $length ms", length > 500)
        look(5)
        assertEquals(listOf("screen responding again after $length ms"), lines)
        assertEquals("One freeze is written", 1, faults.size)
    }

    @Test fun thePlaceIsTheTopOfTheStack() {
        val stack = arrayOf(
            StackTraceElement("a.b.Screen", "draw", "Screen.kt", 12),
            StackTraceElement("a.b.Looper", "loop", "Looper.kt", 3)
        )
        assertEquals("Screen.draw:12 < Looper.loop:3", FreezeWatch.place(stack))
        assertEquals("no stack", FreezeWatch.place(emptyArray()))
    }

    @Test fun thePlaceReachesTheAppBelowACallOfAndroidAndEndsAfterFortyFrames() {
        val android =
            List(38) { StackTraceElement("android.os.Parcel", "write$it", "Parcel.java", it) }
        val app = List(3) { StackTraceElement("a.b.Model", "play$it", "Model.kt", it) }
        val place = FreezeWatch.place((android + app).toTypedArray())
        assertEquals(40, place.split(" < ").size)
        assertTrue(place, place.endsWith("Parcel.write37:37 < Model.play0:0 < Model.play1:1"))
    }
}
