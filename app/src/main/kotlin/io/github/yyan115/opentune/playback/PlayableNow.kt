package io.github.yyan115.opentune.playback

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.Track

/**
 * The songs of [list] that can play at all: none whose file is gone, and in offline mode only those
 * that are on the device, which are given as the library holds them. It reads the library, so it
 * is not for the main thread.
 */
@UnstableApi
fun OpenTuneApp.playableNow(list: List<Track>): List<Track> {
    val there = list.filterNot(Track::isMissingFile)
    if (!settings.state.value.offline) return there
    val onDevice = library.localTracks().associateBy(Track::id)
    return there.mapNotNull { onDevice[it.id] }
}
