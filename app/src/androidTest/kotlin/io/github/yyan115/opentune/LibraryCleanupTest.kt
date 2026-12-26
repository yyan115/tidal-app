package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.PartialDownload
import io.github.yyan115.opentune.data.UnsavedFiles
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
