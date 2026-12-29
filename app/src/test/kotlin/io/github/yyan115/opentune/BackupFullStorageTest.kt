package io.github.yyan115.opentune

import android.net.Uri
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** A restore into a library that cannot be written, as with a full storage. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class BackupFullStorageTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val models = ViewModelStore()
    private val message = "The backup could not be restored. Check available storage and try again."

    @get:Rule val folder = TemporaryFolder()

    @After fun close() = models.clear()

    private fun model(): MainViewModel {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        return MainViewModel(app).also {
            models.put("model", it)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun song(number: Int) = JSONObject().put("id", "$number")
        .put("title", "Title $number " + "x".repeat(2_000)).put("artist", "Artist")

    private fun backup(): File = folder.newFile().apply {
        writeText(
            JSONObject().put("format", "opentune-backup").put("version", 1)
                .put("settings", JSONObject().put("theme", "ember"))
                .put(
                    "playlists",
                    JSONArray().put(
                        JSONObject().put("title", "Mix")
                            .put("tracks", JSONArray(List(300) { song(it) }))
                    )
                ).put(
                    "plays",
                    JSONArray(
                        List(20) {
                            JSONObject().put("track", song(1_000 + it)).put("playedAt", 1_000L + it)
                                .put("listenedMs", 5L)
                        }
                    )
                ).toString()
        )
    }

    private fun restore(model: MainViewModel, file: File): String? {
        model.messageShown()
        // The restore asks the main thread for something at times, so this thread goes on with it.
        val restoring = model.importBackup(Uri.fromFile(file))
        val end = System.nanoTime() + 60_000_000_000L
        while (!restoring.isCompleted) {
            assertTrue("The restore did not end", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
        shadowOf(Looper.getMainLooper()).idle()
        return model.state.value.message
    }

    // Fixes: Backup blamed when a restore fails with full storage
    @Test fun aRestoreWithAFullStorageNamesTheStorageAndLeavesTheSettings() {
        val model = model()
        app.settings.update { it.copy(theme = "gold") }
        // The library takes no song, as on a full phone.
        app.library.writableDatabase.execSQL(
            "CREATE TRIGGER full BEFORE INSERT ON tracks BEGIN SELECT RAISE(ABORT,'full'); END"
        )
        assertEquals(message, restore(model, backup()))
        assertEquals("gold", app.settings.state.value.theme)
    }

    // Fixes the kind (table): Backup blamed when a restore fails with full storage
    @Test fun aRestoreThatStopsAtAnyStepCanBeRunAgain() {
        val model = model()
        val file = backup()
        for (table in listOf("tracks", "playlists", "playlist_tracks", "plays")) {
            app.library.playlists().forEach { app.library.deletePlaylist(it.id) }
            app.library.writableDatabase.delete("plays", null, null)
            app.library.writableDatabase.delete("tracks", null, null)
            app.settings.update { it.copy(theme = "gold") }
            app.library.writableDatabase.execSQL(
                "CREATE TRIGGER full BEFORE INSERT ON $table BEGIN SELECT RAISE(ABORT,'full'); END"
            )
            assertEquals(table, message, restore(model, file))
            assertEquals(table, "gold", app.settings.state.value.theme)
            app.library.writableDatabase.execSQL("DROP TRIGGER full")
            val _ = restore(model, file)
            assertEquals(table, "ember", app.settings.state.value.theme)
            val playlist = app.library.playlists().single()
            assertEquals(table, 300, playlist.trackIds.size)
            assertEquals(table, 20, app.library.exportPlays().size)
        }
    }
}
