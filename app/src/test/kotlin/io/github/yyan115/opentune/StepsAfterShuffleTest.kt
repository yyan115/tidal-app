package io.github.yyan115.opentune

import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.SWITCH_WAIT_MS
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A step on the queue right after shuffle was switched, before the screen shows the new order. It
 * is meant for the song that the listener saw at that place, and not for the one that the new order
 * has there.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class StepsAfterShuffleTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private val model get() = stage.model

    private val songs by lazy {
        stage.songs(SIZE).onEach(stage.app.library::save)
    }

    private val added by lazy {
        stage.songs(1).single().copy(id = "local:added").also(stage.app.library::save)
    }

    private val shown get() = model.state.value.playback.queue.map(Track::id)

    private val current get() = stage.player.currentMediaItem?.mediaId

    /** The queue that the screen showed when the listener took the step, and the song of it. */
    private class View(val queue: List<String>, val current: String?)

    private class Step(
        val name: String,
        val take: () -> Unit,
        /** What is wrong with the queue after the step, or null when it did what it says. */
        val fault: (View) -> String?
    )

    private fun steps() = listOf(
        Step("a tap on a row", { model.jumpTo(AT) }) { view ->
            "$current plays and not ${view.queue[AT]}".takeIf { current != view.queue[AT] }
        },
        Step("a removal", { model.removeQueue(AT) }) { view ->
            val left = view.queue - view.queue[AT]
            "the queue holds ${stage.queue}, without ${view.queue - stage.queue.toSet()}"
                .takeIf { stage.queue.sorted() != left.sorted() }
        },
        Step("a move", { model.moveQueue(AT, TO) }) { view ->
            "${stage.queue.getOrNull(TO)} is at the new place and not ${view.queue[AT]}"
                .takeIf { stage.queue.getOrNull(TO) != view.queue[AT] }
        },
        Step("Play next", { model.queue(added, next = true) }) { view -> behindTheSong(view) },
        Step("Add to queue", { model.queue(added) }) { view -> behindTheSong(view) }
    )

    private fun behindTheSong(view: View): String? {
        val after = stage.queue.getOrNull(stage.queue.indexOf(view.current) + 1)
        return "$after follows the song that plays, and not the added one"
            .takeIf { after != added.id || current != view.current }
    }

    /** Plays the list from a song in its middle, with shuffle set to [on] and all of it shown. */
    private fun ready(on: Boolean) {
        model.stopPlayback()
        stage.until("the queue is empty") { stage.player.mediaItemCount == 0 }
        stage.player.shuffleModeEnabled = false
        stage.until("shuffle off") { !model.state.value.playback.shuffle }
        model.play(songs, START)
        stage.until("the list plays") {
            shown == songs.map(Track::id) && stage.player.isPlaying
        }
        if (on) {
            model.toggleShuffle()
            stage.until("shuffle on") { shown != songs.map(Track::id) }
            // Two songs on, the song that plays has another place in the order from before.
            repeat(2) {
                val next = stage.player.currentMediaItemIndex + 1
                model.next()
                stage.until("the next song") { stage.player.currentMediaItemIndex == next }
            }
        }
        stage.pass(SETTLE_MS)
    }

    private fun table(minutes: Int) {
        stage.app.settings.update { it.copy(avoidRepeatMinutes = minutes) }
        val faults = mutableListOf<String>()
        for (on in listOf(false, true)) {
            // One tap on the button, and two taps in a row, which turn shuffle back.
            for (taps in 1..2) {
                for (step in steps()) {
                    ready(on)
                    val view = View(shown, current)
                    repeat(taps) { model.toggleShuffle() }
                    step.take()
                    stage.pass(SETTLE_MS)
                    val what = "shuffle ${if (on) "on" else "off"}, $taps taps, then ${step.name}"
                    step.fault(view)?.let { faults += "$what: $it" }
                    if (shown != stage.queue) faults += "$what: the screen shows another queue"
                }
            }
        }
        stage.app.settings.update { it.copy(avoidRepeatMinutes = 0) }
        assertEquals(emptyList<String>(), faults)
    }

    /**
     * The switch and the step come while the player service still reads the new list, so the switch
     * reaches the player only behind that list.
     */
    @Test fun aSwitchRightAfterANewListShowsWaitsForTheListToo() {
        val others = songs.map { it.copy(id = it.id + "-other") }.onEach(stage.app.library::save)
        val screen = CoroutineScope(Dispatchers.Unconfined)
        var whenItShows: (() -> Unit)? = null
        screen.launch {
            model.state.collect { state ->
                val act = whenItShows ?: return@collect
                if (state.playback.queue.firstOrNull()?.id?.endsWith("-other") != true) {
                    return@collect
                }
                whenItShows = null
                Handler(Looper.getMainLooper()).post(act)
            }
        }
        val faults = mutableListOf<String>()
        // The first song that the player held at each step.
        val held = mutableListOf<String>()
        // The added song is saved before the library is held.
        stage.app.library.save(added)
        try {
            for (step in steps()) {
                ready(false)
                var view: View? = null
                whenItShows = {
                    view = View(shown, shown.first())
                    held += stage.queue.first()
                    model.toggleShuffle()
                    step.take()
                }
                // The service looks the songs of a new list up beside the main thread, before it
                // gives the list to the player.
                whileNothingIsReadBesideTheMainThread {
                    model.play(others)
                    stage.until("the step is taken") { view != null }
                    stage.pass(SETTLE_MS)
                }
                stage.until("the new list") { stage.queue.first().endsWith("-other") }
                stage.pass(SETTLE_MS)
                val seen = checkNotNull(view)
                step.fault(seen)?.let { faults += "${step.name}: $it" }
                if (shown != stage.queue) faults += "${step.name}: the screen shows another queue"
            }
        } finally {
            screen.cancel()
        }
        assertEquals(
            "each step comes before the player has the list",
            emptyList<String>(),
            held.filter { it.endsWith("-other") }
        )
        assertEquals(emptyList<String>(), faults)
    }

    /**
     * A long write holds the library, and the shuffle reads the recent plays from it first, so the
     * new order comes much later than the answer of the player to the switch itself.
     */
    @Test fun aStepWaitsWhileAShuffleWaitsForTheLibrary() {
        stage.app.settings.update { it.copy(avoidRepeatMinutes = 60) }
        val faults = mutableListOf<String>()
        // The added song is saved before the library is held.
        stage.app.library.save(added)
        for (step in steps()) {
            ready(false)
            val view = View(shown, current)
            whileTheLibraryIsBusy {
                model.toggleShuffle()
                step.take()
                stage.pass(SETTLE_MS)
            }
            stage.until("${step.name}: the new order") { shown != songs.map(Track::id) }
            stage.pass(SETTLE_MS)
            step.fault(view)?.let { faults += "${step.name}: $it" }
            if (shown != stage.queue) faults += "${step.name}: the screen shows another queue"
        }
        stage.app.settings.update { it.copy(avoidRepeatMinutes = 0) }
        assertEquals(emptyList<String>(), faults)
    }

    /** Takes every thread that reads and writes beside the main thread while [work] runs. */
    private fun whileNothingIsReadBesideTheMainThread(work: () -> Unit) {
        val free = CountDownLatch(1)
        val threads = maxOf(IO_THREADS, Runtime.getRuntime().availableProcessors())
        val taken = CountDownLatch(threads)
        val scope = CoroutineScope(Dispatchers.IO)
        repeat(threads) {
            scope.launch {
                taken.countDown()
                free.await(1, TimeUnit.MINUTES)
            }
        }
        try {
            taken.await()
            work()
        } finally {
            free.countDown()
        }
    }

    private fun whileTheLibraryIsBusy(work: () -> Unit) {
        val holding = CountDownLatch(1)
        val free = CountDownLatch(1)
        val writer = thread {
            synchronized(stage.app.library) {
                holding.countDown()
                free.await(1, TimeUnit.MINUTES)
            }
        }
        try {
            holding.await()
            work()
        } finally {
            free.countDown()
            writer.join()
        }
    }

    /**
     * A car turns shuffle off again at once, so the answer that the screen waits for does not come.
     */
    @Test fun aStepAndAPauseGoAheadWhenAnotherDeviceSwitchesBack() {
        ready(false)
        val view = View(shown, current)
        stage.player.addListener(object : Player.Listener {
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                if (!shuffleModeEnabled) return
                stage.player.removeListener(this)
                stage.player.shuffleModeEnabled = false
            }
        })
        model.toggleShuffle()
        model.removeQueue(AT)
        model.togglePlay()
        stage.pass(SWITCH_WAIT_MS + SETTLE_MS)
        assertEquals(null, steps()[REMOVAL].fault(view))
        assertFalse("paused", stage.player.playWhenReady)
    }

    // Fixes: Another song removed, moved or played when the queue was touched right after Shuffle
    @Test fun aStepRightAfterShuffleIsTakenOnTheSongThatWasShown() = table(minutes = 0)

    // Fixes the kind (table): Another song removed, moved or played when the queue was touched right after Shuffle
    @Test fun aStepWaitsAlsoForAShuffleThatReadsTheRecentPlaysFirst() = table(minutes = 60)

    private companion object {
        const val SIZE = 40
        const val START = 3
        const val AT = 8
        const val TO = 6
        const val SETTLE_MS = 1_000L

        /** The place of the removal among the steps. */
        const val REMOVAL = 1

        /** The most threads that Dispatchers.IO uses at once. */
        const val IO_THREADS = 64
    }
}
