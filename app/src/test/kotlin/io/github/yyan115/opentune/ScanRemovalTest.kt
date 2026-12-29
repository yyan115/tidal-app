package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.LocalFolder
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Thousands of songs leave the library in one change. A change for each song holds the library for
 * as long as all of them take, so that no list loads and the next song waits.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class ScanRemovalTest {
    private val library get() = ApplicationProvider.getApplicationContext<OpenTuneApp>().library

    /** A music folder of [name] with two thousand songs that a scan found. */
    private fun folderOfSongs(name: String): Pair<LocalFolder, List<String>> {
        val folder = library.addFolder("content://test/tree/$name", name)
        val ids = (0 until 2_000).map { "local:$name-$it" }
        library.atomically {
            ids.forEach { library.save(Track(it, it, "Artist", localUri = "file:///$it.flac")) }
        }
        library.recordScan(folder.id, ids.toSet())
        return folder to ids
    }

    private fun changesOf(action: () -> Unit): Long {
        val before = library.changes.value
        action()
        return library.changes.value - before
    }

    // Fixes: Library blocked after a scan that found thousands of songs gone
    @Test fun theSongsThatAScanFindsGoneLeaveInOneChange() {
        val (folder, ids) = folderOfSongs("Music")
        assertEquals(1, changesOf { library.recordScan(folder.id, setOf(ids.first())) })
        assertEquals(listOf(ids.first()), library.localTracks().map { it.id })
    }

    // Fixes the kind (table): Library blocked after a scan that found thousands of songs gone
    @Test fun everyWayInWhichAFolderLosesItsSongsIsOneChange() {
        val ways: Map<String, (LocalFolder) -> Unit> = mapOf(
            "a scan that finds them gone" to { library.recordScan(it.id, emptySet()) },
            "the removal of the folder" to { library.removeFolder(it.id) }
        )
        for ((way, lose) in ways) {
            val (folder, _) = folderOfSongs(way)
            assertEquals(way, 1, changesOf { lose(folder) })
            assertEquals(way, emptyList<String>(), library.localTracks().map { it.id })
        }
    }
}
