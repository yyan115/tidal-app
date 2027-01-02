package io.github.yyan115.opentune

import android.app.ActivityManager
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.playback.PlaybackService
import org.junit.rules.ExternalResource

/**
 * Lets a test end the service of the player. Android ends no service that another process is
 * connected to, and the system interface can stay connected to the player until the phone starts
 * again.
 *
 * From Android 11 on, the system interface connects to the app of each player in the notifications
 * for a moment, to see whether it can offer the last song after a start. Two of its threads close
 * and replace that connection without a lock. When two notifications come close together, it can
 * lose an open connection, which nothing closes any more.
 *
 * So the system interface does not connect while such a test runs, which the setting of Android for
 * the last song decides, and a connection that stayed from an earlier test is closed first. The
 * [holder] is the name of the process whose connection is closed.
 */
@UnstableApi
class FreePlayerService(private val holder: String = "com.android.systemui") : ExternalResource() {
    private var found = UNSET

    public override fun before() {
        found = ScreenOverride.shell("settings get secure $LAST_SONG").trim()
        ScreenOverride.shell("settings put secure $LAST_SONG 0")
        try {
            closeWhatStays()
        } catch (kept: IllegalStateException) {
            // A rule that fails before its test is not asked to put anything back.
            after()
            throw kept
        }
    }

    private fun closeWhatStays() {
        // A connection that is not lost closes within this time.
        val end = SystemClock.elapsedRealtime() + CLOSES_MS
        while (holds()) {
            if (SystemClock.elapsedRealtime() >= end) return withoutPlayerService {}
            Thread.sleep(50)
        }
    }

    public override fun after() {
        ScreenOverride.shell(
            if (found == UNSET) {
                "settings delete secure $LAST_SONG"
            } else {
                "settings put secure $LAST_SONG $found"
            }
        )
    }

    /** Runs a [step] that ends the service. */
    fun during(step: () -> Unit) {
        before()
        try {
            step()
        } finally {
            after()
        }
    }

    /** Android lists a connected process as the service, a colon and the name of the process. */
    private fun holds() =
        "${PlaybackService::class.java.simpleName}:$holder}" in playerServiceHolders()

    private companion object {
        /** The setting of Android that offers the last song in the quick settings after a start. */
        const val LAST_SONG = "qs_media_resumption"

        /** What the command says for a setting without a value. */
        const val UNSET = "null"
        const val CLOSES_MS = 1_000L
    }
}

/**
 * Turns the service of the player off for [step] and on again. Android drops the service that runs
 * with all its connections, and does not end it. The next service releases what it left.
 */
@UnstableApi
internal fun withoutPlayerService(step: () -> Unit) {
    val app = InstrumentationRegistry.getInstrumentation().targetContext
    val service = ComponentName(app, PlaybackService::class.java)
    fun turn(state: Int) =
        app.packageManager.setComponentEnabledSetting(service, state, PackageManager.DONT_KILL_APP)

    // Android gives an app only its own services.
    @Suppress("DEPRECATION")
    fun runs() = app.getSystemService(ActivityManager::class.java)
        .getRunningServices(Int.MAX_VALUE).any { it.service == service }

    turn(PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
    try {
        // Android drops the service a moment after it is turned off.
        val end = SystemClock.elapsedRealtime() + 20_000
        while (runs()) {
            check(SystemClock.elapsedRealtime() < end) {
                "Android kept the service that was turned off. ${playerServiceHolders()}"
            }
            Thread.sleep(50)
        }
        step()
    } finally {
        turn(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
    }
}
