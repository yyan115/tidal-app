package io.github.yyan115.opentune.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.Track

private val TrackSaver = Saver<Track?, String>(
    save = { it?.let { track -> JsonCodec.encodeTracks(listOf(track)) } },
    restore = { JsonCodec.decodeTracks(it).firstOrNull() }
)

private val ReleaseSaver = Saver<Release?, String>(
    save = { it?.let { release -> JsonCodec.encodeReleases(listOf(release)) } },
    restore = { JsonCodec.decodeReleases(it).firstOrNull() }
)

/**
 * The song that a menu or a question is about, or null while there is none. It stays when Android
 * builds the screen again, so that the menu or the question stays with it.
 */
@Composable
internal fun rememberAskedTrack(): MutableState<Track?> =
    rememberSaveable(stateSaver = TrackSaver) { mutableStateOf<Track?>(null) }

/** The playlist or folder that a question is about, as [rememberAskedTrack] keeps a song. */
@Composable
internal fun rememberAskedRelease(): MutableState<Release?> =
    rememberSaveable(stateSaver = ReleaseSaver) { mutableStateOf<Release?>(null) }
