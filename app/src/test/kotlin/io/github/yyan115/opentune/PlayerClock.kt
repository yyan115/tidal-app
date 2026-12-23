package io.github.yyan115.opentune

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.test.utils.FakeClock
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import java.io.File

/**
 * The clock of the players of a test, for a test that builds its players itself. It moves only when
 * the test moves it. A clock that moves by itself runs on while the thread of the test waits for
 * the processor: the position of the player is seconds ahead then, and what the player said on the
 * way has not reached the test. Here the players do all the work of a step, and the test hears of
 * it, before the next step comes. So a test is the same every time.
 *
 * [PlayerHarness] does the same for the player with outputs that record.
 */
@UnstableApi
class PlayerClock {
    /** The clock that a player of the test is built with. */
    val fake = FakeClock(false)
    private val loads = PlayerLoads()
    private val players = mutableListOf<ExoPlayer>()

    /** The sources that a player of the test is built with. The songs load on its thread. */
    fun sources(context: Context): MediaSource.Factory =
        DefaultMediaSourceFactory(context).setDownloadExecutor { loads }

    /**
     * Gives the song in [file] to [player], which has the clock [fake]. The [sources] are for a
     * player that is not built with sources of its own.
     */
    fun load(player: ExoPlayer, file: File, sources: MediaSource.Factory? = null) {
        check(player.clock === fake) { "The player has another clock" }
        // The load of a longer file stops until the player lets it go on, and the player waits for
        // the load, which runs on its thread.
        check(file.length() < ProgressiveMediaSource.DEFAULT_LOADING_CHECK_INTERVAL_BYTES) {
            "${file.name} is too long to load in one piece"
        }
        players += player
        val song = MediaItem.fromUri(Uri.fromFile(file))
        if (sources == null) {
            player.setMediaItem(song)
        } else {
            player.setMediaSource(sources.createMediaSource(song))
        }
        player.prepare()
    }

    /** Moves the clock until [condition] holds. */
    fun until(what: String, condition: () -> Boolean) {
        handled()
        var waited = 0L
        while (!condition()) {
            check(waited < MOST_MS) { "After $MOST_MS ms of the clock: $what" }
            waited += STEP_MS
            tick(STEP_MS)
        }
    }

    /** Lets [ms] of the clock pass, so that the players do what they still have to do. */
    fun pass(ms: Long) = repeat((ms / LONG_STEP_MS).toInt()) { tick(LONG_STEP_MS) }

    /** The players handle every command that they were given, and the test hears of it. */
    fun handled() = players.filterNot { it.isReleased }
        .forEach(TestPlayerRunHelper::runUntilPendingCommandsAreFullyHandled)

    private fun tick(ms: Long) {
        fake.advanceTime(ms)
        handled()
    }

    companion object {
        /** The player works every 10 ms, so it has one round of work in each step. */
        private const val STEP_MS = 10L
        private const val LONG_STEP_MS = 100L
        private const val MOST_MS = 10_000L
    }
}
