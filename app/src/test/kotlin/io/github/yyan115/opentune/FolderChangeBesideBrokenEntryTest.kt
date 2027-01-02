package io.github.yyan115.opentune

import android.app.Application
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.promptServer
import io.github.yyan115.opentune.ui.MainViewModel
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * TIDAL sends the top folder with an entry that cannot be read. A folder that the listener deletes
 * in the app, and a playlist that they move, leave their place all the same.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class FolderChangeBesideBrokenEntryTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val server = promptServer()
    private val screens = ViewModelStore()

    @Volatile private var deleted = false

    @Volatile private var movedTo = TidalClient.ROOT_FOLDER

    private fun rows(folder: String): List<String> {
        val playlist =
            """{"itemType":"PLAYLIST","data":{"uuid":"p-1","title":"One"}}"""
                .takeIf { movedTo == folder }
        if (folder != TidalClient.ROOT_FOLDER) return listOfNotNull(playlist)
        return listOfNotNull(
            """{"itemType":"FOLDER","name":"Jazz","data":{"id":"f1"}}""",
            """{"itemType":"FOLDER","name":"Soul","data":{"id":"f2"}}""".takeIf { !deleted },
            """{"itemType":"FOLDER","name":"Broken","data":{}}""",
            playlist
        )
    }

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val path = url.encodedPath
                if (path.endsWith("/folders/remove")) deleted = true
                if (path.endsWith("/folders/move")) movedTo = url.queryParameter("folderId")!!
                val rows = if (path.endsWith("/playlists/folders")) {
                    rows(url.queryParameter("folderId")!!)
                } else {
                    emptyList()
                }
                return MockResponse()
                    .setBody("""{"totalNumberOfItems":${rows.size},"items":$rows}""")
            }
        }
        server.start()
        // The model asks for the playback service, which Robolectric does not run.
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app as Application).declareActionUnbindable(it) }
        app.settings.update { it.copy(checkUpdates = false, offline = false) }
        val sessions = object : SessionStore {
            override fun read() =
                Session("a", "r", System.currentTimeMillis() + 3_600_000, "1", "US")

            override fun write(session: Session) = Unit

            override fun clear() = Unit
        }
        app.replaceTidal(
            TidalClient(
                { ClientIdentity("test-client", "test-secret") },
                sessions,
                apiBase = server.url("/v1/").toString(),
                apiBaseV2 = server.url("/v2/").toString()
            )
        )
    }

    @After fun stop() {
        screens.clear()
        app.replaceTidal(null)
        server.shutdown()
    }

    private fun MainViewModel.folder(id: String) =
        state.value.folders[id].orEmpty().map(Release::id)

    @Test fun aMovedPlaylistAndADeletedFolderAreNotKeptWithTheEntryThatCannotBeRead() {
        val factory = ViewModelProvider.AndroidViewModelFactory(app)
        val model = ViewModelProvider(screens, factory)[MainViewModel::class.java]
        val top = TidalClient.ROOT_FOLDER
        runUntil("the first load") { "p-1" in model.folder(top) && !model.state.value.syncing }
        val opened = model.loadFolder("f1")
        runUntil("the folder") { opened.isCompleted }
        val moved = model.moveToFolder(
            Release("p-1", "One", "", type = ReleaseType.PLAYLIST),
            "f1"
        )
        runUntil("the move") { moved.isCompleted }
        assertEquals("After the move", listOf("f1", "f2"), model.folder(top))
        assertEquals(listOf("p-1"), model.folder("f1"))
        val gone = model.deleteFolder(Release("f2", "Soul", "", type = ReleaseType.FOLDER))
        runUntil("the deletion") { gone.isCompleted }
        assertEquals("After the deletion", listOf("f1"), model.folder(top))
    }
}
