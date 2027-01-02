package io.github.yyan115.opentune

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Messenger
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.companion.SlowReceiver
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A broadcast of [context] that holds the queue of Android for [millis] in a receiver of the tests.
 * The receiver tells when it has begun and when it returns.
 */
internal class SlowBroadcast(private val context: Context, private val millis: Long) {
    private val begun = CountDownLatch(1)
    private val returning = CountDownLatch(1)
    private val told = Messenger(
        Handler(Looper.getMainLooper()) { message ->
            when (message.what) {
                SlowReceiver.BEGUN -> begun.countDown()
                SlowReceiver.RETURNING -> returning.countDown()
            }
            true
        }
    )

    /** Sends the broadcast and waits until the receiver has it. */
    fun send() {
        context.sendBroadcast(
            Intent(SlowReceiver.ACTION)
                .setPackage(InstrumentationRegistry.getInstrumentation().context.packageName)
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                .putExtra("ms", millis)
                .putExtra(SlowReceiver.TOLD, told)
        )
        check(begun.await(LIMIT_MS, TimeUnit.MILLISECONDS)) { "The slow receiver did not begin" }
    }

    /** Whether the receiver has returned or is just returning. */
    val returned get() = returning.count == 0L

    /** Waits until the receiver returns, so that no later broadcast waits for it. */
    fun awaitReturn() {
        check(returning.await(millis + LIMIT_MS, TimeUnit.MILLISECONDS)) {
            "The slow receiver did not return"
        }
    }

    private companion object {
        const val LIMIT_MS = 60_000L
    }
}
