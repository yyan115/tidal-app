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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences.Editor::class.java)
        ) { proxy, method, arguments ->
            if (method.name == "commit") {
                !full() && real.commit()
            } else {
                method.invoke(real, *arguments.orEmpty())
                proxy
            }
        } as SharedPreferences.Editor
}
