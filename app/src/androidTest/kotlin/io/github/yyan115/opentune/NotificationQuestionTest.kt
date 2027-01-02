package io.github.yyan115.opentune

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.OptionalPermissions
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The question of Android about notifications, answered as a listener answers it. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class NotificationQuestionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val name get() = instrumentation.targetContext.packageName

    @IgnorableReturnValue
    private fun forgetTheAnswers() = ScreenOverride.shell(
        "pm clear-permission-flags $name ${Manifest.permission.POST_NOTIFICATIONS} " +
            "user-set user-fixed"
    )

    private fun refusal(): AccessibilityNodeInfo? {
        val window = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        return listOf("permission_deny_button", "permission_deny_and_dont_ask_again_button")
            .firstNotNullOfOrNull { id ->
                window.findAccessibilityNodeInfosByViewId(
                    "com.android.permissioncontroller:id/$id"
                ).firstOrNull { it.isVisibleToUser }
            }
    }

    private fun refuse() {
        compose.waitUntil(20_000) { refusal() != null }
        // Android gives up on the answer to a press after five seconds, while the press can still
        // go through. So the press is over when the app is in front again.
        compose.waitUntil(20_000) {
            val _ = refusal()?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == name
        }
        compose.waitForIdle()
    }

    // Android 13 is the first that asks before an app shows notifications.
    @SdkSuppress(minSdkVersion = 33)
    @Test
    fun thePageOfAndroidOpensOnlyOnceAndroidAsksNoMore() {
        assumeTrue(
            instrumentation.targetContext.checkSelfPermission(
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        )
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        forgetTheAnswers()
        try {
            val opened = mutableListOf<String?>()
            compose.setContent {
                OpenTuneTheme("dark") {
                    Column { OptionalPermissions(openPage = { opened += it.action }) }
                }
            }
            fun pages() = opened.count { it == Settings.ACTION_APP_NOTIFICATION_SETTINGS }
            for (answer in 1..2) {
                compose.onNodeWithTag("setup-allow").performClick()
                refuse()
                assertEquals("Pages of Android after refusal $answer", 0, pages())
            }
            compose.onNodeWithTag("setup-allow").performClick()
            compose.waitUntil(20_000) { pages() == 1 }
        } finally {
            forgetTheAnswers()
        }
    }
}
