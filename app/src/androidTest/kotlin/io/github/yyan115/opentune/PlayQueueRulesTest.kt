package io.github.yyan115.opentune

import android.content.ComponentName
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Generated
import io.github.yyan115.opentune.core.QueueOrder
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.playback.manualMarks
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Whatever a listener does to the play queue, and in whatever order, the right songs stay: none is lost, none is doubled, the song that plays stays the
 * same until it is skipped or removed, and shuffle moves only what comes later. The steps are the ones of the app, on the player of the app.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlayQueueRulesTest {
    @get:Rule(order = -2)
    val emptyPlayer = EmptyPlayer()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private lateinit var player: MediaController

    @Before fun connect() {
        player =
            MediaController.Builder(
                app,
                SessionToken(app, ComponentName(app, PlaybackService::class.java))
            ).buildAsync().get(20, TimeUnit.SECONDS)
    }

    @After fun release() {
        instrumentation.runOnMainSync {
            player.shuffleModeEnabled = false
            player.clearMediaItems()
            player.release()
        }
    }

    private sealed interface Step
    private data class Queue(val song: Int, val next: Boolean) : Step

    /** The numbers are places in hundredths of the queue, so that a step fits a queue of any length. */
    private data class Remove(val at: Int) : Step
    private data class Move(val from: Int, val to: Int) : Step
    private data class Jump(val to: Int) : Step
    private data object Shuffle : Step

    private val steps: Arb<Step> = arbitrary { source ->
        val random = source.random
        when (random.nextInt(8)) {
            0, 1 -> Queue(random.nextInt(SONGS), random.nextBoolean())
            2 -> Remove(random.nextInt(100))
            3, 4 -> Move(random.nextInt(100), random.nextInt(100))
            5 -> Jump(random.nextInt(100))
            else -> Shuffle
        }
    }

    private fun song(index: Int) = Track("q$index", "Queue $index", "Artist")

    /** What the queue holds: the songs in order, the place of the one that plays, and the marks of the ones added by hand. */
    private data class State(val songs: List<String>, val current: Int, val manual: List<Boolean>) {
        val playing get() = songs.getOrNull(current)
    }

    private fun Player.state() = State(
        List(mediaItemCount) {
            getMediaItemAt(it).mediaId
        },
        currentMediaItemIndex,
        manualMarks()
    )

    /**
     * The state once the player has answered. The controller shows a change at once, and the player in the service follows, such as with the new order
     * of a shuffled queue. Both hold the same queue when the change is done.
     */
    private fun state(): State {
        val end = System.currentTimeMillis() + 10_000
        while (true) {
            var shown: State? = null
            var held: State? = null
            var sameShuffle = false
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                val inService = checkNotNull(PlaybackService.openSession).player
                shown = player.state()
                held = inService.state()
                sameShuffle =
                    player.shuffleModeEnabled == inService.shuffleModeEnabled
            }
            if (sameShuffle && shown == held) return checkNotNull(shown)
            check(System.currentTimeMillis() < end) {
                "The player holds $held, and the app shows $shown"
            }
            Thread.sleep(5)
        }
    }

    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)

    @Test fun noSongIsLostOrDoubled() = runBlocking<Unit> {
        // The same song may stand in a queue twice, so the numbers repeat.
        checkAll(
            Generated.onAndroid(60),
            Arb.list(
                arbitrary {
                    it.random.nextInt(SONGS)
                },
                1..15
            ),
            Arb.list(
                steps,
                1..20
            )
        ) { songs, series ->
            main {
                player.shuffleModeEnabled = false
                player.setMediaItems(songs.map { app.sources.unresolved(song(it)) })
            }
            var before = state()
            assertEquals(songs.map { "q$it" }, before.songs)
            var ordered: List<String>? = null
            for ((index, step) in series.withIndex()) {
                val where = "after step ${index + 1} of $series on $songs"
                val size = before.songs.size
                if (size == 0) break
                fun place(hundredth: Int) = hundredth * size / 100
                when (step) {
                    is Queue -> {
                        val at = QueueOrder.insertIndex(before.manual, before.current, step.next)
                        main {
                            player.addMediaItem(
                                QueueOrder.insertIndex(
                                    player.manualMarks(),
                                    player.currentMediaItemIndex,
                                    step.next
                                ),
                                app.sources.unresolved(song(step.song), manual = true)
                            )
                        }
                        val after = state()
                        assertEquals(
                            where,
                            before.songs.toMutableList().apply {
                                add(at, "q${step.song}")
                            },
                            after.songs
                        )
                        assertEquals(where, before.current, after.current)
                        ordered = null
                    }

                    is Remove -> {
                        val at = place(step.at)
                        main { player.removeMediaItem(at) }
                        val after = state()
                        assertEquals(
                            where,
                            before.songs.toMutableList().apply {
                                removeAt(at)
                            },
                            after.songs
                        )
                        if (at != before.current) assertEquals(where, before.playing, after.playing)
                        ordered = null
                    }

                    is Move -> {
                        val from = place(step.from)
                        val to = place(step.to)
                        main { player.moveMediaItem(from, to) }
                        val after = state()
                        assertEquals(
                            where,
                            before.songs.toMutableList().apply {
                                add(to, removeAt(from))
                            },
                            after.songs
                        )
                        assertEquals(where, before.playing, after.playing)
                        ordered = null
                    }

                    is Jump -> {
                        val to = place(step.to)
                        main { player.seekToDefaultPosition(to) }
                        val after = state()
                        assertEquals(where, before.songs, after.songs)
                        assertEquals(where, to, after.current)
                    }

                    Shuffle -> {
                        var on = false
                        main {
                            on = !player.shuffleModeEnabled
                            player.shuffleModeEnabled = on
                        }
                        val after = state()
                        assertEquals(where, before.songs.sorted(), after.songs.sorted())
                        assertEquals(where, before.playing, after.playing)
                        if (on) {
                            val held =
                                before.current + 1 +
                                    QueueOrder.leadingManual(before.manual, before.current)
                            assertEquals(
                                "The songs up to the last one that was added by hand keep their places, $where",
                                before.songs.take(held),
                                after.songs.take(held)
                            )
                            ordered = before.songs
                        } else {
                            ordered?.let {
                                if (before.manual.none { mark ->
                                        mark
                                    }
                                ) {
                                    assertEquals(
                                        "The order from before shuffle comes back, $where",
                                        it,
                                        after.songs
                                    )
                                }
                                ordered =
                                    null
                            }
                        }
                    }
                }
                before = state()
            }
        }
    }

    private companion object {
        const val SONGS = 12
    }
}
