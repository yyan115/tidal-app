package io.github.yyan115.opentune

import io.github.yyan115.opentune.data.FreezeWatch
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FreezeWatchTest {
    private val main = Executors.newSingleThreadExecutor { Thread(it, "fake-main") }
    private val faults = Collections.synchronizedList(mutableListOf<String>())
    private val lines = Collections.synchronizedList(mutableListOf<String>())
    private var mainThread: Thread? = null

    private fun watch() = FreezeWatch(
        post = { task ->
            main.execute {
                mainThread = Thread.currentThread()
                task.run()
            }
        },
        mainStack = { mainThread?.stackTrace ?: emptyArray() },
        fault = { faults += it },
        line = { lines += it },
        limitMs = 100,
        clock = { System.nanoTime() / 1_000_000 }
    )

    @Test fun aMainThreadThatAnswersIsNoFreeze() {
        val watch = watch().apply { start() }
        Thread.sleep(600)
        watch.stop()
        assertTrue("No freeze is written: $faults", faults.isEmpty())
    }

    @Test fun aBlockedMainThreadIsWrittenOnceWithItsPlaceAndItsEnd() {
        val watch = watch().apply { start() }
        Thread.sleep(150)
        val ended = CountDownLatch(1)
        main.execute {
            Thread.sleep(700)
            ended.countDown()
        }
        assertTrue(ended.await(5, TimeUnit.SECONDS))
        Thread.sleep(400)
        watch.stop()
        assertEquals("One freeze is written: $faults", 1, faults.size)
        assertTrue(
            "The freeze names where the main thread stands: ${faults[0]}",
            faults[0].startsWith("main thread blocked for over 100 ms at ") && "sleep" in faults[0]
        )
        val end = lines.single()
        val length = Regex(
            """screen responding again after (\d+) ms"""
        ).find(end)?.groupValues?.get(1)?.toLong()
        assertTrue(
            "The end names the length of the freeze: $end",
            length != null && length in 500..1500
        )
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
