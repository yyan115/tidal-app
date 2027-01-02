package io.github.yyan115.opentune

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.LibraryStore
import io.github.yyan115.opentune.ui.MainViewModel
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** The names of the tables of [library], also of those that [hideLibrary] renamed. */
internal fun tablesOf(library: LibraryStore): List<String> = library.writableDatabase.rawQuery(
    "SELECT name FROM sqlite_master WHERE type='table' " +
        "AND name NOT LIKE 'sqlite_%' AND name<>'android_metadata'",
    null
).use { rows ->
    buildList { while (rows.moveToNext()) add(rows.getString(0).removePrefix("hidden_")) }
}

/**
 * Gives [tables] of [library] another name, so that nothing can be read from them or written to
 * them, or gives the names back.
 */
internal fun hideLibrary(
    library: LibraryStore,
    hidden: Boolean,
    tables: List<String> = tablesOf(library)
) {
    for (table in tables) {
        val (from, to) = if (hidden) table to "hidden_$table" else "hidden_$table" to table
        library.writableDatabase.execSQL("ALTER TABLE $from RENAME TO $to")
    }
}

/** The actions that the screens bind the player service with. */
internal val PLAYER_SERVICES =
    listOf(MediaLibraryService.SERVICE_INTERFACE, MediaSessionService.SERVICE_INTERFACE)

/** A fault of the storage can keep the library from being read, and the app still has to open. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class UnreadableLibraryTest {
    private var app: OpenTuneApp = ApplicationProvider.getApplicationContext()
    private val base: Context = app.baseContext
    private val tidal = TwoListeners()
    private val screens = ViewModelStore()

    /** What no part of the app caught. On a phone each of these closes the app. */
    private val uncaught = CopyOnWriteArrayList<Throwable>()
    private val handler = Thread.getDefaultUncaughtExceptionHandler()

    @Before fun signIn() {
        Thread.setDefaultUncaughtExceptionHandler { _, error -> uncaught += error }
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        // The playback service does not run here, and the screens take that as a player that is
        // not there.
        PLAYER_SERVICES.forEach { shadowOf(app as Application).declareActionUnbindable(it) }
        app.replaceTidal(tidal.client)
        onTheSide("the sign-in") { tidal.signIn("1") }
        app.library.cache("1", "albums", "[]")
    }

    @After fun close() {
        screens.clear()
        app.replaceTidal(null)
        Thread.setDefaultUncaughtExceptionHandler(handler)
    }

    // Fixes: App closing at the start when the library cannot be read
    // Fixes the kind (table): App closing at the start when the library cannot be read
    @Test fun theAppOpensWhileAnyPartOfTheLibraryCannotBeRead() {
        val all = tablesOf(app.library)
        for (tables in all.map(::listOf) + listOf(all)) {
            hideLibrary(app.library, true, tables)
            screens.clear()
            app = startedAgain(app, base) { it.replaceTidal(tidal.client) }
            val factory = ViewModelProvider.AndroidViewModelFactory(app)
            val model = ViewModelProvider(screens, factory)[MainViewModel::class.java]
            runUntil("the screens without $tables") {
                model.state.value.library.read || uncaught.isNotEmpty()
            }
            // A sign-in wakes the queue of the downloads when it ends.
            app.downloads.goOn()
            // What was begun in the background ends before the look at what nothing caught.
            repeat(2) {
                assertTrue("The background", AppThreads.awaitFree(LIMIT_SECONDS * 1_000L))
                shadowOf(Looper.getMainLooper()).idle()
            }
            assertEquals("Without $tables", emptyList<Throwable>(), uncaught.toList())
            assertEquals("Signed in without $tables", true, model.state.value.signedIn)
            hideLibrary(app.library, false, tables)
        }
    }

    private fun opened(): MainViewModel {
        val factory = ViewModelProvider.AndroidViewModelFactory(app)
        val model = ViewModelProvider(screens, factory)[MainViewModel::class.java]
        runUntil("the screens") { model.state.value.library.read }
        return model
    }

    /** Ends what was begun in the background before the look at what nothing caught. */
    private fun settle() = repeat(2) {
        assertTrue("The background", AppThreads.awaitFree(LIMIT_SECONDS * 1_000L))
        shadowOf(Looper.getMainLooper()).idle()
    }

    // Fixes: App closing at a scan or a download when the library is unreadable
    // Fixes the kind (table): App closing at a scan or a download when the library is unreadable
    @Test fun whatTheListenerAsksForNeverClosesTheApp() {
        val model = opened()
        val asked = listOf<Pair<String, () -> Unit>>(
            "a new scan" to { val _ = model.rescanDeviceFolder("folder") },
            "a download" to { val _ = model.download(Track("7", "Song", "Artist")) },
            "the statistics" to {
                onTheSide("statistics") { val _ = model.listeningStats(30) }
            },
            "the songs that rest" to {
                onTheSide("songs that rest") { val _ = model.excludedTracks(60) }
            },
            "the queue of the downloads" to {
                onTheSide("queue") { val _ = model.downloadRows(0, 10) }
            }
        )
        val all = tablesOf(app.library)
        for (tables in all.map(::listOf) + listOf(all)) {
            for ((what, ask) in asked) {
                hideLibrary(app.library, true, tables)
                repeat(2) {
                    ask()
                    settle()
                }
                assertEquals("$what without $tables", emptyList<Throwable>(), uncaught.toList())
                hideLibrary(app.library, false, tables)
            }
        }
    }

    // Fixes: App closing at a scan or a download when the library is unreadable
    @Test fun whatFailedOnceWorksWhenItIsAskedAgain() {
        val model = opened()
        awaitTheMissingPlayer(model)
        app.library.recordPlay(Track("7", "Song", "Artist"), 60_000)
        fun plays() = onTheSide("statistics") { model.listeningStats(30).plays }
        hideLibrary(app.library, true, listOf("plays"))
        assertEquals(0, plays())
        assertEquals(app.getString(R.string.error_generic), model.state.value.message)
        hideLibrary(app.library, false, listOf("plays"))
        assertEquals(1, plays())
    }
}
