package io.github.yyan115.opentune

import android.graphics.drawable.ColorDrawable
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.advanceEventTime
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.center
import androidx.compose.ui.test.down
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.moveBy
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.up
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.appThemes
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

@UnstableApi
@RunWith(AndroidJUnit4::class)
class LocalPlaybackTest {
    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -3)
    val outputs = AndroidOutputs()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule(order = 0)
    val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule(order = 1)
    val closedKeyboard = ClosedKeyboard()
    private lateinit var app: OpenTuneApp
    private lateinit var model: MainViewModel
    private lateinit var track: Track

    /** The song is in the library before the screen starts, so its first reading has it. */
    @get:Rule(order = -1)
    val song = object : ExternalResource() {
        override fun before() {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val app = instrumentation.targetContext.applicationContext as OpenTuneApp
            app.library.playlists().filter {
                it.title == "Evening"
            }.forEach { app.library.deletePlaylist(it.id) }
            val file = File(app.filesDir, "playback-test.flac")
            instrumentation.context.assets.open("night-walk.flac").use { input ->
                file.outputStream().use(input::copyTo)
            }
            track = Track(
                "local:playback-test",
                "Night Walk",
                "Playback test",
                "Local audio checks",
                durationMs = 30_000,
                localUri = Uri.fromFile(file).toString(),
                quality = "FLAC · 24-bit · 96 kHz"
            )
            app.library.save(track)
        }
    }

    @Before fun seedOriginalTestAudio() {
        app = compose.activity.application as OpenTuneApp
        model = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        compose.runOnIdle {
            model.clearQueue()
            model.settings {
                it.copy(theme = "light", offline = false, welcomeDone = true, visualizer = false)
            }
        }
        compose.waitUntil(10_000) { model.state.value.local.any { it.id == track.id } }
        compose.awaitThePlayer(model)
        // The player keeps the shuffle setting between tests, so every test starts with shuffle
        // off.
        compose.runOnIdle {
            model.play(listOf(track), 0, "", shuffle = false)
            model.stopPlayback()
        }
    }

    @Test fun localFlacPlaysThroughTheInterfaceAndPauses() {
        compose.onNodeWithTag("device-list").performScrollToNode(hasText("Night Walk"))
        compose.onNodeWithText("Night Walk").performClick()
        compose.waitUntil(25_000) {
            model.state.value.playback.playing || model.state.value.playback.error != null
        }
        assertNull(model.state.value.playback.error)
        assertTrue("FLAC did not begin playing", model.state.value.playback.playing)
        compose.waitUntil(10_000) { outputs.playedMs() > 500 }
        screenshot("library-playing")
        compose.onNodeWithContentDescription("Pause").performClick()
        compose.waitUntilWhileThePhoneRuns { !model.state.value.playback.playing }
        assertTrue(model.state.value.playback.duration > 29_000)
    }

    @Test fun queueCanBeEditedWithoutLosingDuplicateTracks() {
        compose.runOnIdle {
            model.play(
                listOf(
                    track,
                    track.copy(id = "local:playback-test-2", title = "Second Track"),
                    track
                )
            )
        }
        compose.waitUntil(10_000) { model.state.value.playback.queue.size == 3 }
        compose.onNodeWithTag("mini-player").performClick()
        screenshot("now-playing")
        compose.onNodeWithText("Queue · 3").performClick()
        // A row leaves the queue with a swipe.
        compose.onNode(hasContentDescription("Reorder Second Track")).performTouchInput {
            swipeLeft()
        }
        compose.waitUntilWhileThePhoneRuns { model.state.value.playback.queue.size == 2 }
        assertEquals(listOf(track.id, track.id), model.state.value.playback.queue.map(Track::id))
        screenshot("queue")
    }

    @Test fun removingSeveralRowsFromTheQueueRemovesTheRowsThatWereSwiped() {
        val tracks = (1..5).map { quiet(id = "local:remove-$it", title = "Remove $it") }
        compose.runOnIdle { model.play(tracks) }
        compose.waitUntil(10_000) { model.state.value.playback.queue.size == 5 }
        compose.onNodeWithTag("mini-player").performClick()
        compose.onNodeWithText("Queue · 5").performClick()
        compose.onNode(hasContentDescription("Reorder Remove 2")).performTouchInput { swipeLeft() }
        compose.waitUntilWhileThePhoneRuns { model.state.value.playback.queue.size == 4 }
        // The row of the fourth track moved up by one place, and its swipe removes that track.
        compose.onNode(hasContentDescription("Reorder Remove 4")).performTouchInput { swipeLeft() }
        compose.waitUntilWhileThePhoneRuns { model.state.value.playback.queue.size == 3 }
        assertEquals(
            listOf("Remove 1", "Remove 3", "Remove 5"),
            model.state.value.playback.queue.map(Track::title)
        )
    }

    @Test fun aLocalFileThatIsGoneShowsItsErrorAndIsNotTriedAgain() {
        val gone = track.copy(
            id = "local:gone",
            title = "Gone",
            localUri = Uri.fromFile(File(app.filesDir, "gone.flac")).toString()
        )
        val before = io.github.yyan115.opentune.playback.PlaybackRecovery.retries
        val since = System.currentTimeMillis()
        compose.runOnIdle { model.play(listOf(gone)) }
        compose.waitUntil(15_000) { model.state.value.playback.error != null }
        // A failure that can pass is tried again later, and the player writes to the log that it
        // will. It has decided that when the app hears of the failure. A missing file cannot pass.
        assertEquals(
            "A try is planned",
            emptyList<String>(),
            app.debugLog.entries().filter { it.at >= since && it.text.startsWith("retry in ") }
                .map { it.text }
        )
        assertEquals(before, io.github.yyan115.opentune.playback.PlaybackRecovery.retries)
        compose.runOnIdle { model.stopPlayback() }
    }

    /**
     * Android 8 has no FLAC decoder in its media codecs, so the player has no output to open there.
     */
    private fun assumeFlacCanBeDecoded() {
        val decodes = android.media.MediaCodecList(
            android.media.MediaCodecList.REGULAR_CODECS
        ).codecInfos.any { info ->
            !info.isEncoder &&
                info.supportedTypes.any { it.equals("audio/flac", ignoreCase = true) }
        }
        org.junit.Assume.assumeTrue("This system has no FLAC decoder", decodes)
    }

    /**
     * Plays the 24-bit test file and returns the encoding of the output that the player opens for
     * it.
     */
    private fun outputEncodingOfTheTestFile(): Int {
        assumeFlacCanBeDecoded()
        val opened = io.github.yyan115.opentune.playback.OutputFormat.opened
        compose.runOnIdle { model.play(listOf(track)) }
        compose.waitUntil(15_000) {
            model.state.value.playback.playing &&
                io.github.yyan115.opentune.playback.OutputFormat.opened > opened
        }
        assertEquals(96_000, io.github.yyan115.opentune.playback.OutputFormat.sampleRate)
        return io.github.yyan115.opentune.playback.OutputFormat.encoding
    }

    @Test fun aTwentyFourBitFileKeepsItsBitDepthAtTheOutput() {
        val encoding = outputEncodingOfTheTestFile()
        assertTrue(
            "The output of a 24-bit file uses encoding $encoding, which holds 16 bits",
            encoding in
                setOf(
                    androidx.media3.common.C.ENCODING_PCM_FLOAT,
                    androidx.media3.common.C.ENCODING_PCM_24BIT,
                    androidx.media3.common.C.ENCODING_PCM_32BIT
                )
        )
        compose.runOnIdle { model.stopPlayback() }
    }

    // Fixes: Replaced song file on the device playing its old content

    /** A song of 16 bits plays, and then a copy of 24 bits takes the place of its file. */
    @Test fun aFileThatWasReplacedByOneOf24BitsPlaysWithItsBits() {
        assumeFlacCanBeDecoded()
        val output = io.github.yyan115.opentune.playback.OutputFormat
        val file = File(app.filesDir, "playback-replaced.flac")
        val song = track.copy(
            id = "local:playback-replaced",
            localUri = Uri.fromFile(file).toString()
        )
        val formats = listOf("music-clip.flac", "night-walk.flac").map { asset ->
            InstrumentationRegistry.getInstrumentation().context.assets.open(asset).use { input ->
                file.outputStream().use(input::copyTo)
            }
            val opened = outputs.opened
            compose.runOnIdle { model.play(listOf(song)) }
            compose.waitUntil(15_000) { outputs.opened > opened }
            // The player has read the whole file by then.
            compose.waitUntil(10_000) { outputs.playedMs() > 1_000 }
            (output.encoding to output.sampleRate).also {
                compose.runOnIdle { model.stopPlayback() }
                compose.waitUntil(10_000) { model.state.value.playback.queue.isEmpty() }
            }
        }
        file.delete()
        assertEquals(androidx.media3.common.C.ENCODING_PCM_16BIT to 44_100, formats[0])
        assertEquals(androidx.media3.common.C.ENCODING_PCM_FLOAT to 96_000, formats[1])
    }

    @SdkSuppress(minSdkVersion = 34)
    @Test
    fun aTwentyFourBitFileKeepsItsBitDepthWhileBitPerfectOutputIsOn() {
        compose.runOnIdle { model.settings { it.copy(bitPerfect = true) } }
        try {
            // No USB device is connected here, so the song plays the usual way, with every one of
            // its bits.
            assertTrue(
                outputEncodingOfTheTestFile() in
                    setOf(
                        androidx.media3.common.C.ENCODING_PCM_FLOAT,
                        androidx.media3.common.C.ENCODING_PCM_24BIT,
                        androidx.media3.common.C.ENCODING_PCM_32BIT
                    )
            )
        } finally {
            compose.runOnIdle {
                model.settings { it.copy(bitPerfect = false) }
                model.stopPlayback()
            }
        }
    }

    @Test fun aTrackThatCannotPlayIsSkippedAndTheQueueGoesOn() {
        val gone = track.copy(
            id = "local:gone-first",
            title = "Gone",
            localUri = Uri.fromFile(File(app.filesDir, "gone-first.flac")).toString()
        )
        compose.runOnIdle {
            model.play(listOf(gone, track.copy(id = "local:after-gone", title = "After Gone")))
        }
        compose.waitUntil(20_000) {
            model.state.value.playback.index == 1 && model.state.value.playback.playing
        }
        assertEquals("After Gone", model.state.value.playback.track?.title)
        compose.runOnIdle { model.stopPlayback() }
    }

    @Test fun aQueueOfTracksThatCannotPlayStopsWithTheErrorAfterTheLastOne() {
        val tracks = (1..3).map {
            track.copy(
                id = "local:gone-all-$it",
                title = "Gone $it",
                localUri = Uri.fromFile(File(app.filesDir, "gone-all-$it.flac")).toString()
            )
        }
        compose.runOnIdle { model.play(tracks) }
        compose.waitUntil(20_000) {
            model.state.value.playback.index == 2 && model.state.value.playback.error != null
        }
        assertFalse(model.state.value.playback.playing)
        compose.runOnIdle { model.stopPlayback() }
    }

    // Fixes: Playback stopping at a song that cannot play after earlier songs failed
    @Test fun aNewQueueSkipsASongThatCannotPlayAfterAQueueStoppedAtTheLimit() {
        // Six songs that cannot play stop their queue at the limit of five skipped in a row.
        val earlier = (1..6).map {
            track.copy(
                id = "local:gone-limit-$it",
                title = "Gone limit $it",
                localUri = Uri.fromFile(File(app.filesDir, "gone-limit-$it.flac")).toString()
            )
        }
        compose.runOnIdle { model.play(earlier) }
        compose.waitUntil(30_000) {
            model.state.value.playback.index == 5 && model.state.value.playback.error != null
        }
        // The listener then chooses a new queue, whose first song cannot play either. It is
        // skipped, as in any queue.
        val gone = track.copy(
            id = "local:gone-new",
            title = "Gone New",
            localUri = Uri.fromFile(File(app.filesDir, "gone-new.flac")).toString()
        )
        compose.runOnIdle {
            model.play(
                listOf(gone, track.copy(id = "local:after-gone-new", title = "After Gone New"))
            )
        }
        compose.waitUntil(20_000) {
            model.state.value.playback.index == 1 && model.state.value.playback.playing
        }
        assertEquals("After Gone New", model.state.value.playback.track?.title)
        compose.runOnIdle { model.stopPlayback() }
    }

    @Test fun localFlacRemainsPlayableInOfflineMode() {
        compose.runOnIdle {
            model.settings { it.copy(offline = true) }
            model.play(listOf(track))
        }
        compose.waitUntil(15_000) {
            model.state.value.playback.playing || model.state.value.playback.error != null
        }
        assertNull(model.state.value.playback.error)
        assertTrue(model.state.value.playback.playing)
        compose.waitUntilWhileThePhoneRuns { outputs.playedMs() > 500 }
        // A seek opens a new output.
        val opened = outputs.opened
        compose.seekFromElsewhere(model, 15_000)
        compose.waitUntilWhileThePhoneRuns { outputs.opened > opened && outputs.playedMs() > 500 }
        assertTrue("The song is at ${model.position.value}", model.position.value in 15_000..25_000)
        compose.runOnIdle { model.togglePlay() }
    }

    @Test fun sourceDetailsReportThePlayingFlacFormat() {
        // The app reads the file, so the sheet shows what the file holds, not a label of the test.
        val file = File(checkNotNull(Uri.parse(track.localUri).path))
        val read = runBlocking {
            app.importer.import(
                Uri.fromFile(file),
                modified = 5,
                size = file.length(),
                direct = true
            )
        }
        compose.runOnIdle { model.play(listOf(read)) }
        compose.waitUntil(15_000) {
            model.state.value.playback.playing || model.state.value.playback.error != null
        }
        assertNull(model.state.value.playback.error)
        compose.waitUntilWhileThePhoneRuns { outputs.playedMs() > 500 }
        compose.onNodeWithTag("mini-player").performClick()
        compose.onNodeWithContentDescription("Audio details").performClick()
        compose.onNodeWithTag("source-codec").assertTextEquals("FLAC")
        compose.onNodeWithTag("source-bits").assertTextEquals("24 bit")
        compose.onNodeWithTag("source-rate").assertTextEquals("96.0 kHz")
        // The sheet has no Done button, and it closes with Back.
        compose.onAllNodesWithText("Done").assertCountEquals(0)
        KeyToTheWindow.backFrom(compose, "source-codec", Back.Key)
        compose.waitUntilWhileThePhoneRuns {
            compose.onAllNodesWithTag("source-codec").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithContentDescription("Close player").performClick()
        compose.runOnIdle { if (model.state.value.playback.playing) model.togglePlay() }
    }

    @Test fun localPlaylistCreationAndSavingArePersistent() {
        compose.scrollToRow(compose.onNodeWithTag("device-list"), hasText("New playlist"))
        compose.onNodeWithText("New playlist").performClick()
        compose.onNodeWithText("Name").performTextInput("Evening")
        compose.onNodeWithText("Create", useUnmergedTree = true).performClick()
        compose.waitUntilWhileThePhoneRuns { app.library.playlists().any { it.title == "Evening" } }
        val playlist = app.library.playlists().first { it.title == "Evening" }
        compose.runOnIdle { model.addToPlaylist(playlist, track) }
        compose.waitUntilWhileThePhoneRuns {
            model.state.value.localPlaylists.any { it.id == playlist.id && it.trackIds.size == 1 }
        }
        compose.onNodeWithTag("device-list").performScrollToNode(hasText("Evening"))
        compose.onNodeWithText("Evening").performScrollTo().performClick()
        // The page of a playlist reads its songs beside the main thread and shows no spinner.
        compose.waitUntilWhileThePhoneRuns {
            model.state.value.detailTracks.any { it.id == track.id }
        }
        compose.onNodeWithTag("detail-list").performScrollToNode(hasText("Night Walk"))
        compose.onNodeWithText("Night Walk").assertIsDisplayed()
        assertEquals(track.id, app.library.playlistTracks(playlist.id).single().id)
        screenshot("local-playlist")
    }

    @Test fun aNewPlaylistFromTrackOptionsContainsThatTrack() {
        compose.onNodeWithTag(
            "device-list"
        ).performScrollToNode(hasContentDescription("Options for Night Walk"))
        compose.onNodeWithContentDescription("Options for Night Walk").performClick()
        compose.onNodeWithText("Add to playlist").performScrollTo().performClick()
        // The page behind the sheet has a button with the same words, and its playlist is empty.
        val new = hasText("New playlist") and hasAnyAncestor(hasTestTag("add-to-playlist"))
        compose.waitUntilWhileThePhoneRuns {
            compose.onAllNodes(new).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(new).performClick()
        compose.onNodeWithText("Name").performTextInput("Evening")
        compose.onNodeWithText("Create", useUnmergedTree = true).performClick()
        fun playlists() = app.library.playlists().filter { it.title == "Evening" }
        compose.waitUntilWhileThePhoneRuns { playlists().isNotEmpty() }
        compose.waitUntilWhileThePhoneRuns {
            playlists().single().trackIds == listOf(track.id)
        }
        assertEquals(track.id, app.library.playlistTracks(playlists().single().id).single().id)
    }

    @Test fun removingAnImportedTrackClearsItsQueueAndPlaylistButKeepsTheFile() {
        val playlist = app.library.createPlaylist("Removal check")
        try {
            app.library.addToPlaylist(playlist.id, track)
            compose.runOnIdle { model.play(listOf(track, track)) }
            compose.waitUntil(10_000) { model.state.value.playback.queue.size == 2 }
            compose.runOnIdle { model.removeLocal(track) }
            compose.waitUntilWhileThePhoneRuns {
                model.state.value.local.none { it.id == track.id } &&
                    model.state.value.playback.queue.isEmpty()
            }
            assertTrue(app.library.playlistTracks(playlist.id).isEmpty())
            assertTrue(File(Uri.parse(track.localUri).path!!).isFile)
        } finally {
            app.library.deletePlaylist(playlist.id)
        }
    }

    @Test fun mainScreensAndThemeCanBeOpened() {
        screenshot("on-device")
        // One place needs no navigation, and its filter does the work of a search.
        compose.onAllNodesWithTag("nav-device").assertCountEquals(0)
        compose.onAllNodesWithTag("nav-search").assertCountEquals(0)
        val search = hasText("Search") and hasSetTextAction()
        compose.onNodeWithTag("device-list").performScrollToNode(search)
        compose.onNode(search).performTextInput("Night")
        // On a small screen the result is below the fold, as it is for the listener.
        compose.onNodeWithTag("device-list").performScrollToNode(hasText("Night Walk"))
        compose.onNodeWithText("Night Walk").assertIsDisplayed()
        screenshot("filter-local")
        compose.onNodeWithTag("device-list").performScrollToNode(hasText("Add files"))
        compose.onNodeWithText("Add files").assertIsDisplayed()
        compose.onNodeWithText("Add folder").assertIsDisplayed()
        screenshot("downloads")
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Theme"))
        compose.onNodeWithText("Theme").performClick()
        // The page opens on the current theme. A swipe moves to the next one, and its button
        // applies it to the whole app.
        compose.onNodeWithTag("theme-pager").performTouchInput { swipeLeft() }
        // The app shows the swiped theme at once, and the saved theme stays until Use.
        compose.waitUntilWhileThePhoneRuns { model.previewTheme.value != null }
        assertEquals("light", model.state.value.settings.theme)
        compose.onNodeWithTag("theme-apply").performClick()
        compose.waitUntilWhileThePhoneRuns { model.state.value.settings.theme != "light" }
        compose.waitUntilWhileThePhoneRuns { model.previewTheme.value == null }
        val chosen = model.state.value.settings.theme
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntilWhileThePhoneRuns {
            compose.onAllNodesWithTag("settings-list").fetchSemanticsNodes().isNotEmpty()
        }
        val before = compose.activity
        val colour = appThemes.first { it.id == chosen }.scheme.background.toArgb()
        compose.activityRule.scenario.recreate()
        // The new screen has the window of the chosen theme.
        compose.waitUntilWhileThePhoneRuns {
            val window = compose.activity.window.decorView.background as? ColorDrawable
            compose.activity !== before && window?.color == colour
        }
        assertEquals(chosen, model.state.value.settings.theme)
        screenshot("settings-dark")
    }

    @Test fun signedOutSettingsShowOnlyWhatWorksWithoutAnAccount() {
        compose.onNodeWithContentDescription("Settings").performClick()
        val list = compose.onNodeWithTag("settings-list")
        // The list is there: its row for the theme is found.
        list.performScrollToNode(hasText(app.getString(R.string.settings_theme)))
        // Rows that change how TIDAL is streamed and downloaded need an account. A row that is
        // off the screen has no node, so the whole list is gone through for each one.
        for (hidden in listOf(
            R.string.settings_quality_wifi, R.string.settings_quality_mobile,
            R.string.settings_autoplay, R.string.settings_allow_ai, R.string.normalization_title,
            R.string.status_offline, R.string.settings_mobile_downloads,
            R.string.settings_download_folder, R.string.settings_download_saved,
            R.string.settings_download_played
        ).map(app::getString)) {
            val found = runCatching { list.performScrollToNode(hasText(hidden)) }.isSuccess
            assertFalse(hidden, found)
        }
        // The update check can be turned off.
        list.performScrollToNode(hasText("Check for updates"))
        compose.onNode(hasText("Check for updates") and hasClickAction()).performClick()
        compose.waitUntilWhileThePhoneRuns { !model.state.value.settings.checkUpdates }
        compose.onNode(hasText("Check for updates") and hasClickAction()).performClick()
        compose.waitUntilWhileThePhoneRuns { model.state.value.settings.checkUpdates }
        // Experimental is a section of the list and not a page, so its rows show without a tap.
        list.performScrollToNode(hasText("Experimental"))
        list.performScrollToNode(hasText("Equalizer"))
        compose.onNodeWithText("Equalizer").assertIsDisplayed()
        list.performScrollToNode(hasText("ListenBrainz"))
        compose.onNodeWithText("ListenBrainz").assertIsDisplayed()
        list.performScrollToNode(hasText("Licenses"))
        compose.onNodeWithText(
            "No ads, analytics or tracking. Streaming is provided by TIDAL."
        ).assertIsDisplayed()
    }

    @Test fun theAvoidRepeatsPageListsTheExcludedTracksAndIncludesOneOnRequest() {
        app.library.clearHistory()
        app.library.recordPlay(track, 40_000)
        compose.runOnIdle { model.settings { it.copy(avoidRepeatMinutes = 1440) } }
        try {
            compose.onNodeWithContentDescription("Settings").performClick()
            compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Avoid repeats"))
            compose.onNode(hasText("Avoid repeats") and hasClickAction()).performClick()
            // Section labels are drawn in capitals.
            compose.onNodeWithTag("repeats-list").performScrollToNode(hasText("AVOIDED TRACKS"))
            compose.onNodeWithText("AVOIDED TRACKS").assertIsDisplayed()
            compose.scrollToRow(compose.onNodeWithTag("repeats-list"), hasText("Night Walk"))
            compose.onNodeWithText("Night Walk").assertIsDisplayed()
            compose.onNodeWithText("Allow").performScrollTo().performClick()
            compose.waitUntilWhileThePhoneRuns {
                compose.onAllNodesWithText("No avoided tracks").fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(app.library.playedSince(0).isEmpty())
            // Every time window is one choice of several.
            compose.onNodeWithTag("repeats-list").performScrollToNode(hasText("Off"))
            compose.onNode(hasText("Off") and hasClickAction()).performClick()
            compose.waitUntilWhileThePhoneRuns {
                model.state.value.settings.avoidRepeatMinutes ==
                    0
            }
            compose.onAllNodesWithText("AVOIDED TRACKS").assertCountEquals(0)
            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithTag("settings-list").assertIsDisplayed()
        } finally {
            compose.runOnIdle { model.settings { it.copy(avoidRepeatMinutes = 0) } }
            app.library.clearHistory()
        }
    }

    @Test fun theStatisticsPageSelectsOnePeriodAtATime() {
        app.library.clearHistory()
        app.library.recordPlay(track, 40_000)
        try {
            compose.onNodeWithContentDescription("Settings").performClick()
            compose.onNodeWithTag(
                "settings-list"
            ).performScrollToNode(hasText("Listening statistics"))
            compose.onNode(hasText("Listening statistics") and hasClickAction()).performClick()
            compose.onNodeWithTag("stats-range").assertIsDisplayed()
            compose.onNode(hasText("7 days") and hasClickAction()).assertIsNotSelected()
            compose.onNode(hasText("30 days") and hasClickAction()).assertIsSelected()
            compose.onNode(hasText("7 days") and hasClickAction()).performClick()
            compose.onNode(hasText("7 days") and hasClickAction()).assertIsSelected()
            compose.onNode(hasText("30 days") and hasClickAction()).assertIsNotSelected()
            compose.waitUntilWhileThePhoneRuns {
                compose.onAllNodesWithText("Night Walk").fetchSemanticsNodes().isNotEmpty()
            }
        } finally {
            app.library.clearHistory()
        }
    }

    @Test fun thePermissionsPageFollowsTheFirstScreenAndEndsWithContinue() {
        org.junit.Assume.assumeTrue(
            "A permission of this version of Android is still missing",
            io.github.yyan115.opentune.ui.Permissions.missing(app).isNotEmpty()
        )
        try {
            compose.runOnIdle { model.settings { it.copy(setupPending = true) } }
            compose.waitUntilWhileThePhoneRuns {
                compose.onAllNodesWithTag("setup").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Permissions").assertIsDisplayed()
            compose.onNodeWithTag("setup-continue").performScrollTo().performClick()
            compose.waitUntilWhileThePhoneRuns { !model.state.value.settings.setupPending }
            compose.waitUntilWhileThePhoneRuns {
                compose.onAllNodesWithTag("setup").fetchSemanticsNodes().isEmpty()
            }
        } finally {
            compose.runOnIdle { model.settings { it.copy(setupPending = false) } }
        }
    }

    @Test fun theLicencesOpenAsAListAndEachDocumentOnItsOwnPage() {
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Licenses"))
        compose.onNode(hasText("Licenses") and hasClickAction()).performClick()
        // One row for OpenTune and for each component that it ships, each with its licence.
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("licences-list").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText("OpenTune") and hasText("Apache License 2.0")).assertIsDisplayed()
        compose.onNodeWithTag("licences-list").performScrollToNode(hasText("OkHttp and Okio"))
        compose.onNodeWithText("Square · Apache License 2.0").assertIsDisplayed()
        compose.onNodeWithTag("licences-list").performScrollToNode(hasText("JetBrains Mono"))
        compose.onNodeWithText("JetBrains · SIL Open Font License 1.1").assertIsDisplayed()
        compose.onNodeWithTag("licences-list").performScrollToNode(hasText("OpenTune"))
        compose.onNode(hasText("OpenTune") and hasClickAction()).performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodes(
                hasText("Version 2.0, January 2004", substring = true)
            ).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithTag("licences-list").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithTag("settings-list").assertIsDisplayed()
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        val _ = QuietScreen.settle(250)
        val output = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
        val directory = (
            output?.let(::File) ?: File(app.getExternalFilesDir(null), "screenshots")
            ).apply { mkdirs() }
        val bitmap = DisplayPicture.asItIs() ?: return
        File(directory, "$name.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }

    /**
     * A track for the tests that look at the rows of the queue and not at the sound. The player
     * buffers every track of a queue, and five tracks of the test file hold about ten megabytes,
     * which is more than the memory that some emulators give an app. This file holds a fraction of
     * a second.
     */
    private fun quiet(id: String, title: String): Track {
        val file = File(app.filesDir, "quiet-test.flac")
        if (!file.exists()) {
            InstrumentationRegistry.getInstrumentation().context.assets.open(
                "cover-a1.flac"
            ).use { input -> file.outputStream().use(input::copyTo) }
        }
        return track.copy(id = id, title = title, localUri = Uri.fromFile(file).toString())
    }

    @Test fun queueRowsCanBeDraggedToANewPosition() {
        val first = quiet("local:drag-1", "First Track")
        val second = quiet("local:drag-2", "Second Track")
        val third = quiet("local:drag-3", "Third Track")
        compose.runOnIdle { model.play(listOf(first, second, third)) }
        compose.waitUntil(10_000) { model.state.value.playback.queue.size == 3 }
        compose.onNodeWithTag("mini-player").performClick()
        compose.onNodeWithText("Queue · 3").performClick()
        // A row is dragged by its handle past the row below it, then past the next one. The finger
        // moves a little more than the height of one row, measured in dp, so it passes one row on a
        // small display as well as on a large one.
        val step = with(compose.density) { 6.6.dp.toPx() }
        fun dragFirstRowDown() = compose.onNodeWithContentDescription(
            "Reorder First Track",
            useUnmergedTree = true
        ).performTouchInput {
            down(center)
            repeat(10) {
                moveBy(Offset(0f, step))
                advanceEventTime(16)
            }
            up()
        }
        val _ = dragFirstRowDown()
        compose.waitUntilWhileThePhoneRuns {
            model.state.value.playback.queue.map(Track::title) ==
                listOf("Second Track", "First Track", "Third Track")
        }
        compose.waitForIdle()
        val _ = dragFirstRowDown()
        compose.waitUntilWhileThePhoneRuns {
            model.state.value.playback.queue.map(Track::title) ==
                listOf("Second Track", "Third Track", "First Track")
        }
    }

    @Test fun shuffleReordersTheQueueAndTurningItOffRestoresTheOrder() {
        val tracks = (1..12).map { track.copy(id = "local:shuffle-$it", title = "Track $it") }
        compose.runOnIdle { model.play(tracks) }
        compose.waitUntil(10_000) { model.state.value.playback.queue.size == 12 }
        compose.runOnIdle { model.toggleShuffle() }
        compose.waitUntilWhileThePhoneRuns {
            model.state.value.playback.shuffle &&
                model.state.value.playback.queue.map(Track::id) != tracks.map(Track::id)
        }
        val shuffled = model.state.value.playback.queue
        assertEquals("The current track stays first", tracks.first().id, shuffled.first().id)
        assertEquals(
            "No track is lost or doubled",
            tracks.map(Track::id).toSet(),
            shuffled.map(Track::id).toSet()
        )
        assertEquals(12, shuffled.size)
        // A track queued to play next plays next, also while shuffle is on.
        compose.runOnIdle {
            model.queue(track.copy(id = "local:next-up", title = "Next Up"), next = true)
        }
        compose.waitUntilWhileThePhoneRuns { model.state.value.playback.queue.size == 13 }
        assertEquals(
            "Next Up",
            model.state.value.playback.queue[model.state.value.playback.index + 1].title
        )
        compose.runOnIdle { model.toggleShuffle() }
        // A track added by hand keeps its place ahead of the rest of the queue when shuffle turns
        // off, and the other tracks come back in order.
        val restored = listOf(tracks.first().id, "local:next-up") + tracks.drop(1).map(Track::id)
        compose.waitUntilWhileThePhoneRuns {
            !model.state.value.playback.shuffle &&
                model.state.value.playback.queue.map(Track::id) == restored
        }
        assertEquals("Next Up", model.state.value.playback.queue[1].title)
    }

    @Test fun aSwipeOnTheMiniPlayerChangesTheTrackAndATapOnlyOpensIt() {
        compose.runOnIdle {
            model.play(
                listOf(
                    track,
                    track.copy(id = "local:swipe-2", title = "Second Track"),
                    track.copy(id = "local:swipe-3", title = "Third Track")
                )
            )
        }
        compose.waitUntil(10_000) { model.state.value.playback.queue.size == 3 }
        compose.onNodeWithTag("mini-player").performClick()
        compose.onNodeWithText("Queue · 3").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close player").performClick()
        assertEquals("A tap leaves the queue alone", 3, model.state.value.playback.queue.size)
        assertEquals("A tap leaves the track alone", 0, model.state.value.playback.index)
        compose.onNodeWithTag("mini-player").performTouchInput { swipeLeft() }
        compose.waitUntilWhileThePhoneRuns { model.state.value.playback.index == 1 }
        compose.onNodeWithTag("mini-player").performTouchInput { swipeRight() }
        compose.waitUntilWhileThePhoneRuns { model.state.value.playback.index == 0 }
        // There is no track before the first one, so the bar resists and the track stays.
        compose.onNodeWithTag("mini-player").performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals(0, model.state.value.playback.index)
        assertEquals("A swipe never clears the queue", 3, model.state.value.playback.queue.size)
        compose.onNodeWithTag("mini-player").assertIsDisplayed()
        // The tests that follow expect a screen without a small player.
        compose.runOnIdle { model.stopPlayback() }
    }

    @SdkSuppress(minSdkVersion = 30)
    @Test
    fun theVisualizerReadsTheSamplesThatTheOutputReceives() {
        compose.runOnIdle { model.settings { it.copy(visualizer = true) } }
        // The tap reads while bars are on the screen, which VisualizerUnseenTest holds. This test
        // is about what it reads then, so it stands in for them.
        io.github.yyan115.opentune.playback.AudioSpectrum.show()
        try {
            io.github.yyan115.opentune.playback.AudioSpectrum.clear()
            compose.runOnIdle { model.play(listOf(track)) }
            compose.waitUntil(15_000) { model.state.value.playback.playing }
            val samples = FloatArray(io.github.yyan115.opentune.core.Spectrum.SIZE)
            val end = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < end &&
                !io.github.yyan115.opentune.playback.AudioSpectrum.latest(samples)
            ) {
                Thread.sleep(100)
            }
            assertTrue(
                "The tap received no samples: ${io.github.yyan115.opentune.playback.AudioSpectrum}",
                io.github.yyan115.opentune.playback.AudioSpectrum.latest(samples)
            )
            assertTrue(
                "The tap sees the music, not silence",
                samples.any { kotlin.math.abs(it) > 0.001f }
            )
            val bands = io.github.yyan115.opentune.core.Spectrum.bands(
                samples,
                io.github.yyan115.opentune.playback.AudioSpectrum.sampleRate
            )
            assertTrue("Some band carries energy", bands.any { it > 0.05f })
        } finally {
            io.github.yyan115.opentune.playback.AudioSpectrum.hide()
            // The setting is kept on the device, so it must not stay on for the tests that follow.
            compose.runOnIdle {
                model.settings { it.copy(visualizer = false) }
                model.stopPlayback()
            }
        }
    }
}
