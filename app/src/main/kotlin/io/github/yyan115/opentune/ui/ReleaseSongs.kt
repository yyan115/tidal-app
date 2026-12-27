package io.github.yyan115.opentune.ui

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.isDevicePlaylist
import io.github.yyan115.opentune.data.Fault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The songs of [release] for its page: from the library for a playlist of the device, and from
 * TIDAL for every other one, which leaves a copy in the library. In offline mode the page shows
 * the songs of that copy that are on the device, and the result is null when none of them is.
 */
@UnstableApi
internal suspend fun OpenTuneApp.songsOf(release: Release, offline: Boolean): List<Track>? {
    val account = tidal.accountId
    val copy = "release:${release.type}:${release.id}"
    return when {
        release.isDevicePlaylist -> withContext(Dispatchers.IO) {
            library.playlistTracks(release.id)
        }

        offline -> withContext(Dispatchers.IO) {
            val cached = library.cache(account, copy)?.let {
                debugLog.readOrNull(
                    Fault.CACHE_UNREADABLE,
                    "${release.type.name.lowercase()} songs"
                ) { JsonCodec.decodeTracks(it) }
            }
            val saved = library.localTracks()
            val byId = saved.associateBy(Track::id)
            val songs = cached?.mapNotNull { byId[it.id] }
                ?: saved.filter { release.type == ReleaseType.ALBUM && it.albumId == release.id }
            // Songs that are not on the device are no reason to call the list empty.
            songs.takeIf { it.isNotEmpty() || cached?.isEmpty() == true }
        }

        else -> tidal.allTracks(release).also { tracks ->
            withContext(Dispatchers.IO) {
                library.cache(account, copy, JsonCodec.encodeTracks(tracks))
            }
        }
    }
}
