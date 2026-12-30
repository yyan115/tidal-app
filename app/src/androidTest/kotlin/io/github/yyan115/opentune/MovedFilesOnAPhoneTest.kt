package io.github.yyan115.opentune

import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A folder that is renamed inside a music folder, as with a file manager. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class MovedFilesOnAPhoneTest {
    @get:Rule(order = -1)
    val cleanup = LibraryCleanup()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val resolver get() = app.contentResolver
    private lateinit var scenario: ActivityScenario<MainActivity>

    private val model: MainViewModel
        get() {
            var found: MainViewModel? = null
            scenario.onActivity { found = ViewModelProvider(it)[MainViewModel::class.java] }
            return checkNotNull(found)
        }

    @Before fun open() {
        app.settings.update { it.copy(welcomeDone = true) }
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After fun close() {
        scenario.close()
        for (kept in resolver.persistedUriPermissions) {
            resolver.releasePersistableUriPermission(
                kept.uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 30_000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "Waited for $what" }
            Thread.sleep(50)
        }
    }

    private fun create(tree: Uri, parent: Uri, mime: String, name: String) = checkNotNull(
        DocumentsContract.createDocument(resolver, parent, mime, name)
    ) { "$name in $tree" }

    private fun sound(samples: Int): ByteArray {
        val wave = ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        wave.put("RIFF".toByteArray()).putInt(36 + samples * 2).put("WAVE".toByteArray())
        wave.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
        wave.putInt(8_000).putInt(16_000).putShort(2).putShort(16)
        wave.put("data".toByteArray()).putInt(samples * 2)
        return wave.array()
    }

    private fun scanned() = waitFor("the scan") { app.folders.scans.value.isEmpty() }

    private fun songs(tree: Uri): List<Track> {
        val folder = app.library.folders().single { it.uri == tree.toString() }
        return app.library.folderTrackIds(folder.id).mapNotNull(app.library::get)
    }

    // Fixes: Songs lost from playlists after a folder inside a music folder was renamed or moved
    @Test fun aRenamedFolderKeepsItsSongsInPlaylistsPlaysAndSavedSongs() {
        val tree = OutsidePicker(scenario).folder("music-${System.nanoTime()}")
        val root = DocumentsContract.buildDocumentUriUsingTree(
            tree,
            DocumentsContract.getTreeDocumentId(tree)
        )
        val album = create(tree, root, DocumentsContract.Document.MIME_TYPE_DIR, "Old name")
        for ((number, name) in listOf("One.wav", "Two.wav").withIndex()) {
            val file = create(tree, album, "audio/x-wav", name)
            checkNotNull(resolver.openOutputStream(file)).use {
                it.write(sound(4_000 + number * 800))
            }
        }
        runBlocking { model.addDeviceFolder(tree).join() }
        scanned()
        val before = songs(tree).sortedBy { it.title }
        assertEquals(listOf("One", "Two"), before.map { it.title })
        val list = keep(before)
        checkNotNull(DocumentsContract.renameDocument(resolver, album, "New name"))
        val music = app.library.folders().single { it.uri == tree.toString() }
        runBlocking { model.rescanDeviceFolder(music.id).join() }
        scanned()
        assertKept(list, before.map { it.id })
    }

    // Fixes: Playlists, saved songs and plays lost when a renamed folder is picked again
    @Test fun aRenamedMusicFolderThatIsPickedAgainKeepsItsSongs() {
        val picker = OutsidePicker(scenario)
        val name = "picked-${System.nanoTime()}"
        val old = picker.folder(name, songs = 2)
        runBlocking { model.addDeviceFolder(old).join() }
        scanned()
        val list = keep(songs(old).sortedBy { it.title })
        val root = DocumentsContract.buildDocumentUriUsingTree(
            old,
            DocumentsContract.getTreeDocumentId(old)
        )
        checkNotNull(DocumentsContract.renameDocument(resolver, root, "$name-new"))
        val again = picker.folder("$name-new")
        runBlocking { model.addDeviceFolder(again).join() }
        scanned()
        val removed = app.library.folders().single { it.uri == old.toString() }
        runBlocking { model.removeDeviceFolder(removed.id).join() }
        assertKept(list, songs(again).sortedBy { it.title }.map { it.id })
        assertEquals(2, app.library.localTracks().size)
    }

    /** The listener puts the songs into a playlist, saves them and plays them. */
    private fun keep(songs: List<Track>): String {
        val list = app.library.createPlaylist("Mix").id
        for (song in songs) {
            app.library.addToPlaylist(list, song)
            app.library.setFavorite(song, true)
            app.library.recordPlay(song, 90_000)
        }
        return list
    }

    private fun assertKept(list: String, ids: List<String>) {
        assertEquals("The playlist", ids, app.library.playlistTracks(list).map { it.id })
        assertEquals("The saved songs", ids.toSet(), app.library.favorites().map { it.id }.toSet())
        assertEquals("The plays", ids.toSet(), app.library.topTracks(0).map { it.track.id }.toSet())
        for (song in app.library.playlistTracks(list)) {
            checkNotNull(resolver.openInputStream(Uri.parse(song.localUri))).close()
        }
    }
}
