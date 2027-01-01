package io.github.yyan115.opentune

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.test.internal.platform.app.ActivityInvoker
import androidx.test.platform.app.InstrumentationRegistry

/**
 * Ends the screen of a test without another screen before it.
 *
 * ActivityScenario of AndroidX Test 1.7.0 starts an empty activity over the screen of a test and
 * waits for it before it finishes the screen, because Android 10 and earlier keep a paused screen
 * under a dialog. From Android 11 on that start does nothing but take its time, a tenth of an
 * average test with a screen. AndroidX Test leaves it out since the change
 * https://github.com/android/android-test/commit/ea2ea81659, which no version has yet. This class
 * does the same and can go with the first version that has it.
 *
 * After a change of the display the screen ends the way of AndroidX Test all the same. Android 15
 * can be left without a window that has the focus by a screen that ends in the middle of a change
 * to day, and the empty activity of AndroidX Test waits until the change is taken.
 *
 * ActivityScenario takes the class from META-INF/services. Everything else is done by the
 * [invoker] of AndroidX Test, which is visible only in its own package.
 */
class DirectActivityInvoker private constructor(private val invoker: ActivityInvoker) :
    ActivityInvoker by invoker {
    // ServiceLoader calls the constructor without parameters.
    @Suppress("unused")
    constructor() : this(
        Class.forName("androidx.test.core.app.InstrumentationActivityInvoker")
            .getDeclaredConstructor().apply { isAccessible = true }.newInstance() as ActivityInvoker
    )

    /** A screen that is started for its result stands on a second one, which ends with it. */
    private var forResult = false

    override fun startActivityForResult(intent: Intent) {
        forResult = true
        invoker.startActivityForResult(intent)
    }

    override fun startActivityForResult(intent: Intent, activityOptions: Bundle?) {
        forResult = true
        invoker.startActivityForResult(intent, activityOptions)
    }

    override fun finishActivity(activity: Activity) {
        val afterAChange = DisplaySettings.takeTheChange()
        if (forResult || afterAChange || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            invoker.finishActivity(activity)
            return
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync(activity::finish)
        // A test that stopped its screen has an empty activity over it.
        activity.applicationContext.sendBroadcast(Intent(FINISH_EMPTY_ACTIVITIES))
    }

    private companion object {
        /** The word with which AndroidX Test ends its empty activities. */
        const val FINISH_EMPTY_ACTIVITIES =
            "androidx.test.core.app.InstrumentationActivityInvoker.FINISH_EMPTY_ACTIVITIES"
    }
}
