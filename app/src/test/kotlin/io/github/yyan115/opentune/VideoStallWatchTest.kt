package io.github.yyan115.opentune

import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.playback.VideoStallWatch
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock

/** The watch of a video whose output stands still, with a player that stays at one place. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class VideoStallWatchTest {
    private class Standing : SimpleBasePlayer(Looper.getMainLooper()) {
        override fun getState() = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlayWhenReady(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(Player.STATE_READY)
            .setPlaylist(listOf(MediaItemData.Builder("video").build()))
            // A position that is given as a number would go on by itself while the player plays.
            .setContentPositionMs(PositionSupplier.getConstant(5_000))
            .build()
    }

    private val looper = shadowOf(Looper.getMainLooper())
    private val heard = mutableListOf<Boolean>()
    private val watch = VideoStallWatch(Standing(), Handler(Looper.getMainLooper())) { heard += it }

    @After fun end() = watch.end()

    private fun pass(seconds: Long) = looper.idleFor(Duration.ofSeconds(seconds))

    @Test fun aVideoThatStaysStillIsNamed() {
        pass(7)
        assertEquals("Stops, and whether one came before", listOf(false), heard)
    }

    @Test fun aPhoneThatStoodStillIsNoStandingVideo() {
        pass(3)
        // The phone stands still for six seconds: no look at the output runs, and nothing plays.
        ShadowSystemClock.advanceBy(Duration.ofSeconds(6))
        pass(3)
        assertEquals("Stops, and whether one came before", emptyList<Boolean>(), heard)
    }
}
