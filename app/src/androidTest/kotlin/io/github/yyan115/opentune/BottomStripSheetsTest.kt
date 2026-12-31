package io.github.yyan115.opentune

import android.net.Uri
import android.os.Build
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * With the three-button navigation, the strip behind the buttons has no band of another colour
 * behind a sheet or a pop-up either.
 *
 * Each window can let Android draw a veil over the strip, a dark one in a dark theme and a light
 * one in a light theme. The tests use a theme of each kind in which it shows. In the theme Dark it
 * changes the strip by 9 of 255 at the most, and [BottomStrip.problem] allows 10.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class BottomStripSheetsTest {
    @get:Rule(order = -3)
    val display = DisplaySettings()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val failures = mutableListOf<String>()
    private lateinit var tracks: List<Track>

    @Before fun prepare() {
        DisplaySettings.noButtons.let { assumeTrue(it, it == null) }
        SystemBarWindows.settleAfter { display.show(DisplaySettings.Edge.BUTTONS) }
        val file = File(app.filesDir, "strip-test.flac")
        InstrumentationRegistry.getInstrumentation().context.assets.open(
            "night-walk.flac"
        ).use { input -> file.outputStream().use(input::copyTo) }
        tracks = (1..4).map {
            Track(
                "local:strip-$it",
                "Strip Song $it",
                "Strip test",
                "Local audio checks",
                durationMs = 30_000,
                localUri = Uri.fromFile(file).toString(),
                quality = "FLAC"
            )
        }
        tracks.forEach(app.library::save)
        compose.runOnIdle {
            model.settings {
                it.copy(welcomeDone = true, offline = false, visualizer = false)
            }
        }
    }

    @After fun clean() {
        compose.runOnIdle { model.stopPlayback() }
        if (::tracks.isInitialized) tracks.forEach { app.library.removeLocal(it.id) }
    }

    private fun check(name: String) {
        compose.waitForIdle()
        var height = 0
        compose.runOnIdle {
            height = ViewCompat.getRootWindowInsets(
                compose.activity.window.decorView
            )?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom
                ?: 0
        }
        val density = compose.activity.resources.displayMetrics.density
        assumeTrue(
            "The phone shows no bar of three buttons, because its inset is ${height / density} dp, so there is no strip to check",
            height >= 40 * density
        )
        // A sheet that has just opened is on its way for a moment. A screen that never rests,
        // such as one with a song that plays, is read once every window has drawn.
        val bitmap = DisplayPicture.still(compose) ?: run {
            val _ = DisplayPicture.drawFrame(compose, 2_000)
            DisplayPicture.ofTheApp()
        }
        try {
            BottomStrip.problem(bitmap, height)?.let { failures += "$name: $it" }
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * Back, once the window of the sheet with [tag] has the focus, so that the key reaches it and
     * not a window that is closing above it. A sheet can leave nothing outside it to tap.
     */
    private fun back(tag: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().any {
                (it.root as ViewRootForTest).view.hasWindowFocus()
            }
        }
        InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(
            android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
        )
    }

    private fun clickText(text: String) {
        compose.waitUntil(8_000) {
            compose.onAllNodes(
                hasText(text) and hasClickAction()
            ).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodes(hasText(text) and hasClickAction()).onFirst().performClick()
    }

    private fun useTheme(theme: String) =
        compose.runOnIdle { model.settings { it.copy(theme = theme) } }

    /** The veil of Android is found in both themes, or the other tests could not fail. */
    @Test fun aWindowThatLetsAndroidDrawItsVeilHasABandInBothThemes() {
        compose.runOnIdle { compose.activity.window.isNavigationBarContrastEnforced = true }
        for (theme in listOf(DARK, LIGHT)) {
            useTheme(theme)
            check(theme)
        }
        val found = failures.map { it.substringBefore(':') }
        assertEquals("$failures", listOf(DARK, LIGHT), found)
    }

    @Test fun noSheetOrPopUpHasABandBehindTheButtons() = noBandIn(DARK)

    @Test fun noSheetOrPopUpHasABandBehindTheButtonsInALightTheme() = noBandIn(LIGHT)

    private fun noBandIn(theme: String) {
        useTheme(theme)
        compose.runOnIdle { model.play(tracks, 0, "Strip list") }
        compose.waitUntil(15_000) {
            model.state.value.playback.queue.size == 4 && model.state.value.playback.playing
        }
        // The menu of the player can stop the song that plays and no other one, so the queue
        // stays at this song while the test looks.
        compose.runOnIdle { model.togglePlay() }
        compose.waitUntil(15_000) { !model.state.value.playback.playing }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("mini-player").fetchSemanticsNodes().isNotEmpty()
        }
        check("small player on the page")
        compose.onNodeWithTag("mini-player").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("player-cover").fetchSemanticsNodes().isNotEmpty()
        }
        check("full player")
        // The queue sheet.
        clickText("Queue · 4")
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("queue-list").fetchSemanticsNodes().isNotEmpty()
        }
        check("queue sheet")
        compose.onNode(hasText("Clear") and hasClickAction()).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Clear the queue?").fetchSemanticsNodes().isNotEmpty()
        }
        check("clear the queue pop-up")
        compose.onNodeWithText("Cancel").performClick()
        back("queue-list")
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("queue-list").fetchSemanticsNodes().isEmpty()
        }
        // The menu of the track.
        compose.onNodeWithContentDescription("Track options").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Play next").fetchSemanticsNodes().isNotEmpty()
        }
        check("track menu")
        clickText("Stop playback")
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Stop playback?").fetchSemanticsNodes().isNotEmpty()
        }
        check("stop playback pop-up")
        compose.onNodeWithText("Cancel").performClick()
        // The audio details and the timer.
        compose.onNodeWithContentDescription("Audio details").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Audio details").fetchSemanticsNodes().size > 1 ||
                compose.onAllNodesWithTag(
                    "source-origin",
                    useUnmergedTree = true
                ).fetchSemanticsNodes().isNotEmpty()
        }
        check("audio details sheet")
        back("source-origin")
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag(
                "source-origin",
                useUnmergedTree = true
            ).fetchSemanticsNodes().isEmpty()
        }
        assertTrue(
            "A band shows behind the three buttons:\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    private companion object {
        /**
         * The veil of a dark theme is black up to Android 12L and changes only a page that has some
         * light in it. From Android 13 on it is a dark grey and shows the most on a black page.
         */
        val DARK = if (Build.VERSION.SDK_INT > Build.VERSION_CODES.S_V2) "obsidian" else "ocean"

        /** The page of this theme is the least white one. */
        const val LIGHT = "paper"
    }
}
