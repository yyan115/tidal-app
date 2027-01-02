package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.BackupManager
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.playback.SavedQueueFiles
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The whole way of a listener with own files in two playlists, with songs of TIDAL between them: a
 * backup, a new installation, the restore, and the files added one by one and as a folder. The
 * playlists, the queue and shuffle take the songs that have their files at each step, also after
 * the player started anew.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class OwnSongsWayTest {
    @get:Rule(order = -4)
    val freeService = FreePlayerService()

    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val base get() = File(app.filesDir, "documents-test/own-way")
    private var screen: ActivityScenario<MainActivity>? = null
    private lateinit var model: MainViewModel

    private val own = listOf("night-walk.flac", "cover-a1.flac", "cover-a2.flac", "cover-b.flac")

    @Before fun prepare() {
        base.deleteRecursively()
        app.settings.update { it.copy(welcomeDone = true, setupPending = false, offline = true) }
        app.library.playlists().forEach { app.library.deletePlaylist(it.id) }
    }

    @After fun close() {
        screen?.close()
        app.library.folders().forEach { app.library.removeFolder(it.id) }
        base.deleteRecursively()
    }

    private fun show() {
        screen = ActivityScenario.launch(MainActivity::class.java).also { scenario ->
            scenario.onActivity { model = ViewModelProvider(it)[MainViewModel::class.java] }
        }
        awaitThePlayer(model)
    }

    private fun tree(path: String): Uri = DocumentsContract.buildTreeDocumentUri(
        "${app.packageName}.testdocuments",
        path
    )

    /** Copies the song [asset] to [path] below the folder of the test. */
    private fun put(path: String, asset: String) {
        val file = File(base, path).apply { parentFile!!.mkdirs() }
        instrumentation.context.assets.open(asset)
            .use { input -> file.outputStream().use(input::copyTo) }
    }

    private fun add(path: String): Track = runBlocking {
        val document =
            DocumentsContract.buildDocumentUriUsingTree(tree("root"), "root/own-way/$path")
        app.importer.import(document, direct = true)
    }

    private fun tidal(number: Int) =
        Track("424240$number", "Streamed $number", "Some Artist", durationMs = 200_000)

    private fun songs(title: String): List<Track> {
        val playlist = app.library.playlists().single { it.title == title }
        return app.library.playlistTracks(playlist.id)
    }

    private fun open(title: String) {
        val playlist = app.library.playlists().single { it.title == title }
        compose.runOnIdle {
            model.open(Release(playlist.id, title, "", type = ReleaseType.PLAYLIST))
        }
        compose.waitForIdle()
    }

    /**
     * Waits until [count] songs of the open playlist miss their file, and looks at the row of every
     * song. A small screen does not show all of them at once.
     */
    private fun greyRows(count: Int) {
        fun songs() = model.state.value.detailTracks
        compose.waitUntil(20_000) {
            songs().isNotEmpty() && songs().count { it.isMissingFile } == count
        }
        for (song in songs()) {
            compose.onNodeWithTag("detail-list").performScrollToNode(hasText(song.title))
            val grey = hasTestTag("file-missing") and hasText(song.title)
            compose.waitUntil("${song.title} is grey: ${song.isMissingFile}", 20_000) {
                compose.onAllNodes(grey).fetchSemanticsNodes().isNotEmpty() == song.isMissingFile
            }
        }
        compose.onNodeWithTag("detail-list").performScrollToIndex(0)
    }

    private fun queue() = model.state.value.playback.queue.map(Track::title)

    /** Presses the button with [tag] over the list and gives the queue that it starts. */
    private fun press(tag: String): List<String> {
        compose.runOnIdle { model.stopPlayback() }
        compose.waitUntil(20_000) { queue().isEmpty() }
        compose.onNodeWithTag("detail-list").performScrollToNode(hasTestTag(tag))
        compose.onAllNodesWithTag(tag).onFirst().performClick()
        compose.waitUntil(20_000) { queue().isNotEmpty() }
        return queue()
    }

    /**
     * Presses Play over the list, which keeps the shuffle that the player has, and waits until the
     * song [first] plays in a queue of [songs].
     */
    private fun playsFirst(first: String, songs: List<String>) {
        val queue = press("play-all")
        assertEquals(songs.sorted(), queue.sorted())
        assertEquals(first, queue.first())
        compose.waitUntil(20_000) { model.state.value.playback.playing }
        compose.runOnIdle { model.togglePlay() }
    }

    /**
     * Ends the screen and the player, and starts both again, as a restart of the app does. The
     * queue is then the one that the player had written, with the songs [present].
     */
    private fun startAnew(present: List<String>) {
        val files = SavedQueueFiles(app)
        fun saved() = files.songs.getString("queue", null)
            ?.let { text -> JsonCodec.decodeTracks(text).map(Track::title) }.orEmpty()
        // The player writes its queue a moment after a change.
        compose.waitUntil(20_000) { saved().sorted() == present.sorted() }
        screen?.close()
        app.stopService(Intent().setComponent(ComponentName(app, PlaybackService::class.java)))
        compose.waitUntil(20_000) { PlaybackService.openSession == null }
        val written = saved()
        assertEquals(present.sorted(), written.sorted())
        show()
        compose.waitUntil(20_000) { queue().size == present.size }
        assertEquals("The queue after a restart", written, queue())
    }

    @Test fun ownSongsFindTheirFilesOnANewInstallationAndPlay() {
        own.forEach { put("old/$it", it) }
        val files = own.map { add("old/$it") }
        val (walk, first, second, third) = files
        val road = app.library.createPlaylist("Road")
        listOf(walk, tidal(1), first, tidal(2)).forEach { app.library.addToPlaylist(road.id, it) }
        val walking = app.library.createPlaylist("Walk")
        listOf(tidal(3), second, third).forEach { app.library.addToPlaylist(walking.id, it) }
        app.library.recordPlay(walk, 60_000, 1_700_000_000_000)
        app.library.recordPlay(second, 60_000, 1_700_000_000_001)
        app.library.setFavorite(walk, true)
        val inRoad = songs("Road").map(Track::title)
        val inWalk = songs("Walk").map(Track::title)
        val backup = BackupManager(app).text()

        // A new installation has no library, none of the files and no queue.
        app.library.atomically {
            val database = app.library.writableDatabase
            listOf(
                "playlist_tracks",
                "playlists",
                "plays",
                "tracks",
                "local_sources",
                "folder_tracks",
                "local_folders"
            ).forEach { database.delete(it, null, null) }
        }
        base.deleteRecursively()
        BackupManager(app).restore(backup)
        assertEquals(inRoad, songs("Road").map(Track::title))
        assertEquals(inWalk, songs("Walk").map(Track::title))
        assertEquals(2, app.library.exportPlays().size)
        assertEquals(listOf(walk.title), app.library.favorites().map(Track::title))
        show()
        open("Road")
        greyRows(2)
        val streamed = listOf("Streamed 1", "Streamed 2")
        repeat(3) { assertEquals(streamed, press("shuffle-all").sorted()) }

        // One file comes back by hand, under another name.
        put("new/walking.flac", own[0])
        val _ = add("new/walking.flac")
        greyRows(1)
        val present = listOf(walk.title) + streamed
        playsFirst(walk.title, present)
        repeat(3) { assertEquals(present.sorted(), press("shuffle-all").sorted()) }
        startAnew(present)

        // The rest comes back as a folder.
        own.drop(1).forEach { put("new/music/$it", it) }
        val folder = app.library.addFolder(tree("root/own-way/new/music").toString(), "Music")
        app.folders.rescan(folder)
        compose.waitUntil(60_000) {
            (songs("Road") + songs("Walk")).none { it.isMissingFile }
        }
        assertEquals(inRoad, songs("Road").map(Track::title))
        assertEquals(inWalk, songs("Walk").map(Track::title))
        assertEquals(
            listOf(walk.title, second.title),
            app.library.exportPlays().map { it.track.title }
        )
        assertTrue(app.library.favorites().single().onDevice)
        open("Road")
        greyRows(0)
        playsFirst(walk.title, inRoad)
        assertEquals(inRoad.sorted(), press("shuffle-all").sorted())
        open("Walk")
        greyRows(0)
        assertEquals(inWalk.sorted(), press("play-all").sorted())
        compose.runOnIdle { model.stopPlayback() }
    }
}
