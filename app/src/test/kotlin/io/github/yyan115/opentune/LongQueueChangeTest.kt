package io.github.yyan115.opentune

import android.os.Bundle
import android.os.Looper
import androidx.media3.common.AdPlaybackState
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.StubPlayer
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.isDeviceId
import io.github.yyan115.opentune.playback.AI_EXTRA
import io.github.yyan115.opentune.playback.ShuffledQueue
import io.github.yyan115.opentune.playback.isAi
import io.github.yyan115.opentune.playback.removeAiItems
import io.github.yyan115.opentune.playback.removeSongsOfAccount
import io.github.yyan115.opentune.playback.unresolvedItem
import java.util.Collections
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

private const val LONG = 10_000

/** A song of a queue, marked as AI-generated with [ai], and a file of the device with [local]. */
@UnstableApi
fun queuedSong(number: Int, ai: Boolean = false, local: Boolean = false): MediaItem {
    val item = unresolvedItem(
        Track(if (local) "local:$number" else "$number", "Song $number", "Artist")
    )
    if (!ai) return item
    val extras = Bundle().apply { putBoolean(AI_EXTRA, true) }
    return item.buildUpon()
        .setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extras).build())
        .build()
}

/** The shuffle of the service on [player], with no song that played lately. */
@UnstableApi
fun shuffleOf(player: Player, seed: Int = 1) = ShuffledQueue(
    player,
    CoroutineScope(Dispatchers.Unconfined),
    { 0 },
    { emptySet() },
    {},
    Random(seed)
)

/** Turns shuffle of [player] on or off and runs what follows on the main thread. */
@UnstableApi
fun ShuffledQueue.turn(player: ModelQueuePlayer, on: Boolean) {
    player.shuffleModeEnabled = on
    onShuffleModeEnabledChanged(on)
    shadowOf(Looper.getMainLooper()).idle()
}

/**
 * What the player library has to do when many songs of a queue change at once. It moves the place
 * of every song behind a change, one song at a time, on the thread that also feeds the sound. So
 * the work of a change grows with the length of the queue and no faster, the song that plays is
 * never taken out, and it is never the last one for a moment unless it ends as the last one.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class LongQueueChangeTest {
    // Fixes: Music breaking off when shuffle is switched on or off in a play queue with thousands of songs
    @Test fun aNewOrderOfALongQueueIsLittleWorkForThePlayer() {
        val songs = List(LONG) { queuedSong(it) }
        for (start in listOf(0, 1, LONG / 2, LONG - 3)) {
            val player = ModelQueuePlayer(songs, start)
            val shuffled = shuffleOf(player)
            shuffled.turn(player, on = true)
            player.assertKeepsPlaying("Shuffle at song $start", songs[start])
            player.assertLittleWork("Shuffle at song $start", LONG)
            assertEquals(songs.toSet(), player.songs.toSet())
            assertEquals(songs.subList(0, start + 1), player.songs.subList(0, start + 1))

            // The listener goes on to a song of the shuffled queue and puts the order back.
            val on = minOf(start + 700, player.mediaItemCount - 1)
            val playing = player.songs[on]
            player.goTo(on)
            player.forget()
            shuffled.turn(player, on = false)
            assertEquals("The order comes back at song $on", songs, player.songs)
            assertSame(playing, player.songs[player.currentMediaItemIndex])
            player.assertKeepsPlaying("Shuffle off at song $on", playing)
            player.assertLittleWork("Shuffle off at song $on", LONG)
        }
    }

    // Fixes: Music breaking off when AI content is switched off with thousands of songs in the play queue
    @Test fun markedSongsAndSongsOfTheAccountLeaveALongQueueWithLittleWork() {
        val marked = List(LONG) { queuedSong(it, ai = it % 2 == 1) }
        val ai = ModelQueuePlayer(marked, LONG / 2)
        ai.removeAiItems()
        assertEquals(marked.filterIndexed { place, _ -> place % 2 == 0 }, ai.songs)
        ai.assertLittleWork("The removal of marked songs", LONG)

        val mixed = List(LONG) { queuedSong(it, local = it % 2 == 0) }
        val account = ModelQueuePlayer(mixed, LONG / 2)
        assertEquals(LONG / 2, account.removeSongsOfAccount(emptySet()))
        assertEquals(mixed.filterIndexed { place, _ -> place % 2 == 0 }, account.songs)
        account.assertLittleWork("The removal of the songs of the account", LONG)
    }

    // Fixes the kind (generated): Music breaking off when shuffle is switched on or off in a play queue with thousands of songs
    @Test fun shuffleOfAnyLongQueueIsLittleWork() {
        for (seed in 1..8) {
            val random = Random(seed)
            val songs = List(random.nextInt(2_000, 6_000)) { queuedSong(it) }
            val start = random.nextInt(songs.size)
            val player = ModelQueuePlayer(songs, start)
            val shuffled = shuffleOf(player, seed)
            for (on in listOf(true, false, true, false)) {
                val name = "Seed $seed, ${songs.size} songs, shuffle $on"
                val playing = player.songs[player.currentMediaItemIndex]
                player.forget()
                shuffled.turn(player, on)
                assertEquals(name, songs.toSet(), player.songs.toSet())
                if (!on) assertEquals(name, songs, player.songs)
                player.assertLittleWork(name, songs.size)
                player.assertKeepsPlaying(name, playing)
                // The listener goes on to another song between the changes.
                player.goTo(random.nextInt(songs.size))
            }
        }
    }

    // Fixes the kind (generated): Music breaking off when AI content is switched off with thousands of songs in the play queue
    @Test fun whateverChangesManySongsOfALongQueueIsLittleWork() {
        for (seed in 1..8) {
            val random = Random(seed)
            val share = random.nextDouble()
            val songs = List(random.nextInt(2_000, 6_000)) {
                queuedSong(it, ai = random.nextDouble() < share, local = random.nextBoolean())
            }
            val start = random.nextInt(songs.size)
            val player = ModelQueuePlayer(songs, start)
            val shuffled = shuffleOf(player, seed)

            fun change(what: String, expected: () -> List<MediaItem>?, act: () -> Unit) {
                val name = "Seed $seed, ${songs.size} songs, $what"
                val before = player.songs
                val current = player.currentMediaItemIndex
                val playing = before[current]
                val wanted = expected()
                player.forget()
                act()
                if (wanted != null) assertEquals(name, wanted, player.songs)
                player.assertLittleWork(name, before.size)
                // The song that plays stays in every step unless it was one that leaves.
                if (wanted == null || playing in wanted) {
                    player.assertKeepsPlaying(name, playing)
                }
            }
            change("shuffle on", { null }) { shuffled.turn(player, on = true) }
            player.goTo(random.nextInt(player.mediaItemCount))
            change("shuffle off", { songs }) { shuffled.turn(player, on = false) }
            change("AI content off", { player.songs.filterNot { it.isAi() } }) {
                player.removeAiItems()
            }
            if (player.mediaItemCount == 0) continue
            change("sign-out", { player.songs.filter { isDeviceId(it.mediaId) } }) {
                val _ = player.removeSongsOfAccount(emptySet())
            }
        }
    }
}

/** A queue that writes down which thread reads an item of it. */
@UnstableApi
class WatchedQueue(
    val items: List<MediaItem>,
    val readers: MutableList<Thread> = Collections.synchronizedList(mutableListOf())
) : Timeline() {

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

/**
 * A player that holds a queue and counts the places of songs that the player library moves for each
 * change, as its list of sources does: every song that is put in or taken out moves the place of
 * every song behind it, one at a time. A replacement puts the new songs in behind the old ones
 * first and then takes the old ones out.
 */
@UnstableApi
class ModelQueuePlayer(
    items: List<MediaItem>,
    current: Int = 0,
    private val positionMs: Long = 12_000
) : StubPlayer() {
    private val items = items.toMutableList()
    private var current = current

    /** The queue as it is, which a test can replace to change it without the player library. */
    var queue = WatchedQueue(items.toList())

    override fun getPlaybackState() = Player.STATE_READY

    /** How many places the library moved, over all changes. */
    var placesMoved = 0L
        private set

    /**
     * What a change left: the size of the queue, the place of the current song, that song and the
     * one behind it.
     */
    class Change(val size: Int, val current: Int, val playing: MediaItem?, val next: MediaItem?)

    /** The queue after each change. */
    val changes = mutableListOf<Change>()

    /** What happens right after a change, such as the end of the song that plays. */
    var afterChange: () -> Unit = {}

    val songs: List<MediaItem> get() = queue.items

    /** The player goes on to the song at [index]. */
    fun goTo(index: Int) {
        current = index
    }

    /** Counts from nothing again. */
    fun forget() {
        placesMoved = 0
        changes.clear()
    }

    /**
     * The song that played stays through every step of the changes. The song behind it is the new
     * next one from the first step on, so that it plays when the current one ends between two
     * steps.
     */
    fun assertKeepsPlaying(what: String, playing: MediaItem) {
        val next = songs.getOrNull(currentMediaItemIndex + 1)
        for (change in changes) {
            assertSame("$what took the song that plays out", playing, change.playing)
            if (next != null) {
                assertSame("$what put another song behind the one that plays", next, change.next)
            }
        }
    }

    /** The player library moved a few places for each song of a queue of [songs], and no more. */
    fun assertLittleWork(what: String, songs: Int) = assertTrue(
        "$what moved $placesMoved places of a queue of $songs songs",
        placesMoved <= maxOf(200_000L, 6L * songs)
    )

    override fun getApplicationLooper(): Looper = Looper.getMainLooper()
    override fun getCurrentTimeline(): Timeline = queue
    override fun getCurrentMediaItemIndex() = current
    override fun getCurrentPosition() = positionMs
    private var shuffle = true
    override fun getShuffleModeEnabled() = shuffle
    override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
        shuffle = shuffleModeEnabled
    }
    override fun getRepeatMode() = Player.REPEAT_MODE_ALL
    override fun setPlayWhenReady(playWhenReady: Boolean) = Unit

    private fun add(index: Int, added: List<MediaItem>) {
        val at = index.coerceAtMost(items.size)
        for ((offset, item) in added.withIndex()) {
            placesMoved += items.size - (at + offset)
            items.add(at + offset, item)
        }
        if (at <= current && items.size > added.size) current += added.size
    }

    private fun remove(from: Int, to: Int) {
        val end = to.coerceAtMost(items.size)
        if (from >= items.size || from >= end) return
        for (index in end - 1 downTo from) {
            items.removeAt(index)
            placesMoved += items.size - index
        }
        current = when {
            current >= end -> current - (end - from)
            current >= from -> from.coerceAtMost(items.size - 1).coerceAtLeast(0)
            else -> current
        }
    }

    private fun changed() {
        queue = WatchedQueue(items.toList(), queue.readers)
        changes +=
            Change(items.size, current, items.getOrNull(current), items.getOrNull(current + 1))
        afterChange()
    }

    override fun addMediaItems(index: Int, mediaItems: MutableList<MediaItem>) {
        add(index, mediaItems)
        changed()
    }

    override fun removeMediaItems(fromIndex: Int, toIndex: Int) {
        val size = items.size
        remove(fromIndex, toIndex)
        if (items.size != size) changed()
    }

    override fun replaceMediaItems(
        fromIndex: Int,
        toIndex: Int,
        mediaItems: MutableList<MediaItem>
    ) {
        if (fromIndex > items.size) return
        val end = toIndex.coerceAtMost(items.size)
        add(end, mediaItems)
        remove(fromIndex, end)
        changed()
    }
}
