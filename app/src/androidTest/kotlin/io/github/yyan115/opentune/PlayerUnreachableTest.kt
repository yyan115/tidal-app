package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.playback.PlaybackService
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A screen that cannot reach the player service writes that. Android refuses the service when it is turned off, as a broken install would. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlayerUnreachableTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OpenTuneApp

    @Test fun aScreenThatCannotReachThePlayerIsWritten() {
        val service = ComponentName(app, PlaybackService::class.java)
        val since = System.currentTimeMillis()
        app.packageManager.setComponentEnabledSetting(service, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val line = detailOf(Fault.PLAYER_UNREACHABLE, app.faultLine(Fault.PLAYER_UNREACHABLE, since))
                assertTrue(line, line.contains("SessionToken") || line.contains("Security") || line.contains("Exception"))
                assertTrue("The screen stays open", scenario.state == androidx.lifecycle.Lifecycle.State.RESUMED)
            }
        } finally {
            app.packageManager.setComponentEnabledSetting(service, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP)
        }
    }
}
