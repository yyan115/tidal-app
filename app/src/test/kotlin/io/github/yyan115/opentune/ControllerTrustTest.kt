package io.github.yyan115.opentune

import io.github.yyan115.opentune.playback.isHiddenAppWithNotificationAccess
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which controller that the media library calls untrusted is let in: an app with notification
 * access that Android hides from this app.
 */
class ControllerTrustTest {
    private val watchApp = "nodomain.freeyourgadget.gadgetbridge"
    private val withNotificationAccess = setOf(watchApp, "com.example.launcher")

    @Test fun aHiddenAppWithNotificationAccessIsLetIn() {
        assertTrue(
            isHiddenAppWithNotificationAccess(
                watchApp,
                withNotificationAccess,
                visibleAppsOfCaller = emptyList()
            )
        )
    }

    @Test fun anAppWithoutNotificationAccessStaysOut() {
        assertFalse(
            isHiddenAppWithNotificationAccess(
                "com.example.other",
                withNotificationAccess,
                visibleAppsOfCaller = emptyList()
            )
        )
        assertFalse(
            isHiddenAppWithNotificationAccess(
                watchApp,
                emptySet(),
                visibleAppsOfCaller = emptyList()
            )
        )
    }

    @Test fun aVisibleCallerThatNamesAnAppWithNotificationAccessStaysOut() {
        assertFalse(
            isHiddenAppWithNotificationAccess(
                watchApp,
                withNotificationAccess,
                visibleAppsOfCaller = listOf("com.example.pretender")
            )
        )
    }

    @Test fun aVisibleAppIsLeftToTheMediaLibrary() {
        // The media library can look a visible app up, so its answer stands.
        assertFalse(
            isHiddenAppWithNotificationAccess(
                watchApp,
                withNotificationAccess,
                visibleAppsOfCaller = listOf(watchApp)
            )
        )
    }
}
