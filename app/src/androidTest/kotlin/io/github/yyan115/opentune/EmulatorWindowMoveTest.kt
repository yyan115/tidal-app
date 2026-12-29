package io.github.yyan115.opentune

import android.app.Dialog
import android.os.Build
import android.os.ParcelFileDescriptor
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Android 10 gives a window that moves no position while window animations are off. Its display
 * service ends now and then while it reads such a window, and the whole system with it. So the
 * emulator of Android 10 keeps its window animations on, see scripts/set_animations.sh.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(maxSdkVersion = Build.VERSION_CODES.Q)
class EmulatorWindowMoveTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    ).bufferedReader().use { it.readText() }

    @Test fun aWindowThatMovesKeepsAPosition() {
        lateinit var dialog: Dialog
        compose.runOnUiThread {
            dialog = Dialog(compose.activity)
            dialog.setContentView(View(compose.activity))
            dialog.show()
        }
        try {
            // A dialog stands in the middle, so each change of its size moves it.
            repeat(MOVES) { move ->
                compose.runOnUiThread {
                    val size = SIZE + move % 2 * SIZE / 2
                    dialog.window!!.setLayout(size, size)
                }
                repeat(LOOKS) {
                    assertFalse(
                        "A window has no position after move $move. The window animations of " +
                            "this emulator are off, see scripts/set_animations.sh.",
                        NO_POSITION in shell("dumpsys input")
                    )
                }
            }
        } finally {
            compose.runOnUiThread { dialog.dismiss() }
        }
    }

    private companion object {
        const val MOVES = 100
        const val LOOKS = 3
        const val SIZE = 400

        // What Android makes of a position that is no number.
        const val NO_POSITION = "frame=[${Int.MIN_VALUE},"
    }
}
