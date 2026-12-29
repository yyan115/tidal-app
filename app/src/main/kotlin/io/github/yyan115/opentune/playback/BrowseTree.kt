package io.github.yyan115.opentune.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.SavedTracks
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.mayLoadPicture

/**
 * The library that cars and Bluetooth devices can browse: recent plays, saved tracks, albums,
 * playlists and downloads. Lists come from the device cache first, so browsing works without a
 * connection.
 */
@UnstableApi
class BrowseTree(private val app: OpenTuneApp) {
    fun root(): MediaItem = folder(ROOT, app.getString(R.string.app_name))

    fun isFolder(id: String) =
        id == ROOT || id in TOP || id.startsWith("album:") || id.startsWith("playlist:") ||
            id.startsWith("lp:")

    fun item(id: String): MediaItem? = when {
        id == ROOT -> root()

        entry(id) != null -> entry(id)?.let { (parent, track) ->
            app.library.get(track)?.let { listed(parent, app.sources.unresolved(it)) }
        }

        id in TOP -> folder(id, topTitle(id))

        id.startsWith("album:") || id.startsWith(
            "playlist:"
        ) || id.startsWith("lp:") -> folder(id, id.substringAfter(':'))

        else -> app.library.get(id)?.let(app.sources::unresolved)
    }

    /**
     * The items of a folder. A song of a list carries the list in its id, so that a song picked in
     * a car plays with the rest of its list, as on the phone. [queue] gives the songs of the list
     * for the player.
     */
    suspend fun children(parentId: String): List<MediaItem> = when {
        parentId == ROOT -> TOP.map { folder(it, topTitle(it)) }

        parentId == ALBUMS -> releases("albums", "album")

        parentId == PLAYLISTS -> app.library.playlists().map {
            folder(
                "lp:${it.id}",
                it.title,
                app.resources.getQuantityString(
                    R.plurals.track_count,
                    it.trackIds.size,
                    it.trackIds.size
                )
            )
        } + releases("playlists", "playlist")

        else -> songsOf(parentId).map { listed(parentId, it) }
    }

    /**
     * The songs of the list [parentId] for the player, with the song [trackId] as the one to start
     * with, or null when it is not in the list.
     */
    suspend fun queue(parentId: String, trackId: String): Pair<List<MediaItem>, Int>? {
        val songs = songsOf(parentId)
        val start = songs.indexOfFirst { it.mediaId == trackId }
        return if (start < 0) null else songs to start
    }

    private suspend fun songsOf(parentId: String): List<MediaItem> = when {
        parentId == RECENT -> tracks(app.library.recent())

        parentId == FAVORITES -> tracks(
            SavedTracks.merge(
                app.library.favorites(),
                cached("favorites"),
                app.library.pendingFavorites(app.tidal.accountId)
            )
        )

        parentId == DOWNLOADS -> tracks(app.library.localTracks())

        parentId.startsWith("album:") -> {
            val id = parentId.removePrefix("album:")
            tracks(
                if (online()) {
                    remote(parentId) {
                        app.tidal.allTracks(Release(id, "", "", type = ReleaseType.ALBUM))
                    }
                } else {
                    app.library.localTracks().filter { it.albumId == id }
                }
            )
        }

        parentId.startsWith("playlist:") -> tracks(
            if (online()) {
                remote(parentId) {
                    app.tidal.allTracks(
                        Release(
                            parentId.removePrefix("playlist:"),
                            "",
                            "",
                            type = ReleaseType.PLAYLIST
                        )
                    )
                }
            } else {
                emptyList()
            }
        )

        parentId.startsWith(
            "lp:"
        ) -> tracks(app.library.playlistTracks(parentId.removePrefix("lp:")))

        else -> emptyList()
    }

    /** A list from TIDAL. When TIDAL fails, the car shows an empty list and the log says why. */
    private suspend fun remote(parentId: String, load: suspend () -> List<Track>): List<Track> =
        try {
            load()
        } catch (error: java.io.IOException) {
            app.debugLog.fault(
                io.github.yyan115.opentune.data.Fault.CAR_BROWSE_FAILED,
                parentId.substringBefore(':'),
                error
            )
            emptyList()
        } catch (error: io.github.yyan115.opentune.core.ServiceException) {
            app.debugLog.fault(
                io.github.yyan115.opentune.data.Fault.CAR_BROWSE_FAILED,
                parentId.substringBefore(':'),
                error
            )
            emptyList()
        }

    /** The song [item] as an entry of the list [parentId]: its id holds both. */
    private fun listed(parentId: String, item: MediaItem): MediaItem =
        item.buildUpon().setMediaId("$ENTRY$parentId$SEPARATOR${item.mediaId}").build()

    suspend fun search(query: String): List<MediaItem> {
        val local = (
            app.library.localTracks() + app.library.favorites() + app.library.recent()
            ).filter {
            it.title.contains(query, true) || it.artist.contains(query, true) ||
                it.album.contains(query, true)
        }
        val remote = if (online()) {
            runCatching { app.tidal.search(query).tracks }.getOrElse {
                if (it is kotlinx.coroutines.CancellationException) throw it
                app.debugLog.fault(
                    io.github.yyan115.opentune.data.Fault.SEARCH_FAILED,
                    "car search",
                    it
                )
                emptyList()
            }
        } else {
            emptyList()
        }
        return tracks((local + remote).distinctBy(Track::id).take(MAX_SEARCH_RESULTS))
    }

    /**
     * Replaces a bare request from a controller by the full queue item. An entry of a list stands
     * for its song.
     */
    fun resolve(item: MediaItem): MediaItem {
        if (item.localConfiguration != null) return item
        val id = entry(item.mediaId)?.second ?: item.mediaId
        return app.library.get(id)?.let(app.sources::unresolved) ?: item
    }

    private fun topTitle(id: String): String = app.getString(
        when (id) {
            RECENT -> R.string.home_recently_played
            FAVORITES -> R.string.label_tracks
            ALBUMS -> R.string.label_albums
            PLAYLISTS -> R.string.label_playlists
            else -> R.string.nav_device
        }
    )

    private fun online() = app.tidal.signedIn && !app.settings.state.value.offline

    private fun cached(kind: String): List<Track> = app.library.cache(app.tidal.accountId, kind)
        ?.let {
            app.debugLog.readOrNull(
                io.github.yyan115.opentune.data.Fault.CACHE_UNREADABLE,
                "car $kind"
            ) { JsonCodec.decodeTracks(it) }
        }.orEmpty()

    private fun releases(kind: String, prefix: String): List<MediaItem> =
        app.library.cache(app.tidal.accountId, kind)?.let {
            app.debugLog.readOrNull(
                io.github.yyan115.opentune.data.Fault.CACHE_UNREADABLE,
                "car $kind"
            ) { JsonCodec.decodeReleases(it) }
        }.orEmpty().map {
            folder("$prefix:${it.id}", it.title, it.artist.ifBlank { null }, it.artwork)
        }

    private fun tracks(list: List<Track>): List<MediaItem> {
        // A car or a headset cannot grey a track out, so it lists only the tracks that may play.
        val capped = io.github.yyan115.opentune.core.AiContent.playable(
            list.filterNot(Track::isMissingFile),
            app.settings.state.value.allowAiContent
        ).take(MAX_TRACKS)
        app.library.saveAll(capped)
        return capped.map(app.sources::unresolved)
    }

    private fun folder(
        id: String,
        title: String,
        subtitle: String? = null,
        artwork: String? = null
    ) = MediaItem.Builder().setMediaId(id).setMediaMetadata(
        MediaMetadata.Builder().setTitle(title).setSubtitle(
            subtitle
        ).setArtworkUri(
            artwork?.takeIf(::mayLoadPicture)?.let(Uri::parse)
        ).setIsBrowsable(true).setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED).build()
    ).build()

    companion object {
        private const val ENTRY = "in:"
        private const val SEPARATOR = "|"

        /** The list and the song of an entry of a list, or null for any other id. */
        fun entry(id: String): Pair<String, String>? {
            if (!id.startsWith(ENTRY)) return null
            val rest = id.removePrefix(ENTRY)
            // A list id never holds the separator, and the id of a file may, so the first one
            // splits.
            val at = rest.indexOf(SEPARATOR)
            return if (at <= 0 || at == rest.length - 1) {
                null
            } else {
                rest.substring(0, at) to rest.substring(at + 1)
            }
        }

        const val ROOT = "root"
        const val RECENT = "recent"
        const val FAVORITES = "favorites"
        const val ALBUMS = "albums"
        const val PLAYLISTS = "playlists"
        const val DOWNLOADS = "downloads"
        private val TOP = listOf(RECENT, FAVORITES, ALBUMS, PLAYLISTS, DOWNLOADS)

        /** The lists that the root offers. */
        val LISTS: List<String> get() = TOP
        private const val MAX_TRACKS = 300
        private const val MAX_SEARCH_RESULTS = 30
    }
}
