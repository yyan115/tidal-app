package io.github.yyan115.opentune

import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.newQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * What the listener does with the queue right after starting a list. The step counts from the list
 * as the screen shows it, so the screen never shows another order than the one that the player
 * holds.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class StepsAfterAStartTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private val model get() = stage.model

    /** Two lists with songs of their own, so that each start replaces another list. */
    private val lists by lazy {
        val songs = stage.songs(SIZE)
        val others = songs.map { it.copy(id = it.id + "-other") }
        (songs + others).forEach(stage.app.library::save)
        listOf(songs, others)
    }

    private class Start(
        val name: String,
        /** Where the chosen song stands while shuffle is off. */
        val place: Int,
        val turnsShuffleOn: Boolean = false,
        /** Whether the screen asks for the list, and knows of it before the player does. */
        val onScreen: Boolean = true,
        val play: (List<Track>) -> Unit
    )

    private val starts by lazy {
        val car = stage.controller()
        listOf(
            Start("a tap on a song", CHOSEN) { model.play(it, it[CHOSEN]) },
            Start("a row of a page", CHOSEN) { model.play(it, CHOSEN, "Page") },
            Start("the Play button", 0) { model.playTracks(it, shuffle = false) },
            Start("the Shuffle button", 0, turnsShuffleOn = true) {
                model.playTracks(it, shuffle = true)
            },
            Start("a list from a car", CHOSEN, onScreen = false) { list ->
                val items = list.map { MediaItem.Builder().setMediaId(it.id).build() }
                car.setMediaItems(items, CHOSEN, 0)
                car.prepare()
                car.play()
            }
        )
    }

    private val added by lazy { stage.songs(1).single() }

    private class Step(
        val name: String,
        val take: (at: Int) -> Unit,
        /** The queue [before] as this step leaves it. */
        val result: (before: MutableList<String>, at: Int) -> Unit
    )

    private fun steps(song: Track) = listOf(
        Step("Play next", { model.queue(song, next = true) }) { before, at ->
            before.add(at + 1, song.id)
        },
        Step("Add to queue", { model.queue(song) }) { before, at -> before.add(at + 1, song.id) },
        Step("a move", { model.moveQueue(it + 5, it + 1) }) { before, at ->
            before.add(at + 1, before.removeAt(at + 5))
        },
        Step("a removal", { model.removeQueue(it + 2) }) { before, at -> before.removeAt(at + 2) }
    )

    private val shown get() = model.state.value.playback.queue.map(Track::id)

    /** Each queue that the screen showed and each that the player held, in their order. */
    private val seen = mutableListOf<List<String>>()
    private val held = mutableListOf<List<String>>()

    /** The songs of a list, and what the listener does once the screen shows them. */
    private var whenItShows: Pair<Set<String>, () -> Unit>? = null

    private fun showed(queue: List<String>) {
        seen += queue
        val (songs, act) = whenItShows ?: return
        if (queue.size != songs.size || !songs.containsAll(queue)) return
        whenItShows = null
        Handler(Looper.getMainLooper()).post(act)
    }

    /** What went wrong, a line for each case. */
    private val faults = mutableListOf<String>()

    private fun cell(
        start: Start,
        step: Step,
        list: List<Track>,
        shuffle: Boolean,
        atOnce: Boolean
    ) {
        val what = "${start.name}, shuffle ${if (shuffle) "on" else "off"}, then ${step.name} " +
            if (atOnce) "at once" else "as the list shows"
        stage.player.shuffleModeEnabled = shuffle
        stage.until("$what: ready") { model.state.value.playback.shuffle == shuffle }
        stage.pass(SETTLE_MS)
        val at = if (shuffle || start.turnsShuffleOn) 0 else start.place
        val songs = list.map(Track::id).toSet()
        fun List<List<String>>.ofThisList() = filter { queue -> queue.any(songs::contains) }
        seen.clear()
        held.clear()

        // A step on the list as it shows is taken in the turn after the screen first showed it.
        var view: List<String>? = null
        if (!atOnce) {
            whenItShows = songs to {
                view = shown
                step.take(at)
            }
        }
        start.play(list)
        if (atOnce) step.take(at)
        stage.until("$what: the step is taken") { atOnce || view != null }
        stage.until("$what: the list plays") {
            held.ofThisList().isNotEmpty() && stage.player.isPlaying
        }
        stage.pass(SETTLE_MS)

        // The list from which the step counts: as the screen showed it when the listener took the
        // step, and for a step taken before the list showed, as the player got it.
        val expected = (view ?: held.ofThisList().first()).toMutableList()
        val chosen = expected[at]
        step.result(expected, at)
        val current = stage.player.currentMediaItem?.mediaId
        if (current != chosen) faults += "$what: $current plays and not $chosen"
        val next = stage.queue.getOrNull(stage.player.currentMediaItemIndex + 1)
        if (stage.queue != expected) {
            faults += "$what: the player holds ${stage.queue}, not $expected, and next is $next"
        }
        if (shown != expected) faults += "$what: the screen shows $shown, not $expected"
        if (seen.ofThisList().any { it !in held }) {
            faults += "$what: the screen showed a queue that the player never held"
        }
    }

    private fun table(shuffle: Boolean) {
        val screen = CoroutineScope(Dispatchers.Unconfined)
        screen.launch { model.state.collect { showed(it.playback.queue.map(Track::id)) } }
        stage.player.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                held += stage.queue
            }
        })
        var list = 0
        try {
            for (start in starts) {
                for (step in steps(added.copy(id = "local:added"))) {
                    for (atOnce in listOf(true, false)) {
                        // The step of a phone can come before the list of another device.
                        if (atOnce && !start.onScreen) continue
                        list = 1 - list
                        cell(start, step, lists[list], shuffle, atOnce)
                    }
                }
            }
        } finally {
            screen.cancel()
        }
        faults.forEach(::println)
        assertEquals(emptyList<String>(), faults)
    }

    @Test fun aStepRightAfterAStartWithShuffleOnDoesWhatItSays() = table(shuffle = true)

    @Test fun aStepRightAfterAStartWithShuffleOffDoesWhatItSays() = table(shuffle = false)

    /** The order that the screen sends can arrive after another device turned shuffle off. */
    @Test fun aListSentShuffledComesInItsOwnOrderWhenShuffleIsOffByThen() {
        val songs = lists[0]
        val order = listOf(CHOSEN) + songs.indices.filter { it != CHOSEN }.reversed()
        val queue = runBlocking { newQueue(songs, order) }
        val sender = stage.controller()
        sender.shuffleModeEnabled = false
        sender.setMediaItems(queue.items, 0, 0)
        sender.prepare()
        sender.play()
        stage.until("the list in its order") {
            stage.queue == songs.map(Track::id) && stage.player.isPlaying
        }
        assertEquals(songs[CHOSEN].id, stage.player.currentMediaItem?.mediaId)
    }

    private companion object {
        const val SIZE = 12
        const val CHOSEN = 3
        const val SETTLE_MS = 1_000L
    }
}
