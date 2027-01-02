package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.BackupFile
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DownloadMigration
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.data.FolderCover
import io.github.yyan115.opentune.data.LibraryStore
import io.github.yyan115.opentune.data.SecureSessionStore
import io.github.yyan115.opentune.data.openOrLog
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.playback.setSongRecord
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.saveLog
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Every fault of the app outside TIDAL and the player, caused the way it happens on a phone: a file
 * or a folder that Android does not give, a storage that is busy, stored data that cannot be read,
 * a screen that stops. Each test reads the line that the app wrote for its fault.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class AppFaultsTest {
    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    /** When this test was made, which is before its screen opened. */
    private val created = SystemClock.uptimeMillis()

    @get:Rule val screen = createAndroidComposeRule<MainActivity>()
    private val app get() = screen.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(screen.activity)[MainViewModel::class.java]
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private var since = 0L

    /**
     * An address that no app of the phone answers, as a file or a folder that was removed or that
     * belongs to an app that is gone.
     */
    private val nowhere = Uri.parse("content://io.github.yyan115.opentune.nowhere/item")
    private val ungrantedFolder = Uri.parse(
        "content://com.android.externalstorage.documents/tree/primary%3AOpenTuneNoGrant"
    )

    @Before fun prepare() {
        screen.runOnIdle {
            model.settings { it.copy(offline = false, welcomeDone = true, setupPending = false) }
        }
        since = System.currentTimeMillis()
    }

    @After fun clean() {
        screen.runOnIdle { model.settings { it.copy(offline = false) } }
    }

    private fun line(fault: Fault) = detailOf(fault, app.faultLine(fault, since))

    private fun asset(name: String): File = File(app.filesDir, "fault-$name").also { file ->
        instrumentation.context.assets.open(name).use { input ->
            file.outputStream().use(input::copyTo)
        }
    }

    @Test fun aScrobbleServerThatDoesNotAnswerIsWritten() {
        val answer = runBlocking { model.checkScrobbling("http://127.0.0.1:9", "token") }
        assertTrue("The listener is told", answer.isNotBlank())
        val line = line(Fault.SCROBBLE_FAILED)
        assertTrue(line, line.startsWith("login check: ") && line.contains("ConnectException"))
    }

    // Fixes: Crash on Check in the scrobbling settings
    @Test fun aScrobbleServerThatAnswersWithoutJsonIsWrittenAndTold() {
        val server = promptServer()
        server.enqueue(MockResponse().setBody("<html>Welcome to nginx</html>"))
        server.start()
        try {
            val answer = runBlocking {
                model.checkScrobbling(server.url("/").toString(), "token")
            }
            assertEquals(app.getString(R.string.error_scrobble_check_failed, 200), answer)
            val line = line(Fault.SCROBBLE_FAILED)
            assertTrue(line, line.startsWith("login check: ") && line.contains("JSONException"))
        } finally {
            server.shutdown()
        }
    }

    @Test fun anUpdateCheckWithoutAnAnswerIsWritten() {
        screen.runOnIdle { model.settings { it.copy(offline = true) } }
        assertNull(runBlocking { app.updates.newer("0.0.1") })
        // The app looks for an update on its own when it starts, and offline mode breaks that off
        // with another reason. The line of this check names the mode.
        val line = detailOf(
            Fault.UPDATE_CHECK_FAILED,
            app.faultLine(Fault.UPDATE_CHECK_FAILED, since) { it.contains("Offline mode") }
        )
        assertTrue(line, line.startsWith("no answer: "))
    }

    @Test fun aStoredSignInThatCannotBeReadIsWrittenAndRemoved() {
        val preferences = app.getSharedPreferences(
            "private_session",
            android.content.Context.MODE_PRIVATE
        )
        preferences.edit().putString("pending_pkce", "not encrypted at all").commit()
        try {
            assertNull(SecureSessionStore(app).pendingPkce())
            val line = line(Fault.SESSION_UNREADABLE)
            assertTrue(line, line.startsWith("pending_pkce, removed: "))
            assertTrue(
                "A value that can never be read is removed",
                preferences.getString("pending_pkce", null) == null
            )
        } finally {
            preferences.edit().remove("pending_pkce").commit()
        }
    }

    @Test fun aRestoreOfAFileThatIsNoBackupIsWritten() {
        val file = File(app.cacheDir, "fault-backup.json").apply { writeText("{}") }
        screen.runOnIdle { model.importBackup(Uri.fromFile(file)) }
        val line = line(Fault.RESTORE_FAILED)
        assertTrue(line, line.contains("BackupException"))
    }

    private val documents get() = "${app.packageName}.testdocuments"
    private val storage get() = File(app.filesDir, "documents-test")

    /** An empty document in the test storage, as the picker makes one for a backup. */
    private fun newBackupDocument(): Uri {
        storage.mkdirs()
        storage.listFiles().orEmpty().filter { it.name.startsWith("backup-") }.forEach(File::delete)
        return DocumentsContract.createDocument(
            app.contentResolver,
            DocumentsContract.buildDocumentUri(documents, "root"),
            "application/json",
            "backup-failure.json"
        )!!
    }

    private fun save(document: Uri, write: (OutputStream) -> Unit) = runBlocking {
        screen.runOnIdle { model.notify("") }
        model.exportBackup(document, write).join()
    }

    // Fixes: Backup holding only the newest 5,000 plays
    @Test fun aBackupThatFailsInTheMiddleLeavesNoFileAndIsReported() {
        val document = newBackupDocument()
        try {
            save(document) {
                it.write("""{"format":"opentune-backup","version":1,""".toByteArray())
                throw IOException("The storage failed after the first bytes")
            }
            assertFalse("The cut file is removed", File(storage, "backup-failure.json").exists())
            assertEquals(app.getString(R.string.notify_backup_failed), model.state.value.message)
            val line = line(Fault.BACKUP_FAILED)
            assertTrue(line, line.contains("after the first bytes"))
        } finally {
            storage.listFiles().orEmpty().filter { it.name.startsWith("backup-") }
                .forEach(File::delete)
        }
    }

    // Fixes: Backup holding only the newest 5,000 plays
    @Test fun aCutBackupThatTheStorageWillNotRemoveIsReportedToo() {
        val document = newBackupDocument()
        try {
            save(document) {
                it.write("""{"format":"opentune-backup",""".toByteArray())
                // The storage goes away in the middle of the write, as a memory card does.
                File(storage, ".offline").createNewFile()
                throw IOException("The storage went away")
            }
            assertEquals(app.getString(R.string.notify_backup_failed), model.state.value.message)
            val line = app.faultLine(Fault.BACKUP_FAILED, since) { it.contains("not removed") }
            assertTrue(line, line.contains("FileNotFoundException"))
        } finally {
            File(storage, ".offline").delete()
            storage.listFiles().orEmpty().filter { it.name.startsWith("backup-") }
                .forEach(File::delete)
        }
    }

    @Test fun aBackupThatFailsBeforeItsFirstByteLeavesTheEarlierOne() {
        val document = newBackupDocument()
        try {
            save(document) { it.write("{}".toByteArray()) }
            save(document) { throw IOException("The library could not be read") }
            assertEquals(app.getString(R.string.notify_backup_failed), model.state.value.message)
            assertEquals("{}", File(storage, "backup-failure.json").readText())
        } finally {
            storage.listFiles().orEmpty().filter { it.name.startsWith("backup-") }
                .forEach(File::delete)
        }
    }

    @Test fun aBackupThatIsWrittenWholeStays() {
        val document = newBackupDocument()
        try {
            save(document) { it.write("{}".toByteArray()) }
            assertEquals(app.getString(R.string.notify_backup_saved), model.state.value.message)
            assertEquals("{}", File(storage, "backup-failure.json").readText())
        } finally {
            storage.listFiles().orEmpty().filter { it.name.startsWith("backup-") }
                .forEach(File::delete)
        }
    }

    // Fixes: Crash when restoring from a very large file
    @Test fun aRestoreOfAFileTooLargeForABackupIsRefusedBeforeItIsRead() {
        // The file has no content, so it takes no space, and reading it whole would take more
        // memory than the app has.
        val file = File(app.cacheDir, "fault-large.bin")
        RandomAccessFile(file, "rw").use { it.setLength(BackupFile.MAX_BYTES + 1) }
        try {
            screen.runOnIdle { model.importBackup(Uri.fromFile(file)) }
            val line = line(Fault.RESTORE_FAILED)
            assertTrue(line, line.contains("BackupException"))
            // The listener is told after the fault is written, so the test waits for the text.
            screen.waitUntilWhileThePhoneRuns { model.state.value.message != null }
            assertEquals(app.getString(R.string.error_backup_invalid), model.state.value.message)
        } finally {
            file.delete()
        }
    }

    @Test fun aBackupThatCannotBeWrittenIsWritten() {
        screen.runOnIdle { model.exportBackup(nowhere) }
        val line = line(Fault.BACKUP_FAILED)
        assertTrue(line, line.contains("FileNotFoundException"))
    }

    @Test fun aFileThatAndroidDoesNotGiveIsWritten() {
        screen.runOnIdle { model.import(listOf(nowhere)) }
        val line = line(Fault.IMPORT_FAILED)
        assertTrue(
            line,
            line.startsWith("file added by hand: ") && line.contains("SecurityException")
        )
    }

    @Test fun aMusicFolderThatAndroidDoesNotGiveIsWritten() {
        screen.runOnIdle { model.addDeviceFolder(ungrantedFolder) }
        val line = line(Fault.FOLDER_SCAN_FAILED)
        assertTrue(
            line,
            line.startsWith("folder not added: ") && line.contains("SecurityException")
        )
    }

    @Test fun aDownloadFolderThatAndroidDoesNotGiveIsWritten() {
        screen.runOnIdle { model.setDownloadFolder(ungrantedFolder) }
        val line = line(Fault.DOWNLOAD_FOLDER_UNUSABLE)
        assertTrue(
            line,
            line.startsWith("folder not taken: ") && line.contains("SecurityException")
        )
    }

    @Test fun aCoverPictureThatCannotBeReadIsWrittenAndTheSongStays() {
        val file = asset("usb-dac-16-44.flac")
        val track =
            runBlocking {
                app.importer.import(Uri.fromFile(file), cover = FolderCover(nowhere), direct = true)
            }
        try {
            assertTrue(
                "The song is in the library without a cover",
                app.library.get(track.id) != null && track.artwork == null
            )
            val line = line(Fault.COVER_READ_FAILED)
            assertTrue(
                line,
                line.startsWith("cover file of a folder: ") &&
                    line.contains("FileNotFoundException")
            )
        } finally {
            app.library.removeLocal(track.id)
        }
    }

    @Test fun aPageThatNoAppOpensIsWritten() {
        app.openOrLog(
            Intent(
                "io.github.yyan115.opentune.NO_SUCH_PAGE"
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            "test page"
        )
        val line = line(Fault.ACTIVITY_NOT_FOUND)
        assertTrue(
            line,
            line.startsWith("test page: ") && line.contains("ActivityNotFoundException")
        )
    }

    @Test fun aDebugLogThatCannotBeSavedIsWritten() {
        saveLog(app, nowhere, "a line")
        val line = line(Fault.LOG_EXPORT_FAILED)
        assertTrue(
            line,
            line.startsWith("file not saved: ") && line.contains("FileNotFoundException")
        )
    }

    @Test fun aLibraryThatAnotherConnectionHoldsIsWrittenWhenASaveFails() {
        val other = SQLiteDatabase.openDatabase(
            app.getDatabasePath("library.db").path,
            null,
            SQLiteDatabase.OPEN_READWRITE
        )
        try {
            // The other connection holds the database for writing, as a second process or a stuck
            // write would. A save waits for it and then fails.
            other.beginTransaction()
            other.execSQL("CREATE TABLE IF NOT EXISTS fault_probe (x INTEGER)")
            screen.runOnIdle { model.favorite(Track("880001", "Locked Song", "Locked Artist")) }
            val line = line(Fault.LIBRARY_WRITE_FAILED)
            assertTrue(
                line,
                line.startsWith("favorite: ") && line.contains("SQLiteDatabaseLockedException")
            )
        } finally {
            other.endTransaction()
            other.close()
        }
        app.library.clearFavorites(listOf("880001"))
    }

    @Test fun aSongOfTheLibraryThatCannotBeReadIsWrittenWhenTheLibraryIsUpgraded() {
        val name = "fault-upgrade.db"
        app.deleteDatabase(name)
        SQLiteDatabase.openOrCreateDatabase(app.getDatabasePath(name), null).use { db ->
            db.execSQL(
                "CREATE TABLE tracks (id TEXT PRIMARY KEY, payload TEXT NOT NULL, favorite INTEGER NOT NULL DEFAULT 0, played INTEGER NOT NULL DEFAULT 0)"
            )
            db.execSQL("INSERT INTO tracks (id, payload) VALUES ('local:broken', 'no song')")
            db.version = 4
        }
        val store = LibraryStore(app, name)
        try {
            store.readableDatabase
            val line = line(Fault.LIBRARY_UNREADABLE)
            assertTrue(
                line,
                line.startsWith("file song in an upgrade: ") && line.contains("JSONException")
            )
        } finally {
            store.close()
            app.deleteDatabase(name)
        }
    }

    @Test fun aDownloadThatCannotBeMovedIsWritten() {
        val track =
            Track("770001", "Unmoved Song", "Unmoved Artist", localUri = "opentune-offline:770001")
        app.library.save(track)
        try {
            assertTrue("Nothing moved", runBlocking { DownloadMigration(app).moveAll() } == 0)
            val line = line(Fault.DOWNLOAD_MOVE_FAILED)
            assertTrue(line, line.contains("FileNotFoundException"))
        } finally {
            app.library.removeLocal(track.id)
        }
    }

    @Test fun aDownloadWhoseFilesCannotBeRemovedIsWritten() {
        // A folder with something in it has the name of the record, and Android does not delete it.
        val record = app.sources.offlineFile("770002").apply {
            mkdirs()
            resolve("kept").writeText("")
        }
        val track =
            Track("770002", "Stuck Song", "Stuck Artist", localUri = "opentune-offline:770002")
        app.library.save(track)
        try {
            screen.runOnIdle { model.removeLocal(track) }
            val line = line(Fault.FILE_DELETE_FAILED)
            assertTrue(line, line.contains("The download record could not be removed."))
        } finally {
            record.deleteRecursively()
            app.library.removeLocal(track.id)
        }
    }

    @Test fun aFrozenScreenIsWrittenWithWhereTheAppStoodAndHowLongItStood() {
        // Taken first, because the activity is asked on the main thread.
        val phone = app
        val seen = AtomicBoolean()
        // The main thread is held until the line is there, and for three seconds at least.
        Handler(Looper.getMainLooper()).post {
            val began = SystemClock.uptimeMillis()
            fun held() = SystemClock.uptimeMillis() - began
            while ((!seen.get() && held() < 20_000) || held() < 3_000) Thread.sleep(100)
        }
        val line = try {
            detailOf(Fault.SCREEN_FROZEN, phone.faultLine(Fault.SCREEN_FROZEN, since))
        } finally {
            seen.set(true)
        }
        assertTrue(
            line,
            line.startsWith("main thread blocked for over 2000 ms at ") && line.contains("sleep")
        )
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end && app.debugLog.entries().none {
                it.at >= since && it.text.startsWith("screen responding again after ")
            }
        ) {
            Thread.sleep(100)
        }
        val again = app.debugLog.entries().last {
            it.at >= since && it.text.startsWith("screen responding again after ")
        }.text
        val length = again.removePrefix(
            "screen responding again after "
        ).removeSuffix(" ms").toLong()
        // The watch counts from the last answer of the main thread before the freeze. It began with
        // the screen of this test, and the freeze ended before this line was read.
        assertTrue(again, length in 2_500..SystemClock.uptimeMillis() - created)
    }

    @Test fun aSongOfThePlayerThatCannotBeReadIsWritten() {
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val future = instrumentation.run {
            var built: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
            runOnMainSync { built = MediaController.Builder(app, token).buildAsync() }
            built!!
        }
        val controller = future.get(10, TimeUnit.SECONDS)
        try {
            val broken = MediaItem.Builder().setMediaId("broken-song").setSongRecord(
                "not a song"
            ).setMediaMetadata(MediaMetadata.Builder().setTitle("Broken").build()).build()
            instrumentation.runOnMainSync { controller.setMediaItem(broken) }
            val line = line(Fault.QUEUE_UNREADABLE)
            assertTrue(
                line,
                line.startsWith("song of the player: ") && line.contains("JSONException")
            )
        } finally {
            instrumentation.runOnMainSync {
                controller.clearMediaItems()
                controller.release()
            }
        }
    }
}
