package io.github.yyan115.opentune

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import androidx.activity.result.ActivityResultRegistry
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The debug log saved to a file that was picked while Android had removed the screen. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class LogFileAfterARebuildTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp

    /** The number under which the screen waits for the answer of its latest question. */
    @Suppress("UNCHECKED_CAST")
    private fun latestQuestion(registry: ActivityResultRegistry): Int {
        fun field(name: String) = ActivityResultRegistry::class.java.getDeclaredField(name)
            .apply { isAccessible = true }
            .get(registry)
        val asked = field("launchedKeys") as List<String>
        return (field("keyToRc") as Map<String, Int>).getValue(asked.last())
    }

    private fun openTheLog() {
        compose.onNodeWithContentDescription(app.getString(R.string.nav_settings)).performClick()
        val row = app.getString(R.string.debug_log)
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText(row))
        compose.onNodeWithText(row).performClick()
        compose.waitUntil(20_000) {
            compose.onAllNodes(hasText(row)).fetchSemanticsNodes().isNotEmpty() &&
                SemanticsProperties.Disabled !in
                compose.onNodeWithTag("debug-log-save").fetchSemanticsNode().config
        }
    }

    @Test fun theFileIsWrittenByTheScreenThatIsBuiltAgain() {
        compose.runOnIdle {
            val settings = app.settings.state.value
            app.settings.update { settings.copy(welcomeDone = true, offline = false) }
        }
        val file = File(app.cacheDir, "picked-log.txt").apply { delete() }
        // The file picker of Android is not opened, and its answer is given below.
        val question = IntentFilter(Intent.ACTION_CREATE_DOCUMENT).apply {
            addDataType("text/plain")
        }
        val picker = instrumentation.addMonitor(
            question,
            null as Instrumentation.ActivityResult?,
            true
        )
        val answers = object : Application.ActivityLifecycleCallbacks {
            var given = false

            // The new screen exists and has drawn nothing yet, as when the picker closes.
            override fun onActivityCreated(activity: Activity, state: Bundle?) {
                if (activity !is MainActivity || state == null || given) return
                given = true
                val registry = activity.activityResultRegistry
                val picked = Intent().setData(Uri.fromFile(file))
                val _ = registry.dispatchResult(
                    latestQuestion(registry),
                    Activity.RESULT_OK,
                    picked
                )
            }

            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        try {
            openTheLog()
            compose.onNodeWithTag("debug-log-save").performClick()
            compose.waitUntil(10_000) { picker.hits == 1 }
            app.registerActivityLifecycleCallbacks(answers)
            compose.activityRule.scenario.recreate()
            compose.waitUntil(20_000) { file.length() > 0 }
        } finally {
            app.unregisterActivityLifecycleCallbacks(answers)
            instrumentation.removeMonitor(picker)
            file.delete()
        }
    }
}
