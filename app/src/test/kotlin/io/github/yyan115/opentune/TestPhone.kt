package io.github.yyan115.opentune

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.data.AccountData
import io.github.yyan115.opentune.data.Downloads
import java.time.Duration
import java.util.concurrent.locks.LockSupport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock

/**
 * Runs the main thread and its clock until [condition] holds. The clock moves by 5 ms with each
 * task of the main thread, and by as much in each millisecond in which it has none. The thread
 * looks again after a tenth of a millisecond, so it sees the end of the work of another thread
 * at once.
 */
internal fun runUntil(what: String, condition: () -> Boolean) {
    val main = shadowOf(Looper.getMainLooper())
    val end = System.nanoTime() + LIMIT_SECONDS * 1_000_000_000L
    var ticked = System.nanoTime() - NANOS_OF_A_TICK
    while (!condition()) {
        val now = System.nanoTime()
        if (now >= end) outOfTime(LIMIT_SECONDS, what)
        val idle = main.isIdle
        if (!idle || now - ticked >= NANOS_OF_A_TICK) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(5))
            ticked = now
        }
        if (idle) LockSupport.parkNanos(NANOS_OF_A_LOOK) else main.runOneTask()
    }
}

private const val NANOS_OF_A_TICK = 1_000_000L
private const val NANOS_OF_A_LOOK = 100_000L

/** Runs [work] off the main thread while the main thread goes on, and gives its result. */
internal fun <T> onTheSide(what: String, work: suspend () -> T): T {
    val job = CoroutineScope(Dispatchers.IO).async { work() }
    runUntil(what) { job.isCompleted }
    return runBlocking { job.await() }
}

/**
 * Ends the app without a word to it, as Android does, lets [meanwhile] change what is on the
 * phone, and starts another app on [phone]. [prepare] gets that one before it starts.
 */
@UnstableApi
internal fun startedAgain(
    old: OpenTuneApp,
    phone: Context,
    meanwhile: () -> Unit = {},
    prepare: (OpenTuneApp) -> Unit
): OpenTuneApp {
    cancelWork(AccountData::class.java, old.account)
    cancelWork(Downloads::class.java, old.downloads)
    old.background.cancel()
    assertTrue("The app has ended", AppThreads.awaitFree(LIMIT_SECONDS * 1_000L))
    old.replaceTidal(null)
    old.library.close()
    meanwhile()
    val next = OpenTuneApp()
    val itself = object : ContextWrapper(phone) {
        override fun getApplicationContext(): Context = next
    }
    ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
        .apply { isAccessible = true }.invoke(next, itself)
    prepare(next)
    next.onCreate()
    onTheSide("the start of the app") { next.account.settled() }
    return next
}

private fun cancelWork(type: Class<*>, owner: Any) = (
    type.getDeclaredField("scope").apply { isAccessible = true }.get(owner) as CoroutineScope
    ).cancel()
