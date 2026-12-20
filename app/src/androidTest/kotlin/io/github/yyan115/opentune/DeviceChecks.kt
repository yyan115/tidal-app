package io.github.yyan115.opentune

import android.app.ActivityManager
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.playback.PlaybackService
import java.lang.ref.WeakReference
import leakcanary.AppWatcher
import leakcanary.DetectLeaksAfterTestSuccess
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * The checks that every device test passes, applied by [CheckedTestRunner]:
 * - No violation of [StrictChecks] came up while the test ran, apart from the ones that
 *   [KnownFindings] lists.
 * - After the test, no activity, view model or service that it ended is still in memory, and no
 *   player that the service released during the test. LeakCanary does this check, with its own
 *   rule, and fails the test with the path from the garbage collector to the leaked object.
 */
@UnstableApi
class DeviceChecks : TestRule {
    override fun apply(base: Statement, description: Description): Statement =
        object : Statement() {
            override fun evaluate() {
                val test = DeviceTestParts.nameOf(description)
                var failure: Throwable? = null
                try {
                    val player = WeakReference(currentPlayer())
                    DetectLeaksAfterTestSuccess("DeviceTest").apply(
                        object : Statement() {
                            override fun evaluate() {
                                base.evaluate()
                                watchReleasedPlayer(player)
                            }
                        },
                        description
                    ).evaluate()
                } catch (error: Throwable) {
                    failure = error
                }
                val problem = KnownFindings.problem(test, StrictChecks.take())
                when {
                    failure == null && problem != null -> throw problem

                    failure != null -> {
                        problem?.let(failure::addSuppressed)
                        throw failure
                    }
                }
            }
        }

    /** The player of the running service. A session gives it out on the main thread only. */
    private fun currentPlayer(): ExoPlayer? = onMain {
        PlaybackService.openSession?.player as? ExoPlayer
    }

    /**
     * The service releases its player when it ends. A player that a service released and that no
     * running service holds any more has to be unreachable when the test ends.
     */
    private fun watchReleasedPlayer(before: WeakReference<ExoPlayer?>) {
        val old = before.get() ?: return
        if (!serviceRuns() && onMain { old.isReleased }) {
            AppWatcher.objectWatcher.expectWeaklyReachable(old, "Player released during the test")
        }
    }

    @Suppress("DEPRECATION")
    private fun serviceRuns(): Boolean {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // Since Android 8 this lists the services of the caller only, which is all that is needed.
        return context.getSystemService(ActivityManager::class.java)
            .getRunningServices(Int.MAX_VALUE)
            .any { it.service.className == PlaybackService::class.java.name }
    }

    private fun <T> onMain(read: () -> T): T {
        var value: Any? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { value = read() }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }
}
