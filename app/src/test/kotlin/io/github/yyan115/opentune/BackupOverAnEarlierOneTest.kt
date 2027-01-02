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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** A backup that replaces an earlier one takes its place only when the library could be read. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class BackupOverAnEarlierOneTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val models = ViewModelStore()

    @get:Rule val folder = TemporaryFolder()

    @After fun close() = models.clear()

    private fun model(): MainViewModel {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)
            .forEach { shadowOf(app).declareActionUnbindable(it) }
        return MainViewModel(app).also {
            models.put("model", it)
            awaitTheMissingPlayer(it)
            // A first reading after the change of a test would tell of a fault of its own.
            until("The lists were not read") { it.state.value.library.read }
        }
    }

    private fun until(missing: String, met: () -> Boolean) {
        val end = System.nanoTime() + 60_000_000_000L
        while (!met()) {
            assertTrue(missing, System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
    }

    private fun save(model: MainViewModel, file: File): String? {
        model.messageShown()
        val saving = model.exportBackup(Uri.fromFile(file))
        until("The backup did not end") { saving.isCompleted }
        shadowOf(Looper.getMainLooper()).idle()
        return model.state.value.message
    }

    @Test fun aLibraryThatCannotBeReadLeavesTheEarlierBackup() {
        val model = model()
        val file = folder.newFile().apply { writeText("the earlier backup") }
        app.library.writableDatabase.execSQL("ALTER TABLE playlists RENAME TO hidden_playlists")
        assertEquals(app.getString(R.string.notify_backup_failed), save(model, file))
        assertEquals("the earlier backup", file.readText())
    }

    @Test fun aWholeBackupTakesThePlaceOfALongerEarlierOne() {
        val model = model()
        val file = folder.newFile().apply { writeText("x".repeat(100_000)) }
        val _ = app.library.createPlaylist("Mix")
        assertEquals(app.getString(R.string.notify_backup_saved), save(model, file))
        val written = file.readText()
        assertTrue(written.take(40), written.startsWith("""{"format":"opentune-backup""""))
        assertTrue(written.takeLast(40), written.endsWith("}\n"))
        val left = app.cacheDir.listFiles().orEmpty().filter { it.name.startsWith("backup") }
        assertEquals(emptyList<File>(), left)
    }
}
