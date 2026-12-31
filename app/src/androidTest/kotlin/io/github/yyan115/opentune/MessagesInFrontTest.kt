package io.github.yyan115.opentune

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** An answer of the app shows in the window that the listener looks at. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class MessagesInFrontTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val file by lazy { File(app.filesDir, "messages-in-front.flac") }
    private val song by lazy {
        Track(
            "local:message",
            "Answer",
            "Artist",
            localUri = Uri.fromFile(file).toString(),
            addedAt = 1
        )
    }

    private val start = object : ExternalResource() {
        override fun before() {
            instrumentation.context.assets.open("night-walk.flac").use { input ->
                file.outputStream().use(input::copyTo)
            }
            app.library.save(song)
            val _ = app.library.createPlaylist("Walks")
            app.settings.update {
                it.copy(offline = false, welcomeDone = true, setupPending = false)
            }
        }

        override fun after() {
            val _ = file.delete()
            app.sessions.clearPkce()
        }
    }
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(EmptyPlayer())
        .around(LibraryCleanup()).around(start).around(compose).around(ClosedKeyboard())

    private fun text(id: Int, vararg values: Any) = app.getString(id, *values)

    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    private fun waitFor(matcher: SemanticsMatcher) = compose.waitUntil(20_000) {
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    }

    private fun tap(label: String) {
        val button = hasText(label) and hasClickAction()
        waitFor(button)
        compose.onNode(button).performClick()
    }

    /** The browser comes back to the app with a sign-in that the listener declined on TIDAL. */
    private fun assertTheDeclinedSignInIsSaid() {
        compose.waitForIdle()
        val state = compose.runOnIdle { model.beginBrowserLogin().state }
        compose.runOnIdle {
            model.completeBrowserLogin("tidal://login/auth?error=access_denied&state=$state")
        }
        val said = hasText(text(R.string.error_sign_in_declined))
        waitFor(said)
        compose.onNode(said).assertIsDisplayed()
    }

    // Fixes: Failed sign-in on the first screen without a message
    @Test fun aSignInThatFailsOnTheWelcomeScreenSaysWhy() {
        app.settings.update { it.copy(welcomeDone = false) }
        assertTheDeclinedSignInIsSaid()
    }

    // Fixes: Failed sign-in on the first screen without a message
    @Test fun aSignInThatFailsOnThePermissionsPageSaysWhy() {
        app.settings.update { it.copy(setupPending = true) }
        assertTheDeclinedSignInIsSaid()
    }

    private fun rootOf(node: SemanticsNode) = node.root

    private fun openPlayer() {
        compose.waitUntil(20_000) { model.state.value.playback.known }
        compose.runOnIdle { model.play(listOf(song), 0, "Test list") }
        compose.waitUntil(20_000) {
            compose.onAllNodesWithTag("mini-player").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("mini-player").performClick()
        compose.waitUntil(20_000) {
            compose.onAllNodesWithContentDescription(text(R.string.player_close))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    // Fixes: Messages hidden behind the full player and behind sheets
    @Test fun theFullPlayerShowsTheAnswerToItsMenu() {
        openPlayer()
        compose.onNodeWithContentDescription(text(R.string.player_track_options))
            .performClick()
        tap(text(R.string.playlist_add))
        // The playlist of the sheet is the node that was drawn last.
        val walks = hasText("Walks") and hasClickAction()
        waitFor(walks)
        compose.onAllNodes(walks).onLast().performClick()
        waitFor(hasText(text(R.string.notify_added_to, "Walks")))
        val player = compose.onNodeWithContentDescription(text(R.string.player_close))
            .fetchSemanticsNode()
        val said = compose.onNodeWithText(text(R.string.notify_added_to, "Walks"))
        assertSame(
            "The message lies behind the player",
            rootOf(player),
            rootOf(said.fetchSemanticsNode())
        )
        said.assertIsDisplayed()
    }

    // Fixes: Messages hidden behind the full player and behind sheets
    @Test fun theQueueShowsTheAnswerToSaving() {
        openPlayer()
        val queue = hasText("${text(R.string.queue_title)} · 1") and hasClickAction()
        waitFor(queue)
        compose.onNode(queue).performClick()
        tap(text(R.string.queue_save))
        val name = hasSetTextAction() and hasAnyAncestor(hasTestTag("app-dialog"))
        compose.onNode(name).performTextClearance()
        compose.onNode(name).performTextInput("Evening")
        tap(text(R.string.action_create))
        // The message goes after a few seconds, so it is looked for at once.
        val saved = hasText(
            app.resources.getQuantityString(R.plurals.notify_queue_saved, 1, 1, "Evening")
        )
        waitFor(saved)
        val window = rootOf(compose.onNodeWithTag("queue-sheet").fetchSemanticsNode())
        val said = compose.onNode(saved).fetchSemanticsNode()
        assertSame("The message lies behind the queue", window, rootOf(said))
    }
}
