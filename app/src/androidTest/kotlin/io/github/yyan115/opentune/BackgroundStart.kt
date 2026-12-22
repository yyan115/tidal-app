package io.github.yyan115.opentune

import android.app.ActivityOptions
import android.os.Build
import android.os.Bundle

/**
 * The options for sending a PendingIntent that may open an activity, as the system does for a tap
 * on a notification. Android 14 and later refuse the start of an activity from the background
 * unless the sender asks for it.
 */
object BackgroundStart {
    /**
     * Android 36 replaced the mode that allows a start with two modes, and the one that allows a
     * start at any time is used from there. Android 34 and 35 know only the old mode, which is
     * deprecated from Android 36 on. The call of it runs on those two versions only, so the
     * deprecation does not apply to it.
     */
    @Suppress("DEPRECATION")
    fun options(): Bundle? = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA ->
            ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
            ).toBundle()

        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
            ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            ).toBundle()

        else -> null
    }
}
