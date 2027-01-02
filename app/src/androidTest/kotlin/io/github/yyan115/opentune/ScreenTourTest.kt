package io.github.yyan115.opentune

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.center
import androidx.compose.ui.test.down
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.moveTo
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.up
import androidx.compose.ui.test.width
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/**
 * Walks the screens that a listener without an account sees and saves a picture of each one, in the
 * folder of the test output. It is a tool for reviewing the interface and runs only with the
 * instrumentation argument `screenTour` set to `true`.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class ScreenTourTest {
    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    // The songs of a test are in the library before its screen starts, so that the first reading
    // of the library has them.
    @get:Rule(order = -1)
    val songs = TestRule { base, test ->
        object : Statement() {
            override fun evaluate() {
                if (test.methodName == "tour") saveTheSongsOfTheTour()
                if (test.methodName == "swipeToQueue") saveTheSongsOfTheSwipe()
                base.evaluate()
            }
        }
    }

    @get:Rule(order = 0)
    val compose = createAndroidComposeRule<MainActivity>()
    private lateinit var tracks: List<Track>
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    private val target get() =
        InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OpenTuneApp

    private fun saveTheSongsOfTheTour() {
        val file = File(target.filesDir, "tour.flac")
        InstrumentationRegistry.getInstrumentation().context.assets.open(
            "night-walk.flac"
        ).use { input -> file.outputStream().use(input::copyTo) }
        tracks = listOf(
            "Night Walk" to "Local audio checks",
            "Glass Rooms" to "Local audio checks",
            "Slow Tide" to "Salt and Glass"
        ).mapIndexed {
                index,
                (title, album)
            ->
            Track(
                "local:tour-$index",
                title,
                if (index < 2) {
                    "Harbour Lights"
                } else {
                    "Maren Vale"
                },
                album,
                durationMs = 30_000,
                localUri = Uri.fromFile(file).toString(),
                quality = "FLAC · 24-bit · 96.0 kHz · 2304 kbps"
            )
        }
        tracks.forEach(target.library::save)
        target.library.playlists().filter {
            it.title == "Evening"
        }.forEach { target.library.deletePlaylist(it.id) }
        val playlist = target.library.createPlaylist("Evening")
        target.library.addToPlaylist(playlist.id, tracks[0])
    }

    private fun saveTheSongsOfTheSwipe() {
        val file = File(target.filesDir, "tour.flac")
        InstrumentationRegistry.getInstrumentation().context.assets.open(
            "night-walk.flac"
        ).use { input -> file.outputStream().use(input::copyTo) }
        tracks = listOf("Night Walk", "Glass Rooms", "Slow Tide").mapIndexed { index, title ->
            Track(
                "local:tour-swipe-$index",
                title,
                "Harbour Lights",
                "Local audio checks",
                durationMs = 30_000,
                localUri = Uri.fromFile(file).toString(),
                quality = "FLAC"
            )
        }
        tracks.forEach(target.library::save)
    }

    @Before fun onlyWhenAsked() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("screenTour") == "true")
    }

    /**
     * A picture of the screen once it no longer changes. A screen that does not come to rest is
     * saved after a time without events, as it is then.
     */
    private fun picture(name: String) {
        compose.waitForIdle()
        val still = DisplayPicture.still(compose, DisplayPicture::asItIs)
        if (still == null) {
            val _ = QuietScreen.settle(250, 5_000)
        }
        save(name, still)
    }

    /**
     * A picture of a screen that never rests, such as the visualizer, which cannot wait for the
     * screen to be idle.
     */
    private fun movingPicture(name: String) {
        Thread.sleep(80)
        save(name)
    }

    private fun stepFrame() {
        compose.mainClock.advanceTimeBy(16)
        Thread.sleep(16)
    }

    private fun save(name: String, picture: Bitmap? = null) {
        val output = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
        val directory = (
            output?.let(::File)
                ?: File(compose.activity.getExternalFilesDir(null), "tour")
            ).apply { mkdirs() }
        val bitmap = picture ?: DisplayPicture.asItIs() ?: return
        File(directory, "$name.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }

    @Test fun tour() {
        compose.runOnIdle {
            model.clearQueue()
            model.settings { it.copy(theme = "dark", offline = false, welcomeDone = true) }
        }
        val file = File(app.filesDir, "tour.flac")
        compose.waitUntil(10_000) {
            model.state.value.local.size >= 3 &&
                model.state.value.localPlaylists.any { it.title == "Evening" }
        }
        picture("1-on-device")
        compose.onNodeWithTag(
            "device-list"
        ).performScrollToNode(hasContentDescription("Options for Night Walk"))
        compose.onAllNodesWithContentDescription("Options for Night Walk").onFirst().performClick()
        picture("2-track-menu")
        compose.onNode(hasText("Details") and hasClickAction()).performClick()
        picture("3-details")
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        compose.onNodeWithTag("device-list").performScrollToNode(hasText("Evening"))
        compose.onNodeWithText("Evening").performClick()
        picture("4-playlist")
        compose.onNodeWithTag("add-songs").performClick()
        picture("5-add-songs")
        compose.activityRule.scenario.recreate()
        compose.awaitThePlayer(model)
        compose.runOnIdle { model.play(tracks) }
        compose.waitUntil(15_000) { model.state.value.playback.queue.size == 3 }
        compose.onNodeWithTag("mini-player").performClick()
        picture("6-player")
        compose.onNodeWithText("Queue · 3").performClick()
        picture("7-queue")
        compose.activityRule.scenario.recreate()
        compose.runOnIdle { model.stopPlayback() }
        compose.onNodeWithContentDescription("Settings").performClick()
        picture("8-settings")
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Experimental"))
        picture("9-experimental")
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Theme"))
        compose.onNodeWithText("Theme").performClick()
        picture("10-appearance")
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntilWhileThePhoneRuns(5_000) {
            compose.onAllNodesWithTag("settings-list").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Licenses"))
        compose.onNode(hasText("Licenses") and hasClickAction()).performClick()
        picture("11-licences")
    }

    @Test fun settingsAndFirstScreen() {
        compose.runOnIdle {
            model.clearQueue()
            model.settings {
                it.copy(
                    theme = "dark",
                    offline = false,
                    welcomeDone = false,
                    avoidRepeatMinutes = 0
                )
            }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("welcome").fetchSemanticsNodes().isNotEmpty()
        }
        picture("20-first-screen")
        compose.runOnIdle { model.settings { it.copy(welcomeDone = true) } }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("device-list").fetchSemanticsNodes().isNotEmpty()
        }
        picture("21-on-device")
        compose.onNodeWithContentDescription("Settings").performClick()
        picture("22-settings-top")
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Licenses"))
        picture("23-settings-about")
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Listening statistics"))
        compose.onNode(hasText("Listening statistics") and hasClickAction()).performClick()
        app.library.clearHistory()
        picture("24-statistics-empty")
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Avoid repeats"))
        compose.runOnIdle { model.settings { it.copy(avoidRepeatMinutes = 1440) } }
        compose.onNode(hasText("Avoid repeats") and hasClickAction()).performClick()
        picture("25-avoid-repeats")
        compose.onNodeWithContentDescription("Back").performClick()
        compose.runOnIdle { model.settings { it.copy(avoidRepeatMinutes = 0) } }
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Licenses"))
        compose.onNode(hasText("Licenses") and hasClickAction()).performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("licences-list").fetchSemanticsNodes().isNotEmpty()
        }
        picture("26-licences")
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Theme"))
        compose.onNodeWithText("Theme").performClick()
        compose.onNodeWithTag("theme-pager").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        picture("27-theme-preview")
        compose.onNodeWithContentDescription("Back").performClick()
        compose.runOnIdle { model.settings { it.copy(equalizer = true) } }
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Equalizer"))
        compose.onNode(hasText("Equalizer") and hasClickAction()).performClick()
        if (compose.onAllNodesWithText("Preset").fetchSemanticsNodes().isNotEmpty()) {
            picture("28-equalizer")
            compose.onNodeWithText("Preset").performClick()
            picture("29-equalizer-presets")
        }
    }

    @Test fun downloadQueueAndCustomRepeatTime() {
        val track = Track("2200002", "Queued Song", "Queue Artist")
        compose.runOnIdle {
            model.clearQueue()
            model.settings {
                it.copy(
                    theme = "dark",
                    welcomeDone = true,
                    offline = false,
                    downloadOnWifi = true,
                    avoidRepeatMinutes = 0
                )
            }
        }
        // Nothing runs in offline mode, so the queue has an entry to show.
        compose.runOnIdle { model.settings { it.copy(offline = true) } }
        val _ = app.downloads.list.add(listOf(Download(track)))
        try {
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("download-card").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("device-list").performScrollToNode(hasTestTag("download-card"))
            picture("40-on-device-download-card")
            compose.onNodeWithTag("download-card").performClick()
            // The card names the song too, so the page of the queue is the sign that it opened.
            compose.waitUntil(10_000) {
                runCatching {
                    compose.onNodeWithTag("download-queue").assertIsDisplayed()
                }.isSuccess
            }
            picture("41-download-queue")
            compose.onNodeWithContentDescription("Back").performClick()
            compose.runOnIdle { model.settings { it.copy(avoidRepeatMinutes = 2160) } }
            compose.onNodeWithContentDescription("Settings").performClick()
            compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Avoid repeats"))
            compose.onNode(hasText("Avoid repeats") and hasClickAction()).performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("repeats-days").fetchSemanticsNodes().isNotEmpty()
            }
            picture("42-avoid-repeats-custom-time")
        } finally {
            app.downloads.cancelAll()
            compose.runOnIdle {
                model.settings { it.copy(avoidRepeatMinutes = 0, offline = false) }
            }
        }
    }

    @Test fun visualizerOverMusic() {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= io.github.yyan115.opentune.ui.VISUALIZER_API)
        val file = File(app.filesDir, "music-clip.flac")
        InstrumentationRegistry.getInstrumentation().context.assets.open(
            "music-clip.flac"
        ).use { input -> file.outputStream().use(input::copyTo) }
        val track = Track(
            "local:music-clip",
            "Harbour Lights",
            "Maren Vale",
            "Salt and Glass",
            durationMs = 16_000,
            localUri = Uri.fromFile(file).toString(),
            quality = "FLAC · 16-bit · 44.1 kHz"
        )
        app.library.save(track)
        compose.runOnIdle {
            model.clearQueue()
            model.settings {
                it.copy(theme = "dark", welcomeDone = true, offline = false, visualizer = false)
            }
        }
        try {
            compose.awaitThePlayer(model)
            compose.runOnIdle { model.play(listOf(track)) }
            compose.waitUntil(15_000) { model.state.value.playback.playing }
            compose.onNodeWithTag("mini-player").performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("player-artist").fetchSemanticsNodes().isNotEmpty()
            }
            // The visualizer redraws at every frame, so the screen is never idle after this. It is
            // turned on last, and the frames are stepped by hand, because a test only draws a frame
            // when its clock moves.
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                model.settings { it.copy(visualizer = true) }
            }
            compose.mainClock.autoAdvance = false
            repeat(60) { stepFrame() }
            for (index in 1..4) {
                repeat(22) { stepFrame() }
                movingPicture("5$index-visualizer")
            }
        } finally {
            compose.mainClock.autoAdvance = true
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                model.settings { it.copy(visualizer = false) }
                model.stopPlayback()
            }
            app.library.removeLocal(track.id)
        }
    }

    @Test fun swipeToQueue() {
        compose.runOnIdle {
            model.clearQueue()
            model.settings { it.copy(theme = "dark", welcomeDone = true, offline = false) }
        }
        try {
            compose.waitUntil(10_000) {
                model.state.value.local.count { it.id.startsWith("local:tour-swipe") } == 3
            }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("device-list").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("device-list").performScrollToNode(hasText("Glass Rooms"))
            picture("70-track-rows")
            // The buttons behind a row have a fixed width, so the swipe has a fixed length. A share
            // of the width of a tablet would be a long swipe.
            val text = compose.onNode(hasText("Glass Rooms")).fetchSemanticsNode().boundsInRoot
            val length = with(compose.density) { 126.dp.toPx() }
            compose.onRoot().performTouchInput {
                swipe(
                    androidx.compose.ui.geometry.Offset(text.left, text.center.y),
                    androidx.compose.ui.geometry.Offset(text.left + length, text.center.y),
                    500
                )
            }
            compose.waitUntilWhileThePhoneRuns(5_000) {
                compose.onAllNodesWithTag("swipe-actions").fetchSemanticsNodes().isNotEmpty()
            }
            picture("71-track-row-swiped")
        } finally {
            tracks.forEach { app.library.removeLocal(it.id) }
        }
    }

    @Test fun playerFollowsTheFinger() {
        val file = File(app.filesDir, "tour.flac")
        InstrumentationRegistry.getInstrumentation().context.assets.open(
            "night-walk.flac"
        ).use { input -> file.outputStream().use(input::copyTo) }
        val tracks = listOf("Night Walk", "Glass Rooms", "Slow Tide").mapIndexed { index, title ->
            Track(
                "local:tour-drag-$index",
                title,
                "Harbour Lights",
                "Local audio checks",
                durationMs = 30_000,
                localUri = Uri.fromFile(file).toString(),
                quality = "FLAC"
            )
        }
        tracks.forEach(app.library::save)
        compose.runOnIdle {
            model.clearQueue()
            model.settings {
                it.copy(theme = "dark", welcomeDone = true, offline = false, visualizer = false)
            }
        }
        try {
            compose.awaitThePlayer(model)
            compose.runOnIdle { model.play(tracks) }
            compose.waitUntil(15_000) { model.state.value.playback.queue.size == 3 }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("mini-player").fetchSemanticsNodes().isNotEmpty()
            }
            val height = compose.onAllNodes(
                isRoot()
            ).fetchSemanticsNodes().first().boundsInRoot.height
            // The finger stays down on the small player after the first move, so that the picture
            // shows the player half way up.
            compose.onNodeWithTag("mini-player").performTouchInput {
                down(center)
                moveTo(androidx.compose.ui.geometry.Offset(center.x, center.y - height * .55f))
            }
            compose.waitForIdle()
            save("80-player-dragged-up")
            compose.onNodeWithTag("mini-player").performTouchInput { up() }
            compose.waitUntilWhileThePhoneRuns(5_000) {
                compose.onAllNodesWithContentDescription(
                    "Close player"
                ).fetchSemanticsNodes().isNotEmpty()
            }
            picture("81-player-open")
            compose.onNodeWithTag("player-cover").performTouchInput {
                down(center)
                moveTo(androidx.compose.ui.geometry.Offset(center.x - width * .45f, center.y))
            }
            compose.waitForIdle()
            save("82-cover-dragged-left")
            compose.onNodeWithTag("player-cover").performTouchInput { up() }
            // A movement runs on the clock of the test, so the screen at rest has made it.
            compose.waitForIdle()
            assertEquals(1, model.state.value.playback.index)
            picture("83-next-track")
        } finally {
            compose.runOnIdle { model.stopPlayback() }
            tracks.forEach { app.library.removeLocal(it.id) }
        }
    }

    @Test fun dialogsInEveryTheme() {
        compose.runOnIdle {
            model.clearQueue()
            model.settings { it.copy(theme = "dark", welcomeDone = true, offline = false) }
        }
        for (theme in io.github.yyan115.opentune.ui.appThemes) {
            compose.runOnIdle { model.settings { it.copy(theme = theme.id) } }
            compose.waitForIdle()
            if (compose.onAllNodesWithTag("settings-list").fetchSemanticsNodes().isEmpty()) {
                compose.onNodeWithContentDescription("Settings").performClick()
            }
            compose.onNodeWithTag(
                "settings-list"
            ).performScrollToNode(hasText("Clear listening history"))
            compose.onNode(hasText("Clear listening history") and hasClickAction()).performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("app-dialog").fetchSemanticsNodes().isNotEmpty()
            }
            picture("60-dialog-${theme.id}")
            compose.onNode(hasText("Cancel") and hasClickAction()).performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("app-dialog").fetchSemanticsNodes().isEmpty()
            }
        }
        compose.runOnIdle { model.settings { it.copy(theme = "dark") } }
    }

    @Test fun emptyDeviceList() {
        compose.runOnIdle {
            model.clearQueue()
            model.settings { it.copy(theme = "dark", welcomeDone = true) }
        }
        app.library.localTracks().forEach { app.library.removeLocal(it.id) }
        app.library.playlists().forEach { app.library.deletePlaylist(it.id) }
        compose.waitUntil(10_000) {
            model.state.value.local.isEmpty() && model.state.value.localPlaylists.isEmpty()
        }
        picture("30-empty-device")
    }

    @Test fun permissionsPage() {
        assumeTrue(
            "A permission of this version of Android is still missing",
            io.github.yyan115.opentune.ui.Permissions.missing(app).isNotEmpty()
        )
        compose.runOnIdle {
            model.settings { it.copy(theme = "dark", welcomeDone = true, setupPending = true) }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("setup").fetchSemanticsNodes().isNotEmpty()
        }
        picture("31-permissions")
        compose.runOnIdle { model.settings { it.copy(setupPending = false) } }
    }
}
