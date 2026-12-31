package io.github.yyan115.opentune

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.playback.manualMarks
import io.github.yyan115.opentune.playback.unresolvedItem
import io.github.yyan115.opentune.ui.MainViewModel
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController

/**
 * The queue from the model of the screens to the player service, both as the app runs them. The
 * test is the main thread, so nothing of the main thread runs until the test lets it.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class QueueOfTheAppTest {
    @get:Rule val codecs: ShadowMediaCodecConfig =
        ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()

    // The player skips a song that it cannot play, and a test then finds it at another song than
    // the one that it started with. So every song has the sound of this file.
    private val sound by lazy {
        Uri.fromFile(Songs(app.filesDir, count = 1, seconds = 60).file("song-0")).toString()
    }
    private lateinit var service: ServiceController<PlaybackService>
    private lateinit var model: MainViewModel
    private val models = ViewModelStore()

    @Before fun open() {
        service = Robolectric.buildService(PlaybackService::class.java).create()
        shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            service.get().onBind(Intent(MediaLibraryService.SERVICE_INTERFACE))
        )
        model = MainViewModel(app)
        models.put("model", model)
        until("the screen knows the player") { model.state.value.playback.known }
    }

    @After fun close() {
        // The process keeps what a test leaves behind, so no test leaves its songs in the queue.
        model.stopPlayback()
        untilBothHold(emptyList())
        models.clear()
        service.destroy()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(
            "The player could not play a song",
            emptyList<String>(),
            app.debugLog.entries().map { it.text }.filter { "skipping to next song" in it }
        )
    }

    private val held get() = checkNotNull(PlaybackService.openSession).player

    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 30_000_000_000L
        while (!done()) {
            assertTrue("Waited for: $what", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
    }

    private fun songs(count: Int, name: String = "Song"): List<Track> = List(count) {
        Track("local:$name-$it", "$name $it", "Artist", "Album", localUri = sound)
    }

    private fun heldIds() = List(held.mediaItemCount) { held.getMediaItemAt(it).mediaId }

    private fun shownIds() = model.state.value.playback.queue.map(Track::id)

    private fun untilBothHold(ids: List<String>) =
        until("a queue of ${ids.size} songs") { heldIds() == ids && shownIds() == ids }

    /** A list of songs that counts how many of them the main thread reads. */
    private class WatchedSongs(private val songs: List<Track>) : AbstractList<Track>() {
        private val main = Thread.currentThread()
        var readByMain = 0

        override val size = songs.size

        override fun get(index: Int): Track {
            if (Thread.currentThread() === main) readByMain++
            return songs[index]
        }
    }

    // Fixes: Slow start of a play queue with thousands of songs
    @Test fun theMainThreadDoesNotBuildALongQueue() {
        val songs = songs(10_000)
        val watched = WatchedSongs(songs)
        model.play(watched, 7)
        untilBothHold(songs.map(Track::id))
        assertTrue("${watched.readByMain} songs were read", watched.readByMain < 10)
        assertEquals(7, held.currentMediaItemIndex)
        assertEquals(7, model.state.value.playback.index)
        assertTrue(held.playWhenReady)
    }

    // Fixes the kind (table): Slow start of a play queue with thousands of songs
    @Test fun theMainThreadBuildsNoQueueHoweverItStarts() {
        // Without a wish of its own, a list keeps the shuffle that the player has.
        val wishes = listOf(false, null, true, null)
        for (start in listOf(0, 7, 199)) {
            for ((row, shuffle) in wishes.withIndex()) {
                val songs = songs(200, "Start $start row $row")
                val watched = WatchedSongs(songs)
                model.play(watched, start, shuffle = shuffle)
                until("the queue from song $start with shuffle $shuffle") {
                    held.currentMediaItem?.mediaId == songs[start].id && shownIds() == heldIds()
                }
                assertTrue("${watched.readByMain} songs were read", watched.readByMain < 10)
                assertEquals(songs.map(Track::id).toSet(), heldIds().toSet())
                assertEquals(row >= 2, held.shuffleModeEnabled)
                assertEquals(if (row >= 2) 0 else start, held.currentMediaItemIndex)
            }
        }
    }

    @Test fun aSongWhoseFileIsMissingIsLeftOutOfTheQueue() {
        val songs = songs(3, "Present")
        val gone = Track("local:missing:1", "Gone", "Artist")
        model.play(listOf(songs[0], gone, songs[1], songs[2]), 1)
        untilBothHold(songs.map(Track::id))
        assertEquals(songs[1].id, held.currentMediaItem?.mediaId)
        model.play(listOf(gone))
        val why = "This file cannot be read. It may have been moved, renamed or deleted."
        until("the message") { model.state.value.message == why }
        assertEquals("The queue stays as it was", songs.map(Track::id), heldIds())
    }

    @Test fun shuffleStartsAQueueWhereverTheMissingSongsStand() {
        val present = songs(1, "Present")
        val list = present + List(9) { Track("local:missing:$it", "Gone $it", "Artist") }
        repeat(20) {
            model.stopPlayback()
            untilBothHold(emptyList())
            model.playTracks(list, shuffle = true)
            untilBothHold(present.map(Track::id))
        }
    }

    @Test fun theListComesBackAfterEverySongOfItWasLoaded() {
        val songs = songs(8, "Album")
        model.play(songs, 0, shuffle = true)
        until("the shuffled queue") {
            held.shuffleModeEnabled && heldIds().toSet() == songs.map(Track::id).toSet() &&
                heldIds() != songs.map(Track::id) && shownIds() == heldIds()
        }
        // The player holds another item for a song once it has read where the song is.
        for (place in songs.indices) {
            held.seekTo(place, 0)
            until("song $place is loaded") {
                held.getMediaItemAt(place).localConfiguration?.uri?.scheme == "file"
            }
        }
        model.toggleShuffle()
        untilBothHold(songs.map(Track::id))
    }

    @Test fun markedSongsThatArriveWhileAiContentIsOffLeaveOnBothSidesOfTheCurrentOne() {
        app.settings.update { it.copy(allowAiContent = false) }
        try {
            // The queue is long enough for the songs before the current one to leave only after the
            // call that tells the service of the queue.
            val songs = songs(1_000).mapIndexed { place, song -> song.copy(ai = place % 3 == 0) }
            held.setMediaItems(songs.map { unresolvedItem(it) }, 700, 0)
            val kept = songs.filterNot(Track::ai).map(Track::id)
            until("the marked songs are gone") { heldIds() == kept }
            assertEquals(songs[700].id, held.currentMediaItem?.mediaId)
        } finally {
            app.settings.update { it.copy(allowAiContent = true) }
        }
    }

    @Test fun theListIsBackWhenTheCallThatTurnsShuffleOffReturns() {
        val songs = songs(2_000)
        model.play(songs, 1_000)
        untilBothHold(songs.map(Track::id))
        held.shuffleModeEnabled = true
        shadowOf(Looper.getMainLooper()).idle()
        // The song that plays stood far from the place that it gets in the list.
        held.seekTo(1_700, 0)
        held.shuffleModeEnabled = false
        assertEquals(songs.map(Track::id), heldIds())
    }

    @Test fun whatTheListenerDoesWhileAQueueIsBuiltComesAfterIt() {
        val songs = songs(2_000)
        val added = songs(1, "Added").single()
        model.play(songs)
        model.queue(added)
        model.moveQueue(1, 2_000)
        model.removeQueue(0)
        model.togglePlay()
        untilBothHold(songs.drop(1).map(Track::id) + added.id)
        assertEquals("Only the added song is marked", 1, held.manualMarks().count { it })
    }

    @Test fun theLastOfTwoQueuesPlays() {
        model.play(songs(3_000, "First"))
        val second = songs(3, "Second")
        model.play(second, 1)
        untilBothHold(second.map(Track::id))
        assertEquals(1, held.currentMediaItemIndex)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(second.map(Track::id), heldIds())
    }

    @Test fun aQueueThatIsEmptiedWhileItIsBuiltStaysEmpty() {
        model.play(songs(3_000))
        model.stopPlayback()
        val after = songs(1, "After")
        model.play(after)
        untilBothHold(after.map(Track::id))
    }

    @Test fun aShuffledQueueStartsWithTheChosenSongAndHoldsEverySongOnce() {
        val songs = songs(1_000)
        model.play(songs, 400, shuffle = true)
        until("the shuffled queue") {
            held.mediaItemCount == 1_000 && held.getMediaItemAt(0).mediaId == songs[400].id &&
                heldIds().drop(1) != songs.map(Track::id) - songs[400].id && shownIds() == heldIds()
        }
        assertEquals(songs.map(Track::id).toSet(), heldIds().toSet())
        assertTrue(held.shuffleModeEnabled)
        assertEquals(0, held.currentMediaItemIndex)
        model.toggleShuffle()
        until("the order of the list") { heldIds() == songs.map(Track::id) }
        assertEquals(400, held.currentMediaItemIndex)
    }

    // Fixes: Whole play queue written to the storage again every ten seconds during playback
    // Fixes the kind (table): Whole play queue written to the storage again every ten seconds during playback
    @Test fun onlyAChangeOfTheSongsWritesTheSongs() {
        val songs = app.getSharedPreferences("playback", Context.MODE_PRIVATE)
        val place = app.getSharedPreferences("playback_place", Context.MODE_PRIVATE)
        fun untilSaved(what: String, saved: () -> Boolean) = until("$what is saved") {
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
            saved()
        }
        model.play(songs(4), source = "First list")
        untilBothHold(songs(4).map(Track::id))
        held.stop()
        untilSaved("the queue") { "Song 3" in songs.getString("queue", "").orEmpty() }
        // Android writes a file of preferences whole when one of its values changes.
        val written = mutableListOf<String?>()
        val listener =
            SharedPreferences.OnSharedPreferenceChangeListener { _, name -> written += name }
        songs.registerOnSharedPreferenceChangeListener(listener)
        // What the listener does, and the place in the queue that it leads to.
        val moves = listOf<Triple<String, Pair<Int, Long>, () -> Unit>>(
            Triple("another place in the song", 0 to 5_000L) { held.seekTo(5_000) },
            Triple("the next song", 1 to 0L) { model.next() },
            Triple("a song further down", 3 to 0L) { held.seekTo(3, 0) },
            Triple("the song before", 2 to 0L) { model.previous() },
            Triple("a place in another song", 1 to 7_000L) { held.seekTo(1, 7_000) }
        )
        for ((move, to, act) in moves) {
            act()
            untilSaved(move) {
                listOf(songs, place).any {
                    it.getInt("index", -1) to it.getLong("position", -1) == to
                }
            }
            assertEquals("Written with the songs for $move", emptyList<String?>(), written)
        }
        model.play(songs(4, "Other"), source = "Other list")
        untilSaved("the other list") { "queue" in written }
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        songs.unregisterOnSharedPreferenceChangeListener(listener)
        assertEquals("The songs are written once: $written", 1, written.count { it == "number" })
        assertTrue("The source is written with the songs", "source" !in written)
    }

    /** A music folder of the library that holds the songs of [songs]. */
    private fun folderOf(name: String, songs: List<Track>): String {
        val folder = app.library.addFolder("content://test/tree/$name", name)
        app.library.atomically { songs.forEach(app.library::save) }
        app.library.recordScan(folder.id, songs.map(Track::id).toSet())
        return folder.id
    }

    // Fixes: Music stopping at songs of a removed folder that stayed in the queue
    @Test fun theSongsOfARemovedFolderLeaveTheQueue() {
        val gone = songs(3, "Folder")
        val stay = songs(2, "Own")
        val folder = folderOf("Music", gone)
        model.play(listOf(stay[0], gone[0], gone[1], stay[1], gone[2]))
        untilBothHold(listOf(stay[0].id, gone[0].id, gone[1].id, stay[1].id, gone[2].id))
        model.removeDeviceFolder(folder)
        untilBothHold(stay.map(Track::id))
    }

    // Fixes the kind (table): Music stopping at songs of a removed folder that stayed in the queue
    @Test fun aRemovedSongLeavesTheQueueWhereverItStands() {
        for ((row, current) in listOf(0, 1, 3).withIndex()) {
            val gone = songs(3, "Folder $row")
            val stay = songs(2, "Own $row")
            val list = listOf(stay[0], gone[0], gone[1], stay[1], gone[2])
            val folder = folderOf("Music-$row", gone)
            model.play(list, current)
            until("the queue of row $row") {
                heldIds().size == list.size && held.currentMediaItem?.mediaId == list[current].id
            }
            if (row == 2) model.removeLocal(gone[0]) else model.removeDeviceFolder(folder)
            val left = if (row == 2) list - gone[0] else stay
            untilBothHold(left.map(Track::id))
            model.stopPlayback()
            untilBothHold(emptyList())
        }
    }

    // Fixes: First of two songs lost when they were added while a long list was prepared
    @Test fun twoSongsAddedBehindAListThatIsBuiltAreBothKept() {
        val (first, second) = songs(2, "Added")
        model.play(songs(3_000))
        model.stopPlayback()
        model.queue(first)
        model.queue(second)
        untilBothHold(listOf(first.id, second.id))
    }

    // Fixes the kind (table): First of two songs lost when they were added while a long list was prepared
    @Test fun whatIsAddedBehindAListThatIsBuiltEndsAsItDoesWithoutTheWait() {
        val added = songs(3, "Added")
        fun add(next: List<Boolean>) =
            added.zip(next).forEach { (song, at) -> model.queue(song, at) }
        fun settled(): List<String> {
            until("the songs are added") { heldIds().size == 3 && shownIds() == heldIds() }
            shadowOf(Looper.getMainLooper()).idle()
            return heldIds()
        }
        val rows = listOf(
            listOf(false, false, false),
            listOf(true, false, true),
            listOf(false, true, true),
            listOf(true, true, true)
        )
        for (row in rows) {
            add(row)
            val atOnce = settled()
            model.stopPlayback()
            untilBothHold(emptyList())
            model.play(songs(3_000))
            model.stopPlayback()
            add(row)
            assertEquals("play next: $row", atOnce, settled())
            model.stopPlayback()
            untilBothHold(emptyList())
        }
    }

    /**
     * A queue plays, the listener starts another list, taps the button of shuffle twice and takes
     * a step on the queue before the list is there. Gives what the player and the screen hold
     * once all of it is done.
     */
    private fun stepBehindTwoTapsAndAList(
        old: List<Track>,
        new: List<Track>,
        step: () -> Unit
    ): List<String> {
        model.play(old)
        untilBothHold(old.map(Track::id))
        model.play(new)
        model.toggleShuffle()
        model.toggleShuffle()
        step()
        // A step behind the one that is tried, so that both are done once this one is.
        model.toggleRepeat()
        until("the steps") { held.repeatMode != Player.REPEAT_MODE_OFF && shownIds() == heldIds() }
        shadowOf(Looper.getMainLooper()).idle()
        held.repeatMode = Player.REPEAT_MODE_OFF
        return heldIds()
    }

    // Fixes: Step on the queue lost or taken on another song after two taps on Shuffle
    @Test fun aSongTakenOutAfterTwoTapsOnShuffleIsTakenFromTheListThatComes() {
        val new = songs(2_000, "New")
        val after = stepBehindTwoTapsAndAList(songs(30, "Old"), new) { model.removeQueue(3) }
        assertEquals(new.map(Track::id) - new[3].id, after)
    }

    // Fixes the kind (table): Step on the queue lost or taken on another song after two taps on Shuffle
    @Test fun aStepAfterTwoTapsOnShuffleCountsInTheListThatComes() {
        val new = songs(2_000, "New")
        val ids = new.map(Track::id)
        val rows = listOf<Triple<String, () -> Unit, List<String>>>(
            Triple("a removal", { model.removeQueue(3) }, ids - ids[3]),
            Triple("a move", { model.moveQueue(5, 1) }, ids.moved(5, 1)),
            Triple("a tap", { model.jumpTo(3) }, ids)
        )
        for ((what, step, expected) in rows) {
            // The list before holds other songs, then the same ones in another order.
            for (old in listOf(songs(30, "Old"), new.reversed().take(30))) {
                assertEquals(what, expected, stepBehindTwoTapsAndAList(old, new, step))
                if (what == "a tap") assertEquals(ids[3], held.currentMediaItem?.mediaId)
                model.stopPlayback()
                untilBothHold(emptyList())
            }
        }
    }

    private fun List<String>.moved(from: Int, to: Int) =
        toMutableList().also { it.add(to, it.removeAt(from)) }

    @Test fun aSongAddedToAnEmptyQueuePlays() {
        val song = songs(1).single()
        model.queue(song)
        model.queue(songs(1, "Next").single())
        untilBothHold(listOf(song.id, "local:Next-0"))
    }
}
