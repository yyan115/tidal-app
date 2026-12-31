package io.github.yyan115.opentune

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.SavedQueue
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.QueueSaver
import io.github.yyan115.opentune.playback.SavedQueueFiles
import io.github.yyan115.opentune.playback.unresolvedItem
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The place in the saved queue. It moves all the time while a song plays, so it is written without
 * the songs, and it is read back only for the queue that it belongs to.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class SavedPlaceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val files = SavedQueueFiles(context)
    private val player = ExoPlayer.Builder(context).build()

    @After fun stop() {
        player.release()
        files.songs.edit().clear().commit()
        files.place.edit().clear().commit()
    }

    private fun songs(count: Int, name: String = "Song") =
        List(count) { Track("$name-$it", "$name $it", "Artist", "Album") }

    private fun put(songs: List<Track>) = player.setMediaItems(songs.map { unresolvedItem(it) })

    private fun saver(files: SavedQueueFiles = this.files) =
        QueueSaver(player, CoroutineScope(Dispatchers.Unconfined), files, Dispatchers.Unconfined)

    /** The files on a device that takes long for a write that is waited for. */
    private class SlowStorage(context: Context) : ContextWrapper(context) {
        val writing = CountDownLatch(1)
        val written = CountDownLatch(1)

        /** Set when the write was waited for longer than the test lets it take. */
        @Volatile var waitedFor = false

        @Volatile var slow = false

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val real = super.getSharedPreferences(name, mode)
            return object : SharedPreferences by real {
                override fun edit(): SharedPreferences.Editor = editor(real.edit()) {
                    if (slow) {
                        slow = false
                        writing.countDown()
                        waitedFor = !written.await(2, TimeUnit.SECONDS)
                    }
                    true
                }
            }
        }
    }

    // Fixes: Screen freezing for a moment when a long queue is emptied while it is saved
    @Test fun emptyingTheQueueDoesNotWaitForAWriteOfItsSongs() {
        val storage = SlowStorage(context)
        val saver = QueueSaver(
            player,
            CoroutineScope(Dispatchers.Unconfined),
            SavedQueueFiles(storage),
            Dispatchers.IO
        )
        put(songs(4))
        storage.slow = true
        val first = checkNotNull(saver.save())
        assertTrue(storage.writing.await(10, TimeUnit.SECONDS))
        // The listener empties the queue while its songs are on their way to the device.
        player.clearMediaItems()
        val second = saver.save()
        storage.written.countDown()
        runBlocking {
            first.join()
            second?.join()
        }
        assertFalse("The main thread waited for the device", storage.waitedFor)
        assertNull("The emptied queue is the one that stays", read())
    }

    // Fixes the kind (table): Screen freezing for a moment when a long queue is emptied while it is saved
    @Test fun noSaveOfTheMainThreadWaitsForAnEarlierWrite() {
        val changes = listOf<Pair<String, () -> Unit>>(
            "an emptied queue" to { player.clearMediaItems() },
            "another queue" to { put(songs(2, "New")) },
            "another place" to { player.seekTo(3, 5_000) }
        )
        for ((what, change) in changes) {
            val storage = SlowStorage(context)
            val saver = QueueSaver(
                player,
                CoroutineScope(Dispatchers.Unconfined),
                SavedQueueFiles(storage),
                Dispatchers.IO
            )
            put(songs(4))
            storage.slow = true
            val first = checkNotNull(saver.save())
            assertTrue(what, storage.writing.await(10, TimeUnit.SECONDS))
            change()
            val second = saver.save()
            storage.written.countDown()
            runBlocking {
                first.join()
                second?.join()
            }
            assertFalse("$what: the main thread waited for the device", storage.waitedFor)
            val left = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId }
            assertEquals(what, left, read()?.tracks.orEmpty().map(Track::id))
        }
    }

    // Fixes: Saved queue lost after a sign-out in the moment in which the app was opened
    // Fixes the kind (table): Saved queue lost after a sign-out in the moment in which the app was opened
    @Test fun aQueueWhoseSongsLeftTheFileIsWrittenWholeAgain() {
        val takenOut = listOf<Pair<String, () -> Unit>>(
            "the songs forgotten with the account" to { files.forgetSource(songsToo = true) },
            "every song taken out" to { files.keepOnly(app.debugLog) { false } },
            "some songs taken out" to {
                files.keepOnly(app.debugLog) { it.id == "Song-1" }
            }
        )
        for ((what, take) in takenOut) {
            val saver = saver()
            put(songs(4))
            saver.save()
            // Another part of the app changes the file behind the back of the saver, which finds
            // the same queue in the player as before.
            take()
            player.seekTo(2, 3_000)
            saver.save()
            val saved = checkNotNull(read()) { "$what: no queue is saved" }
            assertEquals(what, songs(4).map(Track::title), saved.tracks.map(Track::title))
            assertEquals(what, 2 to 3_000L, saved.index to saved.positionMs)
            player.clearMediaItems()
            saver.save()
        }
    }

    /** Writes the songs and the place as the version 0.8.5 does, which knows one file. */
    private fun writtenByAnOlderVersion(queue: List<Track>, index: Int, positionMs: Long) {
        val written = files.songs.edit()
            .putString("queue", JsonCodec.encodeTracks(queue))
            .putString("manual", "0".repeat(queue.size))
            .putInt("index", index).putLong("position", positionMs)
            .putBoolean("shuffle", false).putInt("repeat", Player.REPEAT_MODE_OFF)
            .commit()
        assertTrue(written)
    }

    @Test fun aQueueThatAnOlderVersionWroteLaterKeepsItsPlaceAndItsName() {
        val saver = saver()
        files.source = "First list"
        put(songs(4))
        saver.save()
        player.seekTo(3, 5_000)
        saver.save()
        // Back to the older version, which starts another list and plays into it.
        files.songs.edit().putString("source", "Older list").commit()
        writtenByAnOlderVersion(songs(5, "Older"), 1, 9_000)
        assertSaved(songs(5, "Older"), 1, 9_000)
        assertEquals("Older list", files.source)
        // Forward again, the next list has its name, though the older one is still in the file.
        files.source = "Newest list"
        assertEquals("Newest list", files.source)
        // The older version plays on in the same list and writes nothing but the place.
        writtenByAnOlderVersion(songs(5, "Older"), 2, 100)
        assertSaved(songs(5, "Older"), 2, 100)
    }

    private fun read() = SavedQueue.read(files.values(), JsonCodec::decodeTracks)

    /** What the saved queue holds: the titles of its songs, the place and the position in ms. */
    private fun assertSaved(songs: List<Track>, index: Int, positionMs: Long) {
        val saved = checkNotNull(read())
        assertEquals(songs.map(Track::title), saved.tracks.map(Track::title))
        assertEquals(index, saved.index)
        assertEquals(positionMs, saved.positionMs)
    }

    @Test fun aMoveInTheQueueLeavesTheFileOfTheSongs() {
        val saver = saver()
        put(songs(4))
        saver.save()
        val written = files.songs.all
        player.seekTo(2, 5_000)
        saver.save()
        assertEquals(written, files.songs.all)
        assertSaved(songs(4), 2, 5_000)
        player.seekTo(3, 0)
        saver.saveNow()
        assertEquals(written, files.songs.all)
        assertSaved(songs(4), 3, 0)
    }

    @Test fun everyOtherChangeWritesTheQueueWithItsPlace() {
        val saver = saver()
        put(songs(4))
        player.seekTo(2, 5_000)
        saver.save()
        for (change in listOf<() -> Unit>(
            { player.moveMediaItem(0, 3) },
            { player.removeMediaItem(0) },
            { player.addMediaItem(unresolvedItem(songs(1, "Added").single(), manual = true)) },
            { player.shuffleModeEnabled = true },
            { player.repeatMode = Player.REPEAT_MODE_ALL },
            { put(songs(3, "New")) }
        )) {
            player.seekTo(player.currentMediaItemIndex, player.currentPosition + 1_000)
            saver.save()
            change()
            saver.save()
            val saved = checkNotNull(read())
            assertEquals(player.mediaItemCount, saved.tracks.size)
            assertEquals(player.getMediaItemAt(0).mediaId, saved.tracks[0].id)
            assertEquals(player.currentMediaItemIndex, saved.index)
            assertEquals(player.currentPosition, saved.positionMs)
            assertEquals(player.shuffleModeEnabled, saved.shuffle)
            assertEquals(player.repeatMode, saved.repeat)
        }
    }

    @Test fun aPlaceOfAnotherQueueIsNotTaken() {
        val saver = saver()
        put(songs(4))
        saver.save()
        player.seekTo(3, 5_000)
        saver.save()
        // The app stopped after the songs of a new queue were written, and before its place moved.
        val old = files.place.all
        put(songs(2, "New"))
        saver.save()
        assertEquals(old, files.place.all)
        assertSaved(songs(2, "New"), 0, 0)
    }

    @Test fun aQueueOfAnEarlierVersionKeepsItsPlace() {
        files.songs.edit().putString("queue", JsonCodec.encodeTracks(songs(3)))
            .putInt("index", 1).putLong("position", 7_000).commit()
        assertSaved(songs(3), 1, 7_000)
    }

    @Test fun theSourceIsKeptBesideThePlaceAndReadFromTheFileOfAnEarlierVersion() {
        assertEquals("", files.source)
        files.songs.edit().putString("source", "Old list").commit()
        assertEquals("Old list", files.source)
        val songs = files.songs.all
        files.source = "New list"
        assertEquals("New list", files.source)
        assertEquals(songs, files.songs.all)
        val saver = saver()
        put(songs(3))
        saver.save()
        player.seekTo(1, 2_000)
        saver.save()
        assertEquals("New list", files.source)
    }

    @Test fun songsThatStayAfterASignOutKeepTheirMarks() {
        player.setMediaItems(
            listOf(
                unresolvedItem(songs(1).single()),
                unresolvedItem(songs(1, "Hand").single(), manual = true),
                unresolvedItem(songs(1, "Similar").single(), similar = true)
            )
        )
        saver().save()
        files.keepOnly(app.debugLog) { it.id != "Song-0" }
        val saved = checkNotNull(read())
        assertEquals(listOf(true, false), saved.manual)
        assertEquals(listOf(false, true), saved.similar)
    }

    @Test fun aSignOutForgetsTheNameOfTheListInBothFilesAndTheSongsWhenAsked() {
        files.songs.edit().putString("source", "Old list")
            .putString("queue", JsonCodec.encodeTracks(songs(3)))
            .putInt("index", 1).putLong("position", 7_000).commit()
        files.source = "New list"
        files.forgetSource(songsToo = false)
        assertEquals("", files.source)
        assertEquals(null, files.songs.getString("source", null))
        assertSaved(songs(3), 1, 7_000)
        files.forgetSource(songsToo = true)
        assertEquals(null, files.songs.getString("queue", null))
    }

    // Fixes the kind (rule): Whole play queue written to the storage again every ten seconds during playback
    @Test fun onlyANewQueueAndASignOutWriteIntoTheFileOfTheSongs() {
        // A value beside the songs writes all of them again when it changes.
        val sources = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }
            .associate { it.name to it.readText() }
        assertEquals(
            setOf("QueueSaving.kt"),
            sources.filterValues { "\"playback\"" in it }.keys
        )
        // The second place forgets the account at a sign-out, see SavedQueueFiles.forgetSource.
        val write = Regex("""songs\s*\.edit\(""")
        assertEquals(2, sources.values.sumOf { write.findAll(it).count() })
    }

    @Test fun anEmptyQueueLeavesNoPlace() {
        val saver = saver()
        put(songs(3))
        saver.save()
        player.clearMediaItems()
        repeat(2) { saver.save() }
        assertNull(read())
        assertEquals(emptyMap<String, Any>(), files.place.all)
        put(songs(3))
        player.seekTo(1, 2_000)
        saver.save()
        assertSaved(songs(3), 1, 2_000)
    }

    @Test fun aQueueThatCouldNotBeWrittenIsWrittenAgain() {
        var full = true
        val saver = saver(
            SavedQueueFiles(
                object : ContextWrapper(context) {
                    override fun getSharedPreferences(name: String, mode: Int) =
                        storage(super.getSharedPreferences(name, mode)) { full }
                }
            )
        )
        put(songs(3))
        saver.save()
        assertNull(read())
        full = false
        player.seekTo(1, 2_000)
        saver.save()
        assertSaved(songs(3), 1, 2_000)
    }

    /** The preferences [real] on a storage that takes no write while it is [full]. */
    private fun storage(real: SharedPreferences, full: () -> Boolean): SharedPreferences =
        object : SharedPreferences by real {
            override fun edit(): SharedPreferences.Editor = editor(real.edit(), full)
        }

    private fun editor(real: SharedPreferences.Editor, full: () -> Boolean) =
        Companion.editor(real) { !full() }

    private companion object {
        /** An editor like [real], whose commit writes only when [mayWrite] says so. */
        fun editor(real: SharedPreferences.Editor, mayWrite: () -> Boolean) =
            Proxy.newProxyInstance(
                SavedPlaceTest::class.java.classLoader,
                arrayOf(SharedPreferences.Editor::class.java)
            ) { proxy, method, arguments ->
                if (method.name == "commit") {
                    mayWrite() && real.commit()
                } else {
                    method.invoke(real, *arguments.orEmpty())
                    proxy
                }
            } as SharedPreferences.Editor
    }
}
