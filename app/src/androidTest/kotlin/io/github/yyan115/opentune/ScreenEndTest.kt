package io.github.yyan115.opentune

import android.app.PictureInPictureParams
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.internal.platform.app.ActivityInvoker
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.companion.BackdropActivity
import io.github.yyan115.opentune.companion.DialogActivity
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** The end of the screen of a test, which every test with a screen waits for. */
class ScreenEndTest {
    @get:Rule(order = -3)
    val display = DisplaySettings()

    @get:Rule val cleanup = LibraryCleanup()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val testApp = instrumentation.context.packageName

    private fun close(over: (ActivityScenario<ComponentActivity>) -> Unit = {}): ComponentActivity {
        lateinit var screen: ComponentActivity
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { screen = it }
            over(scenario)
            scenario.close()
            assertEquals(Lifecycle.State.DESTROYED, stateOf(screen))
        }
        return screen
    }

    /**
     * Android 10 needs the other screen, so there it is counted. A version of AndroidX Test that
     * renames its word for it fails on Android 10 and does not pass on the others by its silence.
     */
    @Test fun aScreenEndsWithoutAnotherOneBeforeIt() {
        val others = emptyActivitiesOfAScreenThatEnds()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            awaitOne(others)
        } else {
            assertEquals("Empty activities over the screen", 0, others.get())
        }
    }

    /**
     * Android 15 was left without a window with the focus by a screen that ended in the middle of a
     * change to day, so a screen that ends after a change has the empty activity before it.
     */
    @Test fun aScreenThatEndsAfterAChangeOfTheNightHasAnotherOneBeforeIt() {
        display.night(true)
        display.night(false)
        awaitOne(emptyActivitiesOfAScreenThatEnds())
    }

    private fun awaitOne(others: AtomicInteger) {
        val end = System.currentTimeMillis() + LIMIT_MILLIS
        while (others.get() == 0 && System.currentTimeMillis() < end) Thread.sleep(50)
        assertTrue("The empty activity before the screen was not heard", others.get() > 0)
    }

    /** Ends a screen, and counts the empty activities that show themselves, also later ones. */
    private fun emptyActivitiesOfAScreenThatEnds(): AtomicInteger {
        val others = AtomicInteger()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val _ = others.incrementAndGet()
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(EMPTY_ACTIVITY_RESUMED),
            ContextCompat.RECEIVER_EXPORTED
        )
        try {
            assertTrue("The screen is still there", close().isDestroyed)
            // The word that an empty activity shows itself arrives with the ones after it.
            instrumentation.waitForIdleSync()
        } finally {
            context.unregisterReceiver(receiver)
        }
        return others
    }

    /** A method that a later AndroidX Test adds would go past this class without a sound. */
    @Test fun theInvokerDoesAllThatTheOneOfAndroidXDoes() {
        val original = Class.forName("androidx.test.core.app.InstrumentationActivityInvoker")
        fun Class<*>.declares(method: Method) = declaredMethods.any {
            it.name == method.name && it.parameterTypes.contentEquals(method.parameterTypes)
        }
        assertEquals(
            "DirectActivityInvoker passes these on to nobody, add them there",
            emptyList<String>(),
            ActivityInvoker::class.java.methods
                .filter { original.declares(it) }
                .filterNot { DirectActivityInvoker::class.java.declares(it) }
                .map { it.name }
        )
    }

    @Test fun aScreenThatWasBuiltAgainEnds() {
        val _ = close { it.recreate() }
    }

    @Test fun aStoppedScreenEnds() {
        assumeTrue(
            "AndroidX Test takes 45 seconds to end a stopped screen of Android 10",
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        )
        val _ = close { it.moveToState(Lifecycle.State.CREATED) }
    }

    @Test fun aPausedScreenEnds() {
        val _ = close { it.moveToState(Lifecycle.State.STARTED) }
    }

    @Test fun aScreenOfAPhoneThatIsAsleepEnds() {
        try {
            val _ = close {
                val _ = ScreenOverride.shell("input keyevent KEYCODE_SLEEP")
                awaitStopped(it)
            }
        } finally {
            val _ = ScreenOverride.shell("input keyevent KEYCODE_WAKEUP")
            val _ = ScreenOverride.shell("wm dismiss-keyguard")
        }
    }

    @Test fun aScreenInASmallWindowEnds() {
        assumeTrue(
            "This phone shows no small window",
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        )
        val app = context.applicationContext as OpenTuneApp
        app.settings.update { it.copy(welcomeDone = true, setupPending = false, offline = true) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var screen: MainActivity
            scenario.onActivity {
                screen = it
                val small = PictureInPictureParams.Builder().build()
                assertTrue("No small window", it.enterPictureInPictureMode(small))
            }
            awaitOnTop("BackdropActivity", "Launcher")
            scenario.close()
            assertEquals(Lifecycle.State.DESTROYED, stateOf(screen))
        }
    }

    /** A screen that ended itself takes AndroidX Test 45 seconds to close, so it stays. */
    @Test fun aScreenStartedForAResultEnds() {
        ActivityScenario.launchActivityForResult(ComponentActivity::class.java).use { scenario ->
            lateinit var screen: ComponentActivity
            scenario.onActivity { screen = it }
            scenario.close()
            assertEquals(Lifecycle.State.DESTROYED, stateOf(screen))
        }
    }

    @Test fun aScreenUnderADialogOfAnotherAppEnds() {
        // The dialog stays until the test ends it, so it lies over the screen while that ends.
        try {
            val screen = close {
                context.startActivity(DialogActivity.start(testApp, DIALOG_MILLIS))
                awaitOnTop("DialogActivity")
            }
            assertTrue("The screen is still there", screen.isDestroyed)
            // Android 10 brings the empty activity of AndroidX Test in front of the dialog.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                assertTrue("The dialog went by itself: ${top()}", "DialogActivity" in top())
            }
        } finally {
            context.startActivity(DialogActivity.start(testApp, 0))
        }
        awaitOnTop("BackdropActivity", "Launcher")
    }

    @Test fun theRunnerHasShownTheBackdrop() {
        // A test that went to the home screen has put that before it.
        assertTrue("BackdropActivity" in ScreenOverride.shell("dumpsys activity activities"))
    }

    @Test fun theBackdropIsBehindTheScreenOfATest() {
        BackdropActivity.show(context, testApp)
        awaitOnTop("BackdropActivity")
        val _ = close()
        awaitOnTop("BackdropActivity")
    }

    /** Waits until one of the [screens] is the one that Android shows on top. */
    private fun awaitOnTop(vararg screens: String) {
        val end = System.currentTimeMillis() + LIMIT_MILLIS
        var top = top()
        while (screens.none { it in top }) {
            assertTrue("On top is $top", System.currentTimeMillis() < end)
            Thread.sleep(50)
            top = top()
        }
    }

    private fun awaitStopped(scenario: ActivityScenario<ComponentActivity>) {
        lateinit var screen: ComponentActivity
        scenario.onActivity { screen = it }
        val end = System.currentTimeMillis() + LIMIT_MILLIS
        while (stateOf(screen) != Lifecycle.State.CREATED) {
            assertTrue("The screen did not stop", System.currentTimeMillis() < end)
            Thread.sleep(50)
        }
    }

    private fun top() = ScreenOverride.shell("dumpsys activity activities").lineSequence()
        .firstOrNull { "ResumedActivity" in it }.orEmpty().trim()

    private companion object {
        const val EMPTY_ACTIVITY_RESUMED =
            "androidx.test.core.app.InstrumentationActivityInvoker.EMPTY_ACTIVITY_RESUMED"
        const val DIALOG_MILLIS = 60_000
        const val LIMIT_MILLIS = 20_000L
    }
}
