package io.github.yyan115.opentune

import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.LocalPlaylist
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.ui.MainViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * What the app does with an action of the library when the database cannot be written, as with a
 * full storage or a database that another process holds. Every action writes the fault to the
 * debug log, the screen stays, and nothing is half done. The database is held by a second
 * connection with an open write, so that each write waits for it and then fails.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class LibraryWriteErrorsTest {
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
    private var since = 0L

    @Before fun prepare() {
        screen.runOnIdle {
            model.settings {
                it.copy(
                    offline = false,
                    welcomeDone = true,
                    downloadSaved = false,
                    downloadPlayed = false
                )
            }
        }
        // The view model loads the library when the screen starts, and the tests start after that.
        screen.waitUntil(30_000) {
            fake.log.any { it.contains("playlistsAndFavoritePlaylists") } &&
                !model.state.value.syncing
        }
        since = System.currentTimeMillis()
    }

    @After fun clean() {
        app.library.clearCache(fake.userId)
    }

    private fun whileTheLibraryIsLocked(action: () -> Unit) {
        val other = SQLiteDatabase.openDatabase(
            app.getDatabasePath("library.db").path,
            null,
            SQLiteDatabase.OPEN_READWRITE
        )
        try {
            other.beginTransaction()
            other.execSQL("CREATE TABLE IF NOT EXISTS fault_probe (x INTEGER)")
            action()
        } finally {
            other.endTransaction()
            other.close()
        }
    }

    /**
     * Waits for the line of [fault] that starts with [detail] and names the lock, and for the
     * message that tells the listener. The screen is still there.
     */
    private fun assertWritten(fault: Fault, detail: String, tells: Boolean = true) {
        val line = app.faultLine(fault, since) { it.startsWith("${fault.text}: $detail: ") }
        assertTrue(line, line.contains("SQLiteDatabaseLockedException"))
        if (tells) {
            screen.waitUntil(10_000) {
                model.state.value.message == app.getString(R.string.error_generic)
            }
            // The next fault then has to bring a message of its own.
            screen.runOnIdle { model.messageShown() }
        }
        assertEquals(Lifecycle.State.RESUMED, screen.activity.lifecycle.currentState)
    }

    private val song = Track("880101", "Locked Song", "Locked Artist", "Album", "5")

    // Fixes: Crash when the library cannot be changed, for example with full storage
    @Test fun clearingTheHistoryWithoutAWritableLibraryIsWrittenAndNotAnnounced() {
        whileTheLibraryIsLocked {
            screen.runOnIdle { model.clearListeningHistory() }
            assertWritten(Fault.LIBRARY_WRITE_FAILED, "history not cleared")
        }
        assertFalse(model.state.value.message == app.getString(R.string.notify_history_cleared))
    }

    // Fixes: Crash when the library cannot be changed, for example with full storage
    @Test fun allowingASongAgainWithoutAWritableLibraryIsWritten() {
        whileTheLibraryIsLocked {
            screen.runOnIdle { model.allowAgain(song) }
            assertWritten(Fault.LIBRARY_WRITE_FAILED, "song not allowed again")
        }
    }

    // Fixes: Crash when the library cannot be changed, for example with full storage
    @Test fun aFolderThatCannotBeRemovedStaysInTheLibrary() {
        val folder = app.library.addFolder(
            "content://io.github.yyan115.opentune.nowhere/tree/a",
            "A"
        )
        try {
            whileTheLibraryIsLocked {
                screen.runOnIdle { model.removeDeviceFolder(folder.id) }
                assertWritten(Fault.LIBRARY_WRITE_FAILED, "folder not removed")
            }
            assertTrue(app.library.folders().any { it.id == folder.id })
        } finally {
            app.library.removeFolder(folder.id)
        }
    }

    // Fixes: Crash when the library cannot be changed, for example with full storage
    @Test fun aDownloadThatCannotBeQueuedIsWrittenAndNotAnnounced() {
        whileTheLibraryIsLocked {
            screen.runOnIdle { model.download(song) }
            assertWritten(Fault.LIBRARY_WRITE_FAILED, "download not queued")
        }
        assertFalse(model.state.value.message == app.getString(R.string.notify_download_queued))
    }

    // Fixes: Crash when the library cannot be changed, for example with full storage
    @Test fun downloadsThatCannotBeQueuedOrCancelledAreWritten() {
        val other = song.copy(id = "880102")
        whileTheLibraryIsLocked {
            screen.runOnIdle { model.downloadAll(listOf(song, other)) }
            assertWritten(Fault.LIBRARY_WRITE_FAILED, "downloads not queued")
            screen.runOnIdle { model.cancelDownload(song) }
            assertWritten(Fault.LIBRARY_WRITE_FAILED, "download not cancelled")
            screen.runOnIdle { model.cancelAllDownloads() }
            assertWritten(Fault.LIBRARY_WRITE_FAILED, "downloads not cancelled")
            screen.runOnIdle { model.clearDownloadHistory() }
            assertWritten(Fault.LIBRARY_WRITE_FAILED, "failed downloads not cleared")
        }
    }

    // Fixes: Crash when the library cannot be changed, for example with full storage
    @Test fun aPlaylistOfTheDeviceThatCannotBeChangedIsWritten() {
        val playlist = app.library.createPlaylist("Locked")
        try {
            whileTheLibraryIsLocked {
                screen.runOnIdle { model.addToPlaylist(playlist, song) }
                assertWritten(Fault.PLAYLIST_SAVE_FAILED, "song not added")
                screen.runOnIdle { model.deletePlaylist(playlist.id) }
                assertWritten(Fault.PLAYLIST_SAVE_FAILED, "not deleted")
            }
            assertTrue(app.library.playlists().any { it.id == playlist.id })
        } finally {
            app.library.deletePlaylist(playlist.id)
        }
    }

    // Fixes: Crash when the library cannot be changed, for example with full storage
    @Test fun signingOutWithoutAWritableLibraryIsWrittenAndTheAccountStaysGone() {
        whileTheLibraryIsLocked {
            screen.runOnIdle { model.signOut() }
            assertWritten(Fault.LIBRARY_WRITE_FAILED, "waiting downloads not removed", false)
            assertWritten(Fault.LIBRARY_WRITE_FAILED, "songs of the account not kept", false)
        }
        assertFalse(model.state.value.signedIn)
    }

    // Fixes: Crash when the library cannot be changed, for example with full storage
    @Test fun theStartOfTheAppWithoutAWritableLibraryIsWrittenAndTheAppStarts() {
        val lost =
            Track("880103", "Lost Song", "Lost Artist", localUri = "file:///nowhere/lost.flac")
        app.library.save(lost)
        val store = ViewModelStore()
        try {
            whileTheLibraryIsLocked {
                screen.runOnIdle {
                    ViewModelProvider(
                        store,
                        ViewModelProvider.AndroidViewModelFactory(app)
                    )[MainViewModel::class.java]
                }
                assertWritten(
                    Fault.LIBRARY_WRITE_FAILED,
                    "downloads without a file not removed",
                    false
                )
            }
        } finally {
            screen.runOnIdle { store.clear() }
        }
    }
}
