package io.github.yyan115.opentune.ui

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.playback.pausesAtThePress

/**
 * A press on the card of Home while the screen does not know the queue yet. The card stands for
 * the saved queue then, so the press goes on with it once it is back, and plays [otherwise] when
 * there is none.
 */
@UnstableApi
fun MainViewModel.continueListening(otherwise: () -> Unit) = withPlayer { player ->
    if (player.mediaItemCount == 0) {
        otherwise()
    } else if (!player.pausesAtThePress) {
        togglePlay()
    }
}
