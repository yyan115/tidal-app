package io.github.yyan115.opentune

import androidx.compose.ui.test.junit4.ComposeTestRule
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.ui.MainViewModel

/**
 * Seeks to [place] while another place is heard. The player leaves out a seek to the millisecond
 * that it plays, and then no new output opens. A song that plays comes to any place by itself, so a
 * test that looks at the outputs after a seek waits until the song is at another one.
 */
internal fun ComposeTestRule.seekFromElsewhere(model: MainViewModel, place: Long) {
    waitUntil(10_000) {
        runOnIdle {
            val at = checkNotNull(PlaybackService.openSession).player.currentPosition
            val elsewhere = at < place - 1_000 || at > place + 100
            if (elsewhere) model.seek(place)
            elsewhere
        }
    }
}
