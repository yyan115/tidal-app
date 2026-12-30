package io.github.yyan115.opentune

import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.DocumentKey
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadCancelReceiver
import io.github.yyan115.opentune.data.LocalImporter
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A full storage refuses every write to the library. An action that writes on a thread of its own
 * leaves the app open, which on a phone ends with every error that nothing catches.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class FullStorageCancelTest {
    @get:Rule(order = -1)
    val cleanup = LibraryCleanup()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val database: SQLiteDatabase get() = app.library.writableDatabase
    private val triggers = mutableListOf<String>()
    private val song = Track("3303", "Waits", "Artist")

    @After fun writeAgain() {
        triggers.forEach { database.execSQL("DROP TRIGGER IF EXISTS $it") }
        app.downloads.cancel(song.id)
    }

    private fun refuseEveryWrite() {
        for (table in listOf("tracks", "local_sources", "download_queue")) {
            for (change in listOf("INSERT", "UPDATE", "DELETE")) {
                val name = "full_${table}_$change"
                database.execSQL(
                    "CREATE TRIGGER $name BEFORE $change ON $table " +
                        "BEGIN SELECT RAISE(ABORT, 'database or disk is full'); END"
                )
                triggers += name
            }
        }
    }

    private fun waitForLine(text: String, since: Long) {
        val end = System.currentTimeMillis() + 30_000
        while (app.debugLog.entries().none { it.at >= since && text in it.text }) {
            check(System.currentTimeMillis() < end) { "No line with $text" }
            Thread.sleep(50)
        }
        // The thread that wrote the line goes on to the library, where an error ends the app.
        Thread.sleep(2_000)
    }

    // Fixes: App closing after Cancel in the download notification with full storage
    @Test fun cancelInTheNotificationWithAFullStorageKeepsTheAppOpen() {
        val _ = app.downloads.list.add(listOf(Download(song)))
        val since = System.currentTimeMillis()
        refuseEveryWrite()
        DownloadCancelReceiver.intent(app, song).send()
        waitForLine("download cancelled from the notification", since)
        assertEquals("The song waits on", 1, app.downloads.list.rows(0, 10).size)
    }

    @Test fun theStartAfterAnUpdateWithAFullStorageKeepsTheAppOpen() {
        val file = File(app.filesDir, "full-storage.flac")
        instrumentation.context.assets.open("night-walk.flac").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        val _ = runBlocking { app.importer.import(Uri.fromFile(file), direct = true) }
        val source = checkNotNull(app.library.sourceFor(DocumentKey.of("${Uri.fromFile(file)}")))
        app.library.recordSource(source.copy(version = LocalImporter.VERSION - 1))
        val since = System.currentTimeMillis()
        refuseEveryWrite()
        app.folders.rescanStale()
        waitForLine("file added by hand", since)
        file.delete()
    }
}
