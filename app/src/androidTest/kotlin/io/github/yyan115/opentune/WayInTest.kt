package io.github.yyan115.opentune

import android.content.Intent
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.VideoStateKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * The listener leaves the app with something open over its pages and comes back with a tap on a
 * link of TIDAL or on the notification of a download. The page that the tap asks for is in front.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class WayInTest {
    private val tidal = FakeTidal().apply {
        pages = { path, _ ->
            """{"title":"Page of $path","rows":[{"modules":[{"id":"text","type":"TEXT_BLOCK",
                "text":"A text"}]}]}"""
        }
    }
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val settled = object : ExternalResource() {
        override fun before() = app.settings.update {
            it.copy(offline = false, welcomeDone = true, setupPending = false)
        }
    }
    private val screen = createAndroidComposeRule<MainActivity>()

    private val server = VideoServer()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(EmptyPlayer())
        .around(LibraryCleanup()).around(tidal).around(server).around(settled).around(screen)
        .around(ClosedKeyboard())
    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]

    /** What the activity was started with. The test ends it, and knows it by this alone. */
    private lateinit var start: Intent

    private fun shown(text: String) =
        screen.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun plays() = screen.onAllNodes(hasTestTag("video-player")).fetchSemanticsNodes()
        .singleOrNull()?.config?.get(VideoStateKey)?.playing == true

    /**
     * Waits until the way back into the app is over. Android 13 lost the order of its windows when
     * the listener left again 0.6 s after a link, and the small window of the video stayed for
     * good, over the tests after this one as well.
     */
    private fun settle() {
        val _ = QuietScreen.settle(1_000, 20_000)
    }

    private fun openAVideo() {
        settle()
        screen.runOnIdle {
            tidal.video = server.serve(SongFiles.wav(16, 8_000, 8_000 * 60) { it % 1_000 })
            model.open(Release("55", "Video", "", type = ReleaseType.VIDEO))
        }
        screen.waitUntil(20_000) { plays() }
    }

    private fun askForAName() {
        settle()
        val mine = Release("8", "Mine", "", type = ReleaseType.PLAYLIST, ownerId = tidal.userId)
        screen.runOnIdle { model.open(mine) }
        val edit = app.getString(R.string.playlist_edit)
        screen.waitUntil(10_000) {
            screen.onAllNodes(hasTestTag("detail-list")).fetchSemanticsNodes().isNotEmpty()
        }
        screen.onNodeWithContentDescription(edit).performClick()
        screen.onNodeWithText(app.getString(R.string.action_save)).assertExists()
    }

    /** Waits for the activity alone, because nothing of the app is drawn while it is away. */
    private fun until(what: String, condition: (MainActivity) -> Boolean) {
        val activity = screen.activity
        val end = System.currentTimeMillis() + 20_000
        while (!condition(activity)) {
            check(System.currentTimeMillis() < end) {
                "$what: ${activity.lifecycle.currentState}, ${activity.isInPictureInPictureMode}"
            }
            Thread.sleep(50)
        }
    }

    /**
     * The listener leaves the app and opens another one, the settings of Android. The app stops, or
     * a video goes on in a small window. A tap that comes while the window still shrinks stays
     * without effect on Android 17, so the way out is over once the whole screen is at rest.
     */
    private fun leave() {
        val _ = ScreenOverride.shell("input keyevent KEYCODE_HOME")
        until("The app stays in front") {
            it.isInPictureInPictureMode || it.lifecycle.currentState == Lifecycle.State.CREATED
        }
        // Android 14 never lets go of the small window when another app opens while the window is
        // still on its way ("Enter-PIP was started but not completed").
        val _ = QuietScreen.settle(1_000, 20_000)
        val _ = ScreenOverride.shell("am start -W -a android.settings.SETTINGS")
        val _ = QuietScreen.settle(1_000, 20_000)
    }

    private fun awaitTheApp() = until("The app does not come back") {
        !it.isInPictureInPictureMode && it.lifecycle.currentState == Lifecycle.State.RESUMED
    }

    private fun assertInFront(text: String) {
        awaitTheApp()
        screen.waitUntil(20_000) { shown(text) }
        screen.waitForIdle()
        assertEquals("The windows", 1, screen.onAllNodes(isRoot()).fetchSemanticsNodes().size)
        val videos = screen.onAllNodes(hasTestTag("video-player")).fetchSemanticsNodes()
        assertEquals("The videos over the page", 0, videos.size)
    }

    @Before fun remember() {
        start = Intent(screen.activity.intent)
    }

    @After fun close() {
        // The screen lets go of a player here, on the main thread. What is left when the rule ends
        // runs on the thread of the test, which the player refuses.
        screen.runOnIdle {
            model.closeVideo()
            screen.activity.intent = start
        }
        screen.waitForIdle()
        val _ = ScreenOverride.shell("am force-stop com.android.settings")
    }

    private fun link(path: String) = "-a ${Intent.ACTION_VIEW} -c ${Intent.CATEGORY_BROWSABLE} " +
        "-d https://tidal.com/$path ${app.packageName}"

    /** Leaves the app and comes back with a link to an artist that TIDAL does not know. */
    private fun comeBackWithALinkThatLeadsNowhere() {
        leave()
        val _ = ScreenOverride.shell("am start ${link("artist/404")}")
        awaitTheApp()
        screen.waitUntil(20_000) {
            model.state.value.message == app.getString(R.string.link_failed)
        }
    }

    // Fixes: Player, menu or Settings closed by a TIDAL link that cannot be opened
    @Test fun aLinkThatLeadsNowhereTakesNoVideoAndNoHalfTypedNameAway() {
        val message = app.getString(R.string.link_failed)
        tidal.refuse = "artists/404" to 404
        openAVideo()
        comeBackWithALinkThatLeadsNowhere()
        screen.waitUntil(10_000) { plays() }
        assertEquals("The message below the video", false, shown(message))
        screen.runOnIdle { model.closeVideo() }
        screen.waitUntil(10_000) { shown(message) }
        screen.waitUntil(20_000) { model.state.value.message == null }

        askForAName()
        screen.onNode(hasSetTextAction()).performTextReplacement("Half a na")
        comeBackWithALinkThatLeadsNowhere()
        screen.onNode(hasSetTextAction()).assertTextContains("Half a na")
        screen.onNodeWithText(app.getString(R.string.action_cancel)).performClick()
        screen.waitUntil(10_000) { shown(message) }
    }

    /** The listener leaves a name half typed, and the answer for a link comes. */
    // Fixes: Half-typed name lost when a TIDAL link was opened
    @Test fun aLinkLeavesAHalfTypedNameAndOpensWhenItsQuestionCloses() {
        val page = "Page of pages/artist"
        askForAName()
        screen.onNode(hasSetTextAction()).performTextReplacement("Half a na")
        leave()
        val _ = ScreenOverride.shell("am start ${link("artist/77")}")
        awaitTheApp()
        screen.waitUntil(20_000) { model.state.value.waitingLink != null }
        screen.onNode(hasSetTextAction()).assertTextContains("Half a na")
        assertEquals("The page before the name is done", false, shown(page))
        screen.onNodeWithText(app.getString(R.string.action_cancel)).performClick()
        assertInFront(page)
    }

    // Fixes: Page of a TIDAL link or a notification hidden behind a music video, a menu or a dialog
    @Test fun aLinkAndANotificationShowTheirPageOverAVideoAndOverAQuestion() {
        val link = link("artist/77")
        val downloads = "-n ${app.packageName}/${MainActivity::class.java.name} " +
            "--ez ${MainActivity.EXTRA_DOWNLOAD_QUEUE} true"
        val ways = mapOf(
            link to "Page of pages/artist",
            downloads to app.getString(R.string.downloads_queue_title)
        )
        for ((tap, page) in ways) {
            for (open in listOf(::openAVideo, ::askForAName)) {
                open()
                leave()
                val _ = ScreenOverride.shell("am start $tap")
                assertInFront(page)
                // Back leaves the list of the downloads, which is no page of its own.
                screen.runOnIdle {
                    screen.activity.onBackPressedDispatcher.onBackPressed()
                    model.closeAll()
                }
            }
        }
    }
}
