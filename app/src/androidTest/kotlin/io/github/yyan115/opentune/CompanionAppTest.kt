package io.github.yyan115.opentune

import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.companion.SlowReceiver
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

private const val SLOW_MS = 12_000L

/**
 * The commands of the tests reach the stand-in while another app is slow with a broadcast. Android
 * 13 and earlier hand the background broadcasts of all apps to their receivers one after another,
 * so a slow receiver holds every broadcast behind it. An app of the system image held them for
 * 25 s on a run of Android 13, and the stand-in gave no answer in that time.
 */
@RunWith(AndroidJUnit4::class)
class CompanionAppTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val companion = CompanionApp()

    @After fun disallow() = companion.disallow()

    @Test fun aCommandGetsItsAnswerWhileAnotherAppIsSlowWithABroadcast() {
        // The first command starts the process of the stand-in, which takes its own time.
        companion.connect()
        val sent = SystemClock.elapsedRealtime()
        instrumentation.targetContext.sendBroadcast(
            Intent(SlowReceiver.ACTION)
                .setPackage(instrumentation.context.packageName)
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                .putExtra("ms", SLOW_MS)
        )
        try {
            Thread.sleep(1_000)
            val start = SystemClock.elapsedRealtime()
            val answer = companion.send("who")
            val took = SystemClock.elapsedRealtime() - start
            assertNotNull("The stand-in gave no answer behind the slow broadcast", answer)
            assertTrue("The answer took $took ms behind the slow broadcast", took < SLOW_MS / 2)
        } finally {
            // The slow receiver has returned before the next test, which may wait for a broadcast.
            SystemClock.sleep(maxOf(0L, sent + SLOW_MS + 2_000 - SystemClock.elapsedRealtime()))
        }
    }
}
