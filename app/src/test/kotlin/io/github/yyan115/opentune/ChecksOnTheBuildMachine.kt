package io.github.yyan115.opentune

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.rules.ExternalResource
import org.robolectric.annotation.GraphicsMode
import org.robolectric.config.ConfigurationRegistry
import org.robolectric.shadows.ShadowBuild

/**
 * Lets the accessibility checks read a Compose screen on the build machine. A test of Robolectric
 * that asks for the checks has this rule.
 *
 * The framework of the checks reads a screen from the information that Android gives to a screen
 * reader. On Robolectric, which it knows by the fingerprint of the device, it reads the views
 * instead. A Compose screen is one view for it, so the checks found nothing and every screen
 * passed. Robolectric gives the information as Android does, so the device has another fingerprint
 * while the checks read the screen. Roborazzi does the same for its own checks.
 *
 * Android gives the information of a window that is shown only, and with the older graphics of
 * Robolectric no window is.
 */
class ChecksOnTheBuildMachine : ExternalResource() {
    private val before = AccessibilityChecks.start

    override fun before() {
        assertEquals(
            "The checks read nothing without the graphics of Android",
            GraphicsMode.Mode.NATIVE,
            ConfigurationRegistry.get(GraphicsMode.Mode::class.java)
        )
        AccessibilityChecks.start = { checks ->
            val fingerprint = Build.FINGERPRINT
            ShadowBuild.setFingerprint("build machine")
            try {
                checks()
            } finally {
                ShadowBuild.setFingerprint(fingerprint)
            }
        }
    }

    override fun after() {
        AccessibilityChecks.start = before
    }
}
