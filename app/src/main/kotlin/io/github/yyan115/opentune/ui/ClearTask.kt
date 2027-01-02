package io.github.yyan115.opentune.ui

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

/** How long Android takes at most to bring the app back out of the small window. */
private const val BACK_FROM_SMALL_MILLIS = 1_500L

/** How long the clear screen stays at most, also where Android never says that it is in place. */
private const val LONGEST_STAY_MILLIS = 2_000L

/**
 * Android 16 can leave the shape of the small window on an app too, and moving its task to the
 * front changes nothing there. Another task that opens over the app and closes again draws the app
 * in its place. Android gives no sign of the end of the movement, so a video screen that comes back
 * from the small window waits for it, and opens that task only when the display still does not show
 * its window whole.
 */
@Composable
internal fun RedrawFromAnotherTask(activity: Activity?, shownWhole: Boolean) {
    if (activity == null) return
    val whole by rememberUpdatedState(shownWhole)
    var wentSmall by remember { mutableStateOf(false) }
    LifecycleResumeEffect(activity) {
        onPauseOrDispose { wentSmall = activity.isInPictureInPictureMode }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(activity) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (!wentSmall) return@repeatOnLifecycle
            delay(BACK_FROM_SMALL_MILLIS)
            if (!whole && !activity.sharesTheDisplay() && activity.hasWindowFocus()) {
                activity.openClearTask()
            }
            wentSmall = false
        }
    }
}

/**
 * Whether another app has a part of the display. Android counts a small window that it wrongly
 * reports for a screen at full size as a shared one, and that one is not.
 */
internal fun Activity.sharesTheDisplay() = isInMultiWindowMode && !isInPictureInPictureMode

/** Opens the clear task, on the one version where it is the move that helps. */
private fun Activity.openClearTask() {
    if (Build.VERSION.SDK_INT != Build.VERSION_CODES.BAKLAVA) return
    startActivity(
        Intent(this, ClearTaskActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_NO_USER_ACTION
        )
    )
}

/**
 * A screen with nothing to see, in a task of its own, which leaves as soon as it is in place. It
 * takes no touch and no focus. The app below is without the focus for about a tenth of a second,
 * and the bars of the system stay as they are.
 */
class ClearTaskActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        )
        window.decorView.postDelayed(::finishAndRemoveTask, LONGEST_STAY_MILLIS)
    }

    override fun onEnterAnimationComplete() {
        super.onEnterAnimationComplete()
        finishAndRemoveTask()
    }
}
