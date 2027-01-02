package io.github.yyan115.opentune

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.PlaylistHome
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * What a listener with an account does with the library, against the fake TIDAL: radio, mixes and
 * top tracks with and without AI content, the queue saved as a playlist on the account, and
 * playlist folders. The view model ran none of this in the tests before the fake existed.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class LibraryActionsTest {
    private val fake = FakeTidal()
    private val screen = createAndroidComposeRule<MainActivity>()

    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(fake).around(screen)

    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]
    private val queue get() = model.state.value.playback.queue.map(Track::id)

    @Before fun prepare() {
        screen.runOnIdle {
            model.clearQueue()
            model.settings {
                it.copy(
                    offline = false,
                    welcomeDone = true,
                    downloadSaved = false,
                    allowAiContent = true,
                    theme = "dark"
                )
            }
        }
        // The player plays a song from the copy that the library holds. An earlier test can leave a
        // copy of these songs without their file, so the library gets them with their file before
        // each test.
        mixed.forEach(app.library::save)
        // The view model loads the library by itself when the screen starts, and the tests start
        // after that load.
        screen.waitUntil(30_000) {
            fake.log.any { it.contains("playlistsAndFavoritePlaylists") } &&
                !model.state.value.syncing && model.state.value.playback.known
        }
        // An earlier test may have left shuffle on, and a shuffled queue lists its songs in the
        // shuffled order.
        if (model.state.value.playback.shuffle) screen.runOnIdle { model.toggleShuffle() }
        screen.waitUntil(15_000) { !model.state.value.playback.shuffle }
    }

    @After fun clean() {
        screen.runOnIdle {
            model.stopPlayback()
            model.settings { it.copy(allowAiContent = true) }
        }
        app.library.clearFavorites(app.library.favorites().map(Track::id))
        app.library.clearCache(fake.userId)
    }

    private val seed = Track("100", "Seed", "Artist", "Album", "5")

    private fun startRadio(name: String) = when (name) {
        "radio of a track" -> model.playTrackRadio(seed)
        "radio of an artist" -> model.playArtistRadio("1")
        "top tracks of an artist" -> model.playArtistTopTracks("1")
        else -> model.playMix("mix-1")
    }

    private val kinds =
        listOf("radio of a track", "radio of an artist", "top tracks of an artist", "mix")

    private fun expectedQueue(name: String, hide: Boolean): List<String> {
        val songs = fake.radio.filter { !(hide && it in fake.marked) }.map(Int::toString)
        return if (name == "radio of a track") listOf("100") + songs else songs
    }

    @Test fun radioMixesAndTopTracksPlayTheSongsThatTidalSends() {
        fake.radio.addAll(listOf(201, 202, 203, 204))
        for (name in kinds) {
            screen.runOnIdle { model.clearQueue() }
            screen.runOnIdle { startRadio(name) }
            screen.waitUntil(30_000) { queue == expectedQueue(name, hide = false) }
        }
    }

    @Test fun songsThatTidalMarksAsAiAreLeftOutWhileAiContentIsNotAllowed() {
        fake.radio.addAll(listOf(201, 202, 203, 204, 205, 206))
        fake.marked.addAll(listOf(203, 205))
        screen.runOnIdle { model.settings { it.copy(allowAiContent = false) } }
        for (name in kinds) {
            screen.runOnIdle { model.clearQueue() }
            screen.runOnIdle { startRadio(name) }
            screen.waitUntil(30_000) { queue == expectedQueue(name, hide = true) }
            assertTrue(
                "No song of $name is marked: $queue",
                queue.none { it == "203" || it == "205" }
            )
        }
    }

    // Songs 502, 504 and 506 are marked as AI-generated. They play from a file, as downloaded songs
    // do, so the player stays on the song that a test waits for. A song whose stream cannot load
    // would be skipped, and the song that plays would then depend on how many songs failed before
    // it.
    private val mixed by lazy {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val file = java.io.File(instrumentation.targetContext.filesDir, "library-actions.flac")
        instrumentation.context.assets.open("night-walk.flac").use { input ->
            file.outputStream().use(input::copyTo)
        }
        (501..506).map {
            Track(
                "$it",
                "Song $it",
                "Artist",
                "Album",
                "5",
                ai = it % 2 == 0,
                durationMs = 30_000,
                localUri = android.net.Uri.fromFile(file).toString()
            )
        }
    }

    @Test fun aQueueHoldsEverySongWhileAiContentIsAllowed() {
        screen.runOnIdle { model.play(mixed, 1) }
        screen.waitUntil(30_000) { queue == mixed.map(Track::id) }
        screen.waitUntil(30_000) { model.state.value.playback.track?.id == "502" }
    }

    @Test fun aQueueTakesNoMarkedSongWhileAiContentIsNotAllowed() {
        screen.runOnIdle { model.settings { it.copy(allowAiContent = false) } }
        // The chosen song is marked, so the next song that may play starts.
        screen.runOnIdle { model.play(mixed, 1) }
        screen.waitUntil(30_000) { queue == listOf("501", "503", "505") }
        screen.waitUntil(30_000) { model.state.value.playback.track?.id == "503" }
    }

    @Test fun markedSongsLeaveTheQueueWhenAiContentIsTurnedOff() {
        screen.runOnIdle { model.play(mixed, 0) }
        screen.waitUntil(30_000) { queue == mixed.map(Track::id) }
        screen.runOnIdle { model.settings { it.copy(allowAiContent = false) } }
        screen.waitUntil(30_000) { queue == listOf("501", "503", "505") }
    }

    @Test fun theSongThatPlaysIsSkippedWhenAiContentIsTurnedOff() {
        screen.runOnIdle { model.play(mixed, 1) }
        screen.waitUntil(30_000) { model.state.value.playback.track?.id == "502" }
        screen.runOnIdle { model.settings { it.copy(allowAiContent = false) } }
        screen.waitUntil(30_000) {
            queue == listOf("501", "503", "505") && model.state.value.playback.track?.id == "503"
        }
    }

    /** Brings [what] of the library onto a screen that is too low for all of it. */
    private fun bringUp(what: SemanticsMatcher) {
        screen.waitUntil(15_000) {
            screen.onAllNodesWithTag("library-list").fetchSemanticsNodes().isNotEmpty()
        }
        screen.onNodeWithTag("library-list").performScrollToNode(what)
    }

    @Test fun aGreyedSavedSongShowsTheMessageAndShuffleStartsTheSongsThatMayPlay() {
        fake.tracks.addAll(listOf(701, 702))
        fake.marked.add(702)
        screen.runOnIdle {
            model.settings { it.copy(allowAiContent = false) }
            model.sync()
        }
        screen.waitUntil(30_000) {
            model.state.value.favorites.map(Track::id).toSet() == setOf("701", "702")
        }
        screen.onNode(hasText("Library") and hasClickAction()).performClick()
        bringUp(hasText("Song 702"))
        screen.onAllNodesWithTag("ai-tag", useUnmergedTree = true).assertCountEquals(1)
        screen.onAllNodesWithTag("ai-blocked", useUnmergedTree = true).assertCountEquals(1)
        screen.runOnIdle { model.messageShown() }
        screen.onNodeWithText("Song 702").performClick()
        screen.waitUntil(10_000) {
            screen.onAllNodesWithText(
                "AI content is turned off in Settings"
            ).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("The greyed song did not start", emptyList<String>(), queue)
        // Shuffle on the title starts the songs that may play.
        bringUp(hasTestTag("shuffle-all"))
        screen.onNodeWithTag("shuffle-all").performClick()
        screen.waitUntil(30_000) { queue == listOf("701") }
    }

    @Test fun theTabOfTheSavedTracksIsNamedLikeTheOtherTabsAndThePlayerNamesTheListThatPlays() {
        fake.tracks.addAll(listOf(701, 702))
        screen.runOnIdle { model.sync() }
        screen.waitUntil(30_000) {
            model.state.value.favorites.map(Track::id).toSet() == setOf("701", "702")
        }
        screen.onNode(hasText("Library") and hasClickAction()).performClick()
        bringUp(hasText("Song 702"))
        bringUp(hasText("Tracks") and hasClickAction())
        screen.onNode(hasText("Tracks") and hasClickAction()).assertIsDisplayed()
        screen.onAllNodes(hasText("Saved tracks") and hasClickAction()).assertCountEquals(0)
        // The player names the list for a tap on a song and for Shuffle. Another list plays first
        // each time, so the name has to change.
        val source = { model.state.value.playback.source }
        // The song that plays is also in the small player, so the row of the list is the one that
        // is not in it.
        val row = hasText("Song 701") and !hasAnyAncestor(hasTestTag("mini-player"))
        for (start in listOf<() -> Unit>({
            screen.onNode(row).performClick()
        }, {
            bringUp(hasTestTag("shuffle-all"))
            screen.onNodeWithTag("shuffle-all").performClick()
        })) {
            // The song 701 plays first, so that the small player shows the title that the row of
            // the list has too.
            screen.runOnIdle {
                model.play(model.state.value.favorites.sortedBy(Track::id), 0, "Another list")
            }
            screen.waitUntil(15_000) { source() == "Another list" }
            screen.waitUntil(15_000) {
                screen.onAllNodesWithTag("mini-player").fetchSemanticsNodes().isNotEmpty()
            }
            bringUp(row)
            screen.onAllNodes(row).assertCountEquals(1)
            start()
            screen.waitUntil(30_000) { source() == "Saved tracks" }
        }
    }

    @Test fun aQueueOfOnlyMarkedSongsEmptiesWhenAiContentIsTurnedOff() {
        // Every song of the queue goes, the one that plays included. The removal of one song makes
        // the player tell its listeners at once, and the listener that keeps marked songs out of
        // the queue must not start a second removal inside the first.
        val marked = mixed.filter(Track::ai)
        screen.runOnIdle { model.play(marked, 1) }
        screen.waitUntil(30_000) { queue == marked.map(Track::id) }
        screen.runOnIdle { model.settings { it.copy(allowAiContent = false) } }
        screen.waitUntil(30_000) { queue.isEmpty() }
        screen.runOnIdle { model.settings { it.copy(allowAiContent = true) } }
        screen.runOnIdle { model.play(mixed, 0) }
        screen.waitUntil(30_000) { queue == mixed.map(Track::id) }
    }

    @Test fun markedSongsBesideEachOtherLeaveTheQueueAndTheOthersStay() {
        val songs = listOf(mixed[0], mixed[1], mixed[3], mixed[2], mixed[5], mixed[4])
        screen.runOnIdle { model.play(songs, 0) }
        screen.waitUntil(30_000) { queue == songs.map(Track::id) }
        screen.runOnIdle { model.settings { it.copy(allowAiContent = false) } }
        screen.waitUntil(30_000) { queue == listOf("501", "503", "505") }
    }

    @Test fun aMarkedSongIsNotQueuedAndTheListenerIsTold() {
        screen.runOnIdle { model.settings { it.copy(allowAiContent = false) } }
        screen.runOnIdle { model.play(listOf(mixed[0])) }
        screen.waitUntil(30_000) { queue == listOf("501") }
        screen.runOnIdle {
            model.messageShown()
            model.queue(mixed[1])
        }
        screen.waitUntil(10_000) {
            model.state.value.message == "AI content is turned off in Settings"
        }
        assertEquals(listOf("501"), queue)
    }

    @Test fun aListOfOnlyMarkedSongsPlaysNothingAndTheListenerIsTold() {
        screen.runOnIdle { model.settings { it.copy(allowAiContent = false) } }
        screen.runOnIdle {
            model.messageShown()
            model.playTracks(listOf(mixed[1], mixed[3]), shuffle = false)
        }
        screen.waitUntil(10_000) {
            model.state.value.message == "AI content is turned off in Settings"
        }
        assertEquals(emptyList<String>(), queue)
    }

    @Test fun anEmptyRadioTellsTheListenerAndPlaysNothing() {
        // Only the message of the empty radio counts, not one that was there before.
        screen.runOnIdle { model.messageShown() }
        screen.runOnIdle { model.playTrackRadio(seed) }
        val told = screen.activity.getString(R.string.notify_no_radio_track)
        screen.waitUntil(30_000) { model.state.value.message == told }
        assertEquals(emptyList<String>(), queue)
    }

    @Test fun theQueueIsSavedOnTheAccountInPartsOfFiftyAndInOrder() {
        val songs = (301..420).map { Track("$it", "Song $it", "Artist", "Album", "5") }
        screen.runOnIdle { model.play(songs) }
        screen.waitUntil(30_000) { model.state.value.playback.queue.size == 120 }
        screen.runOnIdle { model.saveQueueAsPlaylist("Road trip", PlaylistHome.Account) }
        screen.waitUntil(30_000) { fake.playlistItems.values.sumOf { it.size } == 120 }
        val made = fake.playlistItems.entries.single()
        assertEquals(
            "The songs were added in the order of the queue",
            (301..420).toList(),
            made.value.toList()
        )
        val sent = fake.forms.filter { it.first.endsWith("/items") }.map {
            it.second.substringAfter("trackIds=").substringBefore("&").let { ids ->
                java.net.URLDecoder.decode(ids, "UTF-8").split(',').size
            }
        }
        assertEquals("Each request holds at most fifty songs", listOf(50, 50, 20), sent)
        val positions = fake.forms.filter {
            it.first.endsWith("/items")
        }.map { it.second.substringAfter("toIndex=").substringBefore("&").toInt() }
        assertEquals("Each part goes to the end of the playlist", listOf(0, 50, 100), positions)
        assertEquals(
            "The new playlist is on the screen",
            true,
            model.state.value.playlists.any { it.title == "Road trip" }
        )
    }

    @Test fun theQueueIsSavedOnTheDeviceWhenTheListenerChoosesTheDevice() {
        val songs = (501..503).map { Track("$it", "Device song $it", "Artist", "Album", "5") }
        screen.runOnIdle { model.play(songs) }
        screen.waitUntil(30_000) { model.state.value.playback.queue.size == 3 }
        val before = fake.log.size
        screen.runOnIdle { model.saveQueueAsPlaylist("On the phone", PlaylistHome.Device) }
        // The playlist is made first and takes its songs one after the other, so the wait is for
        // the last of them.
        screen.waitUntil(30_000) {
            app.library.playlists().firstOrNull { it.title == "On the phone" }?.trackIds?.size == 3
        }
        val saved = app.library.playlists().single { it.title == "On the phone" }
        assertEquals(listOf("501", "502", "503"), saved.trackIds)
        assertTrue(
            "Nothing about playlists went to TIDAL",
            fake.since(before).none { it.contains("playlists") && !it.startsWith("GET") }
        )
        app.library.deletePlaylist(saved.id)
    }

    @Test fun aFolderHoldsAPlaylistAndDeletingItBringsThePlaylistBackToTheTopLevel() {
        fake.playlists.add("a")
        screen.runOnIdle { model.sync() }
        screen.waitUntil(30_000) {
            model.state.value.playlists.size == 1 && !model.state.value.syncing
        }
        screen.runOnIdle { model.createFolder("Road") }
        screen.waitUntil(30_000) { fake.folders.values.contains("Road") }
        val folderId = fake.folders.entries.single().key
        screen.waitUntil(30_000) {
            model.state.value.folders["root"]?.any {
                it.type == ReleaseType.FOLDER && it.title == "Road"
            } == true
        }
        val playlist = model.state.value.playlists.single()
        screen.runOnIdle { model.moveToFolder(playlist, folderId) }
        screen.waitUntil(30_000) { fake.folderOf["a"] == folderId }
        screen.waitUntil(30_000) {
            model.state.value.folders["root"]?.none { it.type == ReleaseType.PLAYLIST } == true
        }
        val folder = model.state.value.folders["root"]!!.single { it.type == ReleaseType.FOLDER }
        screen.runOnIdle { model.deleteFolder(folder) }
        screen.waitUntil(30_000) { fake.folders.isEmpty() }
        assertEquals(
            "The playlist went back to the top level before the folder went",
            "root",
            fake.folderOf["a"]
        )
        screen.waitUntil(30_000) {
            model.state.value.folders["root"]?.any { it.type == ReleaseType.PLAYLIST } == true &&
                model.state.value.folders["root"]?.none { it.type == ReleaseType.FOLDER } == true
        }
    }

    @Test fun aFolderCanBeRenamed() {
        screen.runOnIdle { model.createFolder("Road") }
        screen.waitUntil(30_000) {
            model.state.value.folders["root"]?.any { it.title == "Road" } == true
        }
        val folder = model.state.value.folders["root"]!!.single { it.title == "Road" }
        screen.runOnIdle { model.renameFolder(folder, "Trip") }
        screen.waitUntil(30_000) {
            model.state.value.folders["root"]?.any { it.title == "Trip" } == true
        }
        assertEquals(listOf("Trip"), fake.folders.values.toList())
    }
}
