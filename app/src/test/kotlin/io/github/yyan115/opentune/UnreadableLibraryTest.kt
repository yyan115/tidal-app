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
}
