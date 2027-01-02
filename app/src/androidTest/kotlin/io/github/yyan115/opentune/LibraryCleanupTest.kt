package io.github.yyan115.opentune

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.PartialDownload
import io.github.yyan115.opentune.data.UnsavedFiles
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/**
 * A test on the device finds the data of the app as the test before it found them. The tests of
 * the downloads failed in a second run on one device. A song that another test had played stayed in
 * the library, and later it stayed there as downloaded, without its file.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class LibraryCleanupTest {
    @get:Rule(order = -1)
    val cleanup = LibraryCleanup()

    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val played = Track("2600001", "Played before", "Cleanup test")
    private val new = Track("2600002", "New", "Cleanup test")

    /** Runs [test] as a test that has the [rule]. */
    private fun asATest(rule: TestRule = LibraryCleanup(), test: () -> Unit) = rule.apply(
        object : Statement() {
            override fun evaluate() = test()
        },
        Description.EMPTY
    ).evaluate()

    private fun rows(table: String): List<String> =
        app.library.readableDatabase.rawQuery("SELECT * FROM $table", null).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    add((0 until rows.columnCount).joinToString { rows.getString(it) ?: "null" })
                }
            }
        }

    @Test fun everyRowAndEverySettingIsPutBackAlsoTheOnesThatWereThereBefore() {
        val library = app.library
        library.save(played)
        library.addToPlaylist(library.createPlaylist("Kept").id, played)
        library.recordPlay(played, 90_000)
        library.cache("9", "favorites", "[]")
        val tables = listOf("tracks", "playlists", "playlist_tracks", "plays", "cloud_cache")
        val before = tables.associateWith(::rows)
        val settings = app.settings.state.value
        assertTrue("$before", before.values.none { it.isEmpty() })
        asATest {
            library.save(played.copy(localUri = "file:///gone.flac"))
            library.save(new)
            library.addToPlaylist(library.createPlaylist("New").id, new)
            library.recordPlay(new, 90_000)
            library.clearHistory()
            library.cache("9", "favorites", "[1]")
            app.settings.update { it.copy(offline = !it.offline, theme = "gold") }
        }
        assertEquals(before, tables.associateWith(::rows))
        assertEquals(settings, app.settings.state.value)
    }

    /** A test that closes the library ends what the database keeps for its connection. */
    @Test fun theRowsArePutBackAfterTheLibraryWasClosed() {
        // The rule of this test loses its copy with the connection too.
        cleanup.holdCopy()
        val library = app.library
        library.save(played)
        library.addToPlaylist(library.createPlaylist("Kept").id, played)
        library.recordPlay(played, 90_000)
        val tables = listOf("tracks", "playlists", "playlist_tracks", "plays")
        val before = tables.associateWith(::rows)
        val rule = LibraryCleanup()
        asATest(rule) {
            rule.holdCopy()
            library.close()
            library.save(new)
            library.addToPlaylist(library.createPlaylist("New").id, new)
            library.clearHistory()
        }
        assertEquals(before, tables.associateWith(::rows))
    }

    /**
     * The work of a screen goes on after the screen has closed, until it asks whether it may. Here
     * it writes when the rule has put the rows back. A rule that waits for the work puts them back
     * after it, so the work goes on without that sign after a second.
     */
    @Test fun whatAClosedScreenStillWritesDoesNotStay() {
        val before = rows("cloud_cache")
        val begun = CountDownLatch(1)
        val putBack = CountDownLatch(1)
        val written = CountDownLatch(1)
        asATest {
            val screen = CoroutineScope(Dispatchers.IO)
            val _ = screen.launch {
                begun.countDown()
                val _ = putBack.await(1, TimeUnit.SECONDS)
                app.library.cache("9", "favorites", "[2]")
                written.countDown()
            }
            assertTrue("The work of the screen begins", begun.await(10, TimeUnit.SECONDS))
            screen.cancel()
        }
        putBack.countDown()
        assertTrue("The closed screen writes", written.await(10, TimeUnit.SECONDS))
        assertEquals(before, rows("cloud_cache"))
    }

    @Test fun aTestWhoseWorkDoesNotEndFailsAndItsRowsArePutBack() {
        val before = rows("cloud_cache")
        val end = CountDownLatch(1)
        val failure = assertThrows(IllegalStateException::class.java) {
            asATest(LibraryCleanup(threadsMs = 500)) {
                val _ = CoroutineScope(Dispatchers.IO).launch { end.await() }
                app.library.cache("9", "favorites", "[3]")
            }
        }
        end.countDown()
        assertEquals(
            "The app still works 500 ms after the test",
            failure.message?.substringBefore(',')
        )
        assertEquals(before, rows("cloud_cache"))
    }

    @Test fun theRowsAndSettingsArePutBackWhenThePlayerCannotBeEmptied() {
        val before = rows("cloud_cache")
        val settings = app.settings.state.value
        val failing = LibraryCleanup(leaveThePlayerEmpty = { error("No answer of the player") })
        val failure = assertThrows(IllegalStateException::class.java) {
            asATest(failing) {
                app.library.cache("9", "favorites", "[4]")
                app.settings.update { it.copy(offline = !it.offline) }
            }
        }
        assertEquals("No answer of the player", failure.message)
        assertEquals(before, rows("cloud_cache"))
        assertEquals(settings, app.settings.state.value)
    }

    /** A service that ends late writes the saved queue after the rule has removed it. */
    @Test fun aTestAfterWhichAQueueIsSavedAgainFailsAndNamesItsSongs() {
        val playback = app.getSharedPreferences("playback", Context.MODE_PRIVATE)
        playback.edit().putString("queue", JsonCodec.encodeTracks(listOf(played))).commit()
        val failure = assertThrows(AssertionError::class.java) {
            asATest(LibraryCleanup(leaveThePlayerEmpty = {})) {
                // The rule waits for the work of the app, so the queue is written before it looks.
                val _ = app.background.launch {
                    while ("queue" in playback.all) delay(10)
                    val saved = playback.edit().putString(
                        "queue",
                        JsonCodec.encodeTracks(listOf(new))
                    )
                    saved.commit()
                }
            }
        }
        playback.edit().remove("queue").commit()
        assertEquals("The test leaves a saved queue: [New]", failure.message)
    }

    @Test fun theNoteOfAFileWithoutASongGoesAndTheOneFromBeforeStays() {
        val unsaved = app.downloads.unsaved
        unsaved.add(UnsavedFiles.Entry(played.id, "content://cleanup/before"))
        val notes = unsaved.entries()
        asATest(EmptyDownloadQueue()) {
            unsaved.add(UnsavedFiles.Entry(new.id, "content://cleanup/new"))
        }
        assertEquals(notes, unsaved.entries())
        unsaved.saved(notes.last())
    }

    @Test fun aTestThatLeavesADownloadFailsAndNamesIt() {
        val failure = assertThrows(AssertionError::class.java) {
            asATest { PartialDownload.keepProgress(app, new.id, 40) }
        }
        PartialDownload.forgetProgress(app, new.id)
        assertEquals(
            "The test leaves on the device: [the progress of the song ${new.id}]",
            failure.message
        )
    }
}
