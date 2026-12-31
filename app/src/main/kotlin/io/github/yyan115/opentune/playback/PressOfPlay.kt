package io.github.yyan115.opentune.playback

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util

/**
 * Whether the button of play pauses at the next press, and so is named and drawn as a pause. A
 * player that loads a song, or that waits while another app speaks, is set to play although nothing
 * is heard, and the press stops it. A player that has ended, or that stopped on an error, starts.
 */
val Player.pausesAtThePress: Boolean
    @OptIn(UnstableApi::class)
    get() = !Util.shouldShowPlayButton(this, false)
