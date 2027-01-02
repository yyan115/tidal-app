package io.github.yyan115.opentune.playback

import android.os.Handler
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.StallDetector

/**
 * Looks at a video that plays, as the player service looks at a song. A USB device that stops
 * responding leaves the output standing still without an error. [stoodStill] hears of it, and
 * whether the video stood still before. The object lives on the thread of [handler].
 */
@UnstableApi
class VideoStallWatch(
    private val player: Player,
    private val handler: Handler,
    private val stoodStill: (again: Boolean) -> Unit
) : Runnable,
    Player.Listener {
    private val stall = StallDetector()
    private var stood = false
    private var looked = SystemClock.elapsedRealtime()

    init {
        player.addListener(this)
        handler.postDelayed(this, LOOK_MS)
    }

    override fun run() {
        // The next look is planned first, so that an end of this one takes it back.
        handler.postDelayed(this, LOOK_MS)
        val playing = player.playWhenReady && player.playbackState == Player.STATE_READY &&
            player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
        val now = SystemClock.elapsedRealtime()
        // A look that comes late means that the phone stood still, and the video with it.
        if (now - looked > LATE_LOOK_MS) stall.reset(now)
        looked = now
        stall.moved(player.currentPosition * 1_000, now)
        if (!stall.stalled(playing, now)) return
        stall.reset(now)
        val again = stood
        stood = true
        stoodStill(again)
    }

    // A move to a place close by is no step of the output.
    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int
    ) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK) stall.reset(SystemClock.elapsedRealtime())
    }

    fun end() {
        handler.removeCallbacks(this)
        player.removeListener(this)
    }

    private companion object {
        const val LOOK_MS = 1_000L

        /** A look that comes this long after the one before comes after a stop of the phone. */
        const val LATE_LOOK_MS = 2_000L
    }
}
