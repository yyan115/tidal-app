package io.github.yyan115.opentune

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.Lifecycle
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.ui.DebugLogActions
import io.github.yyan115.opentune.ui.DebugLogState
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.OptionalPermissions
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

/**
 * What the listener is told, and which pages of Android the app sends them to.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h852dp-xhdpi")
class MessagesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val stage = AppStage(compose) { compose.activity }
    private val model get() = stage.model

    @Before fun open() = stage.start()

    @After fun close() = stage.close()

    private fun words(id: Int, vararg values: Any) = compose.onNodeWithText(stage.text(id, *values))

    private fun there(text: String) =
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun untilThere(text: String) = stage.until("\"$text\" is on the screen") { there(text) }

    private val file = Uri.parse("content://files/opentune-log.txt")

    /** The listener picks the file in the file picker of Android. */
    private fun pick() {
        val picker = shadowOf(compose.activity).nextStartedActivityForResult
        compose.runOnIdle {
            shadowOf(compose.activity)
                .receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(file))
        }
    }

    private fun writes(stream: OutputStream) =
        shadowOf(compose.activity.contentResolver).registerOutputStreamSupplier(file) { stream }

    /** A message that waits for the listener is not lost to the next one. */
    @Test fun aWaitingMessageStaysWhenAnotherOneComes() {
        stage.show()
        val waiting = stage.text(R.string.notify_library_damaged)
        // Something of Android is in front of the app.
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.runOnIdle { model.notify(waiting, waits = true) }
        compose.runOnIdle { model.notify(stage.text(R.string.notify_backup_saved)) }
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        untilThere(waiting)
    }

    /** The message of the first sign-in comes after the permissions page, and not over it. */
    @Test fun theSignInIsSaidOnceContinueWasTapped() {
        val key = javax.crypto.KeyGenerator.getInstance("AES").generateKey()
        ReflectionHelpers.setField(
            stage.app,
            "sessions\$delegate",
            lazyOf(SecureSessionStore(stage.app) { key })
        )
        stage.instead = { line ->
            MockResponse().takeIf { "oauth" in line }
                ?.setBody("""{"access_token":"a","refresh_token":"r","expires_in":3600}""")
                ?: MockResponse().takeIf { "GET sessions" in line }
                    ?.setBody("""{"userId":9,"countryCode":"US"}""")
        }
        stage.show()
        val connected = stage.text(R.string.settings_connected)
        compose.runOnIdle {
            val login = model.beginBrowserLogin()
            model.completeBrowserLogin("tidal://login/auth?code=1&state=${login.state}")
        }
        stage.until("the permissions page") {
            !model.state.value.signingIn && there(stage.text(R.string.setup_continue))
        }
        assertFalse("The message lies over the page", there(connected))
        compose.onNodeWithText(stage.text(R.string.setup_continue)).performClick()
        untilThere(connected)
    }

    /** A message that waits does not lie over the button of the first screens. */
    @Test fun aWaitingMessageWaitsForTheFirstScreensToGo() {
        compose.runOnIdle { stage.app.settings.update { it.copy(setupPending = true) } }
        stage.show(wait = false)
        val waiting = stage.text(R.string.notify_library_damaged)
        compose.runOnIdle { model.notify(waiting, waits = true) }
        compose.waitForIdle()
        assertFalse("The message lies over the first screen", there(waiting))
        compose.onNodeWithText(stage.text(R.string.setup_continue)).performClick()
        untilThere(waiting)
    }

    // Fixes: No message when the debug log cannot be saved
    // Fixes the kind (table): No message when the debug log cannot be saved
    @Test fun aDebugLogThatIsNotWrittenIsSaid() {
        stage.show()
        compose.onNodeWithContentDescription(stage.text(R.string.nav_settings)).performClick()
        val row = stage.text(R.string.debug_log)
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText(row))
        compose.onNodeWithText(row).performClick()
        stage.until("the log is read") {
            SemanticsProperties.Disabled !in
                compose.onNodeWithTag("debug-log-save").fetchSemanticsNode().config
        }
        val full = object : OutputStream() {
            override fun write(byte: Int) = throw IOException("No space left")
        }
        for (stream in listOf<OutputStream?>(full, null)) {
            compose.runOnIdle { model.messageShown() }
            // A folder of a cloud can refuse the file, and the storage can be full.
            shadowOf(compose.activity.contentResolver).registerOutputStreamSupplier(file) {
                stream ?: throw SecurityException("Refused")
            }
            compose.onNodeWithTag("debug-log-save").performClick()
            pick()
            stage.until("the message") {
                there(stage.text(R.string.page_error_generic))
            }
        }
    }

    @Test fun theFileIsWrittenWhenTheScreenWasBuiltAgainBeforeTheLogWasRead() {
        val written = ByteArrayOutputStream()
        val state = DebugLogState()
        val entry = DebugLog.Entry(DebugLog.Category.APP, 1_000, "started")
        state.entries = listOf(entry)
        compose.setContent { OpenTuneTheme("dark") { Row { DebugLogActions(state) } } }
        writes(written)
        compose.onNodeWithTag("debug-log-save").performClick()
        // Android built the screen again behind the picker, and the log is not read yet.
        compose.runOnIdle { state.entries = null }
        pick()
        compose.waitForIdle()
        compose.runOnIdle { state.entries = listOf(entry) }
        stage.until("the log is in the file") { "started" in written.toString() }
    }

    // Fixes: Removing a saved song without a connection saying that it was saved
    // Fixes the kind (table): Removing a saved song without a connection saying that it was saved
    @Test fun theMessageOfAHeartSaysWhatWasDone() {
        stage.saved += 1
        stage.show()
        words(R.string.nav_library).performClick()
        untilThere("Song 1")
        stage.lost = true
        val reason = stage.text(R.string.error_connection)
        val savedButNotSent = stage.text(R.string.notify_saved_local_failed, reason)
        compose.onNodeWithContentDescription(stage.text(R.string.track_options, "Song 1"))
            .performClick()
        // The listener removes a song, and then saves one.
        val changes = listOf(
            reason to {
                val _ = words(R.string.track_unsave).performClick()
            },
            savedButNotSent to {
                val _ = compose.runOnIdle { model.favorite(Track("2", "Song 2", "Someone")) }
            }
        )
        for ((expected, change) in changes) {
            compose.runOnIdle { model.messageShown() }
            change()
            stage.until("the message") { reason in model.state.value.message.orEmpty() }
            assertEquals(expected, model.state.value.message)
        }
    }

    // Fixes: Android settings opening after notifications were refused twice
    // Fixes the kind (table): Android settings opening after notifications were refused twice
    @Test fun thePageOfAndroidOpensOnlyWhenAndroidAsksNoMore() {
        val opened = mutableListOf<String?>()
        compose.setContent {
            OpenTuneTheme("dark") {
                Column { OptionalPermissions(openPage = { opened += it.action }) }
            }
        }
        val permission = Manifest.permission.POST_NOTIFICATIONS
        fun explains(yes: Boolean) = shadowOf(compose.activity.packageManager)
            .setShouldShowRequestPermissionRationale(permission, yes)
        // What Android says before and after each refusal: the first one, the second one, and a
        // tap after which it shows no question.
        val refusals = listOf(false to true, true to false, false to false)
        val pages = refusals.map { (before, after) ->
            explains(before)
            compose.onNodeWithTag("setup-allow").performClick()
            compose.waitForIdle()
            val request = shadowOf(compose.activity).lastRequestedPermission
            explains(after)
            compose.runOnIdle {
                val results = Intent().putExtra(
                    RequestMultiplePermissions.EXTRA_PERMISSION_GRANT_RESULTS,
                    intArrayOf(PackageManager.PERMISSION_DENIED)
                )
                val _ = compose.activity.activityResultRegistry
                    .dispatchResult(request.requestCode, Activity.RESULT_OK, results)
            }
            compose.waitForIdle()
            // The result came past the activity, which would refuse the next request otherwise.
            ReflectionHelpers.setField(
                Activity::class.java,
                compose.activity,
                "mHasCurrentPermissionsRequest",
                false
            )
            opened.count { it == Settings.ACTION_APP_NOTIFICATION_SETTINGS }
        }
        assertEquals("Pages of Android opened after each refusal", listOf(0, 0, 1), pages)
    }
}
