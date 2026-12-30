package io.github.yyan115.opentune

import android.content.Intent
import android.database.sqlite.SQLiteException
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.DocumentKey
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadCancelReceiver
import io.github.yyan115.opentune.data.LocalImporter
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * Actions that write the library on a thread of their own, while a full storage refuses every
 * write. The app stays open.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class FullStorageActionsTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val storage = FakeStorage.install(app)

    /** What no part of the app caught. On a phone each of these closes the app. */
    private val uncaught = CopyOnWriteArrayList<Throwable>()
    private val handler = Thread.getDefaultUncaughtExceptionHandler()

    @Before fun open() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        Thread.setDefaultUncaughtExceptionHandler { _, error -> uncaught += error }
    }

    @After fun close() {
        Thread.setDefaultUncaughtExceptionHandler(handler)
    }

    private fun refuseEveryWrite() {
        val database = app.library.writableDatabase
        for (table in listOf("tracks", "local_sources", "download_queue")) {
            for (change in listOf("INSERT", "UPDATE", "DELETE")) {
                database.execSQL(
                    "CREATE TRIGGER full_${table}_$change BEFORE $change ON $table " +
                        "BEGIN SELECT RAISE(ABORT, 'database or disk is full'); END"
                )
            }
        }
    }

    private fun waitForTheThreads() {
        val end = System.nanoTime() + 30_000_000_000L
        while (Thread.getAllStackTraces().keys.any { it.name == "download-cancel" }) {
            check(System.nanoTime() < end) { "The cancel has not ended" }
            Thread.sleep(5)
        }
    }

    /** The press of Cancel in the notification of the download of [song]. */
    private fun pressCancel(song: Track) {
        val intent = shadowOf(DownloadCancelReceiver.intent(app, song)).savedIntent
        app.sendBroadcast(Intent(intent))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        waitForTheThreads()
    }

    // Fixes: App closing after Cancel in the download notification with full storage
    @Test fun cancelInTheNotificationWithAFullStorageKeepsTheAppOpen() {
        val song = Track("3301", "Waits", "Artist")
        val _ = app.downloads.list.add(listOf(Download(song)))
        refuseEveryWrite()
        pressCancel(song)
        assertEquals(emptyList<Throwable>(), uncaught.toList())
        assertEquals("The song waits on", 1, app.downloads.list.rows(0, 10).size)
    }

    // Fixes the kind (table): App closing after Cancel in the download notification with full storage
    @Test fun noActionOnAThreadOfItsOwnClosesTheAppWhileTheStorageIsFull() {
        val song = Track("3302", "Waits", "Artist")
        val _ = app.downloads.list.add(listOf(Download(song)))
        val file = storage.put("By hand.wav", SongFiles.wav(16, 48_000, 4_800) { it })
        val _ = runBlocking { app.importer.import(file, direct = true) }
        val source = checkNotNull(app.library.sourceFor(DocumentKey.of("$file")))
        app.library.recordSource(source.copy(version = LocalImporter.VERSION - 1))
        refuseEveryWrite()
        val actions = mapOf<String, () -> Unit>(
            "Cancel in the notification" to { pressCancel(song) },
            "the start after an update that reads files again" to {
                runBlocking { app.folders.refreshFiles() }
            }
        )
        for ((action, run) in actions) {
            try {
                run()
            } catch (error: SQLiteException) {
                throw AssertionError("$action passed on: ${error.message}")
            }
            assertEquals(action, emptyList<Throwable>(), uncaught.toList())
        }
    }
}
