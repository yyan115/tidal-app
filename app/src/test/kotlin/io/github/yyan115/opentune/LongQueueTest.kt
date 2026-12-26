package io.github.yyan115.opentune

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import androidx.media3.common.AdPlaybackState
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.StubPlayer
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.QueueOrder
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.playback.QueueSaver
import io.github.yyan115.opentune.playback.QueueTracks
import io.github.yyan115.opentune.playback.SavedQueueFiles
import io.github.yyan115.opentune.playback.ShuffledQueue
import io.github.yyan115.opentune.playback.manualMarks
import io.github.yyan115.opentune.playback.newQueue
import io.github.yyan115.opentune.playback.setSongRecord
import io.github.yyan115.opentune.playback.songRecord
import io.github.yyan115.opentune.playback.unresolvedItem
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

private const val LONG = 10_000

/**
 * What the app does with a queue of thousands of songs. The main thread draws the screen, so it
 * takes hold of the queue and leaves the work that grows with the number of songs to another
 * thread.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class LongQueueTest {
    /** A queue that writes down which thread reads an item of it. */
    private class WatchedQueue(private val items: List<MediaItem>) : Timeline() {
        val readers: MutableList<Thread> = Collections.synchronizedList(mutableListOf())

        override fun getWindowCount() = items.size

        override fun getWindow(index: Int, window: Window, projectionUs: Long): Window {
            readers += Thread.currentThread()
            val unset = C.TIME_UNSET
            return window.set(
                index, items[index], null, unset, unset, unset, true, false, null, 0, unset,
                index, index, 0
            )
        }

        override fun getPeriodCount() = items.size

        override fun getPeriod(index: Int, period: Period, setIds: Boolean): Period =
            period.set(index, index, index, C.TIME_UNSET, 0, AdPlaybackState.NONE, false)

        override fun getIndexOfPeriod(uid: Any) = uid as Int

        override fun getUidOfPeriod(index: Int): Any = index
    }

    private class QueuePlayer(var queue: WatchedQueue, private val current: Int = 0) :
        StubPlayer() {
        val replaced = mutableListOf<IntRange>()

        override fun getApplicationLooper(): Looper = Looper.getMainLooper()
        override fun getCurrentTimeline(): Timeline = queue
        override fun getCurrentMediaItemIndex() = current
        override fun getCurrentPosition() = 12_000L
        override fun getShuffleModeEnabled() = true
        override fun getRepeatMode() = Player.REPEAT_MODE_ALL
        override fun replaceMediaItems(from: Int, to: Int, items: MutableList<MediaItem>) {
            replaced += from until to
        }
    }

    private val folder: File = Files.createTempDirectory("long-queue").toFile()
    private val log = DebugLog(File(folder, "events.log"))
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "worker") }
    private val files = SavedQueueFiles(ApplicationProvider.getApplicationContext<Context>())
    private val preferences: SharedPreferences = files.songs

    @After fun stop() {
        worker.shutdownNow()
        preferences.edit().clear().commit()
        files.place.edit().clear().commit()
        folder.deleteRecursively()
    }

    private fun songs(count: Int, name: String = "Song") =
        List(count) { Track("$name-$it", "$name $it", "Artist", "Album") }

    private fun queueOf(songs: List<Track>, manual: Set<Int> = emptySet()) =
        WatchedQueue(songs.mapIndexed { place, song -> unresolvedItem(song, place in manual) })

    private fun saver(player: Player) = QueueSaver(
        player,
        CoroutineScope(Dispatchers.Main.immediate),
        files,
        worker.asCoroutineDispatcher()
    )

    private fun shuffled(player: Player): ShuffledQueue {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        return ShuffledQueue(player, scope, { 0 }, { emptySet() }, {}, Random(1)).apply {
            onShuffleModeEnabledChanged(true)
        }
    }

    private fun workerIsDone() {
        worker.submit {}.get(20, TimeUnit.SECONDS)
    }

    private fun savedTitles() =
        JsonCodec.decodeTracks(preferences.getString("queue", "[]").orEmpty()).map(Track::title)

    // Fixes: Slow start of a play queue with thousands of songs
    @Test fun aSaveReadsNoSongOnTheMainThread() {
        val player = QueuePlayer(queueOf(songs(LONG), manual = setOf(3)), current = 2)
        // The worker waits, so that it reads nothing before the first look.
        val hold = java.util.concurrent.CountDownLatch(1)
        worker.submit { hold.await() }
        saver(player).save()
        assertEquals("Songs read before the call returned", 0, player.queue.readers.size)
        hold.countDown()
        workerIsDone()
        assertEquals(setOf("worker"), player.queue.readers.map(Thread::getName).toSet())
        assertEquals(songs(LONG).map(Track::title), savedTitles())
        assertEquals("3", preferences.getString("manual", null))
        assertEquals(2, preferences.getInt("index", -1))
        assertEquals(12_000L, preferences.getLong("position", -1))
        assertTrue(preferences.getBoolean("shuffle", false))
        assertEquals(Player.REPEAT_MODE_ALL, preferences.getInt("repeat", -1))
    }

    @Test fun anOlderSaveNeverReplacesANewerOne() {
        val player = QueuePlayer(queueOf(songs(3, "Old")))
        val saver = saver(player)
        val hold = java.util.concurrent.CountDownLatch(1)
        worker.submit { hold.await() }
        saver.save()
        player.queue = queueOf(songs(2, "New"))
        saver.saveNow()
        assertEquals(listOf("New 0", "New 1"), savedTitles())
        hold.countDown()
        workerIsDone()
        assertEquals(listOf("New 0", "New 1"), savedTitles())
    }

    @Test fun anEmptyQueueIsSavedBeforeTheCallReturns() {
        val player = QueuePlayer(queueOf(songs(3)))
        val saver = saver(player)
        saver.saveNow()
        assertEquals(3, savedTitles().size)
        saver.saveSoon()
        player.queue = queueOf(emptyList())
        saver.save()
        assertEquals("[]", preferences.getString("queue", null))
    }

    @Test fun aBurstOfChangesIsOneSaveASecondAfterTheLast() {
        val player = QueuePlayer(queueOf(songs(3)))
        val saver = saver(player)
        val main = shadowOf(Looper.getMainLooper())
        repeat(5) {
            saver.saveSoon()
            main.idleFor(999, TimeUnit.MILLISECONDS)
        }
        workerIsDone()
        assertEquals("Songs read before the pause ended", 0, player.queue.readers.size)
        main.idleFor(1, TimeUnit.MILLISECONDS)
        workerIsDone()
        assertEquals("Songs read for one save", 3, player.queue.readers.size)
        main.idleFor(10, TimeUnit.SECONDS)
        workerIsDone()
        assertEquals("Songs read for one save", 3, player.queue.readers.size)
    }

    // Fixes: Slow start of a play queue with thousands of songs
    @Test fun thePlaceOfASongAddedByHandReadsTheSongsAfterTheCurrentOneOnly() {
        val player = QueuePlayer(queueOf(songs(LONG), manual = setOf(6, 7)), current = 5)
        assertEquals(8, QueueOrder.insertIndex(player.manualMarks(), 5, playNext = false))
        assertTrue(
            "${player.queue.readers.size} songs were read to add one",
            player.queue.readers.size <= 3
        )
    }

    @Test fun theItemsOfANewQueueAreBuiltByTheWorker() {
        val songs = songs(LONG)
        val built = runBlocking {
            newQueue(
                object : AbstractList<Track>() {
                    override val size = songs.size
                    override fun get(index: Int): Track {
                        assertEquals("worker", Thread.currentThread().name.substringBefore(' '))
                        return songs[index]
                    }
                },
                worker = worker.asCoroutineDispatcher()
            )
        }
        assertEquals(songs.map(Track::id), built.items.map(MediaItem::mediaId))
        assertEquals(songs, built.items.map { built.tracks[it.songRecord] })
    }

    @Test fun theTracksOfTheQueueAreReadFromTheirTextsOnce() {
        val songs = songs(20)
        val tracks = QueueTracks(log)
        val first = tracks.of(queueOf(songs))
        assertEquals(songs, first)
        val moved = tracks.of(queueOf(songs.drop(5) + songs.take(5)))
        assertEquals(songs.drop(5) + songs.take(5), moved)
        assertTrue("A text was read again", moved.all { track -> first.any { it === track } })
        // A song that left the queue is not kept.
        assertEquals(songs.take(2), tracks.of(queueOf(songs.take(2))))
        val again = tracks.of(queueOf(songs)).last()
        assertTrue("The track of a song that left was kept", first.none { it === again })
    }

    @Test fun aNewQueueIsShownWithoutReadingItsTexts() {
        val songs = songs(20)
        val built = runBlocking { newQueue(songs, worker = worker.asCoroutineDispatcher()) }
        val tracks = QueueTracks(log).apply { know(built) }
        val shown = tracks.of(WatchedQueue(built.items))
        assertTrue(shown.indices.all { shown[it] === songs[it] })
    }

    @Test fun aSongWithoutAReadableRecordIsLeftOutAndWrittenDownOnce() {
        val songs = songs(2)
        val broken = MediaItem.Builder().setMediaId("broken").setSongRecord("{").build()
        val queue = WatchedQueue(listOf(broken) + songs.map { unresolvedItem(it) })
        val tracks = QueueTracks(log)
        repeat(3) { assertEquals(songs, tracks.of(queue)) }
        assertEquals(1, log.entries().count { "song of the player" in it.text })
    }

    // Fixes: Slow start of a play queue with thousands of songs
    @Test fun shuffleTurnedOffAtTheFirstSongChangesTheQueueOnce() {
        val player = QueuePlayer(queueOf(songs(LONG)))
        val shuffled = shuffled(player)
        assertEquals(listOf(1 until LONG), player.replaced)
        player.replaced.clear()
        shuffled.onShuffleModeEnabledChanged(false)
        assertEquals(listOf(1 until LONG), player.replaced)
    }

    // Fixes the kind (table): Slow start of a play queue with thousands of songs
    @Test fun theMainThreadReadsEachSongOnceAtMostWhateverTheListenerDoes() {
        val items = songs(1_000).map { unresolvedItem(it) }
        fun add(player: Player, next: Boolean) =
            QueueOrder.insertIndex(player.manualMarks(), player.currentMediaItemIndex, next)
        // What the listener or the app does, and how many of the songs the main thread may read.
        val steps = listOf<Triple<String, Int, (QueuePlayer) -> Unit>>(
            Triple("save", 0) { saver(it).save() },
            Triple("add to queue", 2) { val _ = add(it, next = false) },
            Triple("play next", 2) { val _ = add(it, next = true) },
            Triple("show", items.size) { val _ = QueueTracks(log).of(it.queue) },
            Triple("shuffle on", items.size + 2) { val _ = shuffled(it) },
            Triple("shuffle off", items.size + 2) {
                val queue = shuffled(it)
                it.queue.readers.clear()
                queue.onShuffleModeEnabledChanged(false)
            }
        )
        for (place in listOf(0, 1, items.size / 2, items.size - 1)) {
            for ((step, most, act) in steps) {
                val player = QueuePlayer(WatchedQueue(items), place)
                act(player)
                workerIsDone()
                val read = player.queue.readers.count { it === Thread.currentThread() }
                assertTrue("$step at song $place read $read songs", read <= most)
            }
        }
    }
}
