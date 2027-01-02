package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.Intent
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.playback.PlaybackService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The service of the player ends for a test although another process stays connected to it. The car
 * of the stand-in stays connected here, as the system interface does when it loses a connection.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class FreePlayerServiceTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule(order = 0)
    val car = CompanionApp()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext
    private val carProcess get() = "${instrumentation.context.packageName}:commands"

    /** Stops the service and tells whether it has ended within [millis]. */
    private fun ends(millis: Long): Boolean {
        app.stopService(Intent().setComponent(ComponentName(app, PlaybackService::class.java)))
        val end = SystemClock.elapsedRealtime() + millis
        while (PlaybackService.openSession != null && SystemClock.elapsedRealtime() < end) {
            Thread.sleep(20)
        }
        return PlaybackService.openSession == null
    }

    private fun lastSongSetting() =
        ScreenOverride.shell("settings get secure qs_media_resumption").trim()

    @Test fun theServiceEndsAlthoughAConnectionStays() {
        car.connect()
        val seen = car.send("car-pick", "No Such Song")
        assertTrue("The car is connected: $seen", seen.orEmpty().endsWith("missing"))
        assertTrue("A connection keeps the service: ${playerServiceHolders()}", !ends(1_000))
        FreePlayerService(carProcess).during {
            Controllers().use { it.connect() }
            assertTrue("The service ends. ${playerServiceHolders()}", ends(20_000))
        }
    }

    @Test fun theSettingForTheLastSongIsOffForTheTestAndAsItWasAfterIt() {
        val found = lastSongSetting()
        FreePlayerService().during { assertEquals("0", lastSongSetting()) }
        assertEquals(found, lastSongSetting())
    }
}
