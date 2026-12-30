package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A music folder that the listener removes while its scan reads it. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class RemovedDuringAScanTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val storage = FakeStorage.install(app)

    /**
     * Scans a folder of the songs [names], holds the reading of the one that is opened as number
     * [held], removes the folder there and lets the scan go on to its end.
     */
    private fun removeWhileReading(names: List<String>, held: Int, what: String) {
        names.forEachIndexed { number, name ->
            val _ = storage.put(name, SongFiles.wav(16, 48_000, 4_800 + 480 * number) { it })
        }
        val folder = app.library.addFolder("${storage.tree}", "Music")
        val reached = CountDownLatch(1)
        val removed = CountDownLatch(1)
        var opens = 0
        storage.beforeOpen = {
            if (++opens == held) {
                reached.countDown()
                assertTrue(removed.await(30, TimeUnit.SECONDS))
            }
        }
        app.folders.rescan(folder)
        assertTrue("$what: the scan reads", reached.await(30, TimeUnit.SECONDS))
        app.folders.remove(folder.id)
        removed.countDown()
        assertTrue("$what: the scan ends", AppThreads.awaitFree(30_000))
        storage.beforeOpen = {}
        val left = app.library.localTracks().map { it.title }
        assertEquals("$what: songs of the removed folder", emptyList<String>(), left)
        assertEquals(what, emptyList<Any>(), app.library.folders())
    }

    // Fixes: Songs left in the library after a folder was removed during its first scan
    @Test fun aFolderRemovedDuringItsFirstScanLeavesNoSong() {
        removeWhileReading(listOf("One.wav", "Two.wav", "Three.wav"), held = 2, "the second file")
    }

    // Fixes the kind (table): Songs left in the library after a folder was removed during its first scan
    @Test fun aRemovalAtEveryMomentOfAScanLeavesNoSong() {
        val names = listOf("One.wav", "Two.wav", "Three.wav")
        // A reading of a file opens it, so the removal comes at each of the openings of one scan.
        var opens = 0
        names.forEachIndexed { number, name ->
            val _ = storage.put(name, SongFiles.wav(16, 48_000, 4_800 + 480 * number) { it })
        }
        val folder = app.library.addFolder("${storage.tree}", "Music")
        storage.beforeOpen = { opens++ }
        app.folders.rescan(folder)
        assertTrue("The scan ends", AppThreads.awaitFree(30_000))
        app.folders.remove(folder.id)
        assertTrue("A scan opens its files", opens >= names.size)
        for (held in 1..opens) removeWhileReading(names, held, "opening $held of $opens")
    }
}
