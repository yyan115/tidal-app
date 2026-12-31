package io.github.yyan115.opentune

import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.work.testing.WorkManagerTestInitHelper
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The random runs of [PlayerRandomRuns] for the whole way of the player: the screen, the widget, a
 * car, a headset, the player service and what Android does to them. A plain model keeps what the
 * listener asked for. After every event the queue, the current song and the will to play are those
 * of the model, a press of play sounds, nothing sounds that nobody asked for, and the screen and
 * the widget show what the player does.
 *
 * APP_ORDER_SEED runs the seeds that it lists, APP_ORDERS sets their number and APP_ORDER_EVENTS
 * the events of each.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class PlayerAppRunsTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private val world by lazy { PlayerAppWorld(stage) }

    private val done = sortedMapOf<String, Int>()

    @Before fun settings() {
        // A sign-out stops the downloads, which Android runs.
        WorkManagerTestInitHelper.initializeTestWorkManager(stage.app)
        stage.app.settings.update { it.copy(autoplay = false, allowAiContent = true) }
        world.placeWidget()
    }

    @After fun close() = world.close()

    @Test fun everyOrderLeavesTheAppDoingWhatWasAskedLast() {
        val seeds = System.getenv("APP_ORDER_SEED")?.split(',')?.map(String::toLong)
            ?: (0L until (setting("APP_ORDERS") ?: ORDERS)).toList()
        val events = (setting("APP_ORDER_EVENTS") ?: EVENTS).toInt()
        val began = System.nanoTime()
        val faults = seeds.asSequence().mapNotNull { fault(it, events) }.take(FAULTS).toList()
        val took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)
        println("${seeds.size} orders in $took ms: $done")
        assertEquals("The first faults", "", faults.joinToString("\n\n"))
    }

    /** The fault of the order of [seed], or null when every event was followed. */
    private fun fault(seed: Long, events: Int): String? {
        val order = PlayerAppOrder(stage, world, Random(seed))
        val steps = mutableListOf<String>()
        val fault = runCatching {
            steps += order.begin()
            var wrong = settle(order)
            var left = events
            while (wrong == null && left-- > 0) {
                val step = order.next()
                steps += step
                done.merge(step.substringBefore(' '), 1, Int::plus)
                wrong = settle(order)
            }
            wrong
        }.getOrElse {
            "${it.javaClass.simpleName}: ${it.message}\n" + where(it) + "\n      log: ${lines()}"
        }
        order.end()
        return fault?.let { "seed $seed after ${steps.joinToString(" > ")}\n    $it" }
    }

    private fun where(error: Throwable) =
        error.stackTrace.take(TRACE).joinToString("\n") { "      at $it" }

    /**
     * Lets the time go on until the app is as the model says, and shows that it stays so. Gives
     * what is wrong when it does not get there.
     */
    private fun settle(order: PlayerAppOrder): String? {
        val virtual = SystemClock.elapsedRealtime() + WAIT_MS
        val real = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_MS)
        var wrong: String?
        // What is left open is taken from the player once the player is done with the event.
        if (order.open) stage.pass(OPEN_MS)
        // A song that fails can be tried again a moment later, which can bring sound.
        if (order.failed) stage.pass(RETRY_MS)
        var early: String? = null
        do {
            stage.pass(STEP_MS)
            wrong = order.wrong()
            if (early == null && SystemClock.elapsedRealtime() > virtual - WAIT_MS + EARLY_MS) {
                early = wrong
            }
        } while (wrong != null &&
            (SystemClock.elapsedRealtime() < virtual || System.nanoTime() < real)
        )
        // A failure that showed only now has its tries ahead of it.
        if (wrong == null && order.failed) {
            stage.pass(RETRY_MS)
            wrong = order.wrong()
        }
        if (wrong == null) {
            order.adopt()
            stage.pass(STAYS_MS)
            wrong = order.wrong()
        }
        return wrong?.let { "$it\n      after a second: $early\n      log: ${lines()}" }
    }

    private fun lines() = stage.app.debugLog.entries().map { it.text.take(LINE) }
        .filterNot { it.startsWith("screen ") }.takeLast(LINES).joinToString("\n        ")

    private fun setting(name: String) = System.getenv(name)?.toLongOrNull()

    private companion object {
        const val ORDERS = 2L
        const val EVENTS = 25L
        const val FAULTS = 4
        const val WAIT_MS = 10_000L
        const val STEP_MS = 20L
        const val STAYS_MS = 200L
        const val OPEN_MS = 500L
        const val RETRY_MS = 3_000L
        const val EARLY_MS = 1_000L
        const val TRACE = 8
        const val LINE = 200
        const val LINES = 30
    }
}
