package io.github.yyan115.opentune

import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.data.LibraryDamage
import io.github.yyan115.opentune.data.LibraryStore
import io.github.yyan115.opentune.data.LibraryWaits
import io.github.yyan115.opentune.data.REPAIR_PAUSE_MS
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Damaged library files with the SQLite of the phone. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DamagedLibraryOnAPhoneTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val screens = ViewModelStore()
    private val name = "damaged-on-a-phone.db"
    private val path get() = app.getDatabasePath(name)

    @After fun remove() {
        instrumentation.runOnMainSync { screens.clear() }
        DamagedLibraries.remove(path)
        // A test that failed leaves the library of the app neither damaged nor with a message that
        // the tests after it would show. A read repairs it, and the message of that counts as told.
        val _ = runCatching { app.library.listeningTotals(0) }
        app.library.damageTold()
        app.library.forgetDamaged()
    }

    private fun filled(): LibraryStore {
        DamagedLibraries.remove(path)
        return LibraryStore(app, name).also(DamagedLibraries::fill)
    }

    // Fixes: Library deleted without a message when its file is damaged
    @Test fun aDamagedPartLeavesTheRestAndIsWrittenToTheLog() {
        val at = System.currentTimeMillis()
        DamagedLibraries.damage(filled(), "plays")
        val again = LibraryStore(app, name)
        val _ = runCatching { again.listeningTotals(0) }
        assertEquals(listOf("Damaged library"), again.playlists().map { it.title })
        assertEquals(DamagedLibraries.SONGS, DamagedLibraries.rows(again, "tracks"))
        assertTrue(again.damaged)
        again.close()
        assertEquals(0, DamagedLibraries.kept(path).size)
        val _ = app.faultLine(Fault.LIBRARY_DAMAGED, at)
    }

    private fun until(what: String, done: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + LIMIT
        while (!done()) {
            assertTrue(what, SystemClock.elapsedRealtime() < end)
            Thread.sleep(50)
        }
    }

    // Fixes: Library deleted without a message when its file is damaged
    @Test fun aFileThatCannotBeOpenedIsKept() {
        val file = DamagedLibraries.damageHead(filled())
        val length = file.length()
        val again = LibraryStore(app, name)
        assertEquals(0, again.playlists().size)
        again.close()
        assertEquals(length, DamagedLibraries.kept(path).single().length())
    }

    /** A newer library is left in its place, and an update of the app reads it again. */
    @Test fun aLibraryOfANewerVersionStaysAsItIs() {
        val first = filled()
        first.writableDatabase.version = 99
        first.close()
        val again = LibraryStore(app, name)
        val read = runCatching { again.playlists() }
        again.close()
        assertTrue("A newer library was read", read.isFailure)
        assertEquals(0, DamagedLibraries.kept(path).size)
        SQLiteDatabase.openDatabase(path.path, null, SQLiteDatabase.OPEN_READONLY).use {
            assertEquals(99, it.version)
        }
    }

    private fun ids(store: LibraryStore) = store.songs(
        (1..DamagedLibraries.SONGS).map { DamagedLibraries.song(it).id }
    ).map { it.id }.toSet()

    private fun read(store: LibraryStore) {
        val _ = runCatching { DamagedLibraries.rows(store, "tracks") }
    }

    // Fixes: Library deleted without a message when its file is damaged
    @Test fun aFileThatWasCutShortGivesBackWhatIsInIt() {
        DamagedLibraries.cut(filled()) { it - it / 4 }
        val again = LibraryStore(app, name)
        read(again)
        val kept = DamagedLibraries.rows(again, "tracks")
        again.close()
        assertTrue("Kept $kept", kept > DamagedLibraries.SONGS / 4)
    }

    // Fixes: Library deleted without a message when its file is damaged
    @Test fun theRowsBetweenTwoDamagedPagesComeBack() {
        DamagedLibraries.damagePagesOf(filled(), listOf(200, 1800))
        val again = LibraryStore(app, name)
        read(again)
        val kept = ids(again)
        again.close()
        assertTrue(DamagedLibraries.song(1000).id in kept)
        assertTrue("Kept ${kept.size}", kept.size > DamagedLibraries.SONGS - 2 * MOST_ON_A_PAGE)
    }

    // Fixes: Library deleted without a message when its file is damaged
    @Test fun aFullStorageAndAnErrorThatPassesCostNothing() {
        filled().close()
        DamagedLibraries.waits(path)
        val storage = FailingStorage()
        val store = LibraryStore(app, name, LibraryDamage(path, storage) { _, _ -> })
        fun waits() = assertTrue(
            runCatching {
                store.playlists()
            }.exceptionOrNull() is LibraryWaits
        )
        storage.pages = PAGES
        waits()
        storage.pages = 0
        storage.time += REPAIR_PAUSE_MS
        storage.refuses = { "FROM plays " in it }
        waits()
        storage.refuses = { false }
        storage.time += REPAIR_PAUSE_MS
        assertEquals(listOf("Damaged library"), store.playlists().map { it.title })
        assertEquals(DamagedLibraries.SONGS, ids(store).size)
        store.close()
        assertEquals(emptyList<File>(), DamagedLibraries.beside(path))
    }

    /** Android ends the process of an app without a word to it, also in the middle of a repair. */
    // Fixes: Library deleted without a message when its file is damaged
    @Test fun theEndOfTheProcessInARepairCostsNothing() {
        val whole = filled()
        val rows = DamagedLibraries.counts(whole)
        whole.close()
        DamagedLibraries.waits(path)
        val storage = FailingStorage()
        LibraryStore(app, name, LibraryDamage(path, storage) { _, _ -> }).use {
            assertEquals(rows, DamagedLibraries.counts(it))
        }
        val steps = storage.steps
        // Twice in the middle of the copy, and before each of the last steps of the files.
        for (step in listOf(steps / 3, 2 * steps / 3) + (steps - LAST until steps)) {
            filled().close()
            DamagedLibraries.waits(path)
            RepairProcess.endAt(step, path)
            assertTrue("Repaired before step $step", File(path.path + ".waits").exists())
            val again = LibraryStore(app, name)
            assertEquals(
                "After the end at step $step of $steps",
                rows,
                DamagedLibraries.counts(again)
            )
            again.close()
            assertEquals(emptyList<File>(), DamagedLibraries.beside(path))
        }
    }

    // Fixes: Library deleted without a message when its file is damaged
    @Test fun theListenerIsToldAndKeepsThePlaylists() {
        // The damaged file is replaced, and with it goes what the rule keeps in the database.
        cleanup.holdCopy()
        val list = app.library.createPlaylist("Damaged library")
        val song = DamagedLibraries.song(1)
        app.library.addToPlaylist(list.id, song)
        app.library.atomically {
            repeat(PLAYS) { app.library.recordPlay(song, 5, 1000L + it) }
        }
        DamagedLibraries.damage(app.library, "plays")
        lateinit var model: MainViewModel
        instrumentation.runOnMainSync {
            val factory = ViewModelProvider.AndroidViewModelFactory(app)
            model = ViewModelProvider(screens, factory)[MainViewModel::class.java]
        }
        // The page of the statistics reads the plays of all time.
        val _ = runCatching { runBlocking { model.listeningStats(0) } }
        val told = app.getString(R.string.notify_library_damaged)
        until("No message about the library") { model.state.value.message == told }
        until("The playlist is gone") {
            model.state.value.localPlaylists.any { it.title == "Damaged library" }
        }
        // No screen has shown the message, so the app still has to tell the listener.
        assertTrue("Noted as told before the message was shown", app.library.damaged)
        // The screen tells the model about each message that it showed to its end.
        until("Not noted as told") {
            instrumentation.runOnMainSync { model.messageShown() }
            !app.library.damaged
        }
    }

    private companion object {
        const val LIMIT = 10_000L
        const val PLAYS = 500
        const val MOST_ON_A_PAGE = 60
        const val PAGES = 30

        /** The ends of the old file and of its journals, the place of the new one and the mark. */
        const val LAST = 5
    }
}
