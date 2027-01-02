package io.github.yyan115.opentune.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.Track

/**
 * The saved record of [track], which knows whether the song is on the device. A song in a queue or
 * in a list from TIDAL is a copy from the time it was made, so it does not know about a download
 * that finished after that. Every screen that shows or decides by the state of a song reads this
 * record.
 */
fun AppState.current(track: Track): Track = local.firstOrNull { it.id == track.id } ?: track

/** The saved records of [tracks], see [current]. A long list costs one pass over the library. */
fun AppState.current(tracks: List<Track>): List<Track> {
    if (tracks.isEmpty()) return tracks
    val saved = local.associateBy(Track::id)
    return tracks.map { saved[it.id] ?: it }
}

/**
 * [track] as it is heard. A download whose file is away or gone is streamed, and no file of it
 * plays then.
 */
@androidx.media3.common.util.UnstableApi
@Composable
fun asHeard(track: Track): Track {
    val app = LocalContext.current.applicationContext as OpenTuneApp
    val streamed = app.sources.streamsInPlaceOfItsFile(track.id)
    return if (streamed) track.copy(localUri = null) else track
}

/** The song that plays, as its saved record. */
val AppState.playingTrack: Track? get() = playback.track?.let { current(it) }
