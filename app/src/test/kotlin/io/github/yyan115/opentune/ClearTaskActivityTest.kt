package io.github.yyan115.opentune

import android.os.Looper
import android.view.WindowManager
import io.github.yyan115.opentune.ui.ClearTaskActivity
import java.time.Duration
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** The screen with nothing to see that draws the app in its place on Android 16. */
@RunWith(RobolectricTestRunner::class)
class ClearTaskActivityTest {
    private fun opened() = Robolectric.buildActivity(ClearTaskActivity::class.java).setup().get()

    @Test fun theClearTaskTakesNoTouchAndLeavesOnceItIsInPlace() {
        val clear = opened()
        val flags = clear.window.attributes.flags
        assertTrue(flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
        assertTrue(flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
        clear.onEnterAnimationComplete()
        assertTrue(clear.isFinishing)
    }

    @Test fun theClearTaskLeavesWhereAndroidNeverSaysThatItIsInPlace() {
        val clear = opened()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_900))
        assertFalse(clear.isFinishing)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertTrue(clear.isFinishing)
    }
}
