package io.github.yyan115.opentune.ui

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.LibraryList
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.data.Fault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val FOLDER = "folder:"
private const val LOADS_WHILE_CHANGING = 3

/** What the listener did with [playlist]: it is [there] or gone, and [added] when it is new. */
internal data class PlaylistChange(
    val playlist: Release,
    val there: Boolean = true,
    val added: Boolean = false
)

/**
 * The copies of the lists of the account on the device, which offline mode, the next start and a
 * car read. A load of the library writes them, and so does each change of the listener, because
 * the app takes its own change as known and loads nothing after it. The writes run one after the
 * other as part of the work for the account, and no tap waits for them.
 */
@UnstableApi
internal class LibraryCopies(private val app: OpenTuneApp, private val work: AccountWork) {
    private val writing = Mutex()
    private val changed = IntArray(LibraryList.entries.size)

    /** How often the listener changed [list] since the start. */
    fun changes(list: LibraryList): Int = changed[list.ordinal]

    /**
     * Hands [show] the rows that [load] gives, and writes them as the copy [name]. The answer can
     * be older than a change of [list] by the listener, so it is asked for again when they changed
     * it in the meantime. Nothing runs between that look and [show], because both are on the main
     * thread. The copy gets what the screens hold by then, which [rows] gives. A list that the
     * listener keeps changing is taken as it is.
     */
    suspend fun load(
        list: LibraryList,
        name: String,
        load: suspend () -> List<Release>,
        show: (List<Release>) -> Unit,
        rows: () -> List<Release>?
    ) {
        val account = app.tidal.accountId
        for (attempt in 1..LOADS_WHILE_CHANGING) {
            val before = changes(list)
            val loaded = load()
            if (changes(list) != before && attempt < LOADS_WHILE_CHANGING) continue
            show(loaded)
            break
        }
        writing.withLock {
            val now = rows() ?: return
            withContext(Dispatchers.IO) {
                app.library.cache(account, name, JsonCodec.encodeReleases(now))
            }
        }
    }

    /**
     * Writes [list] as [state] shows it. A change of a playlist, [change], goes into every folder
     * that is kept, also into one that the state does not hold. A list that did not load is left
     * out, because its copy would hold the change alone. A copy that cannot be written goes into
     * the log, and the change itself stands.
     */
    fun keep(state: AppState, list: LibraryList, change: PlaylistChange? = null) {
        changed[list.ordinal]++
        if (list !in state.library.known) return
        val account = app.tidal.accountId
        val _ = work.launch {
            writing.withLock {
                try {
                    withContext(Dispatchers.IO) { write(account, state, list, change) }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    app.debugLog.fault(Fault.LIBRARY_WRITE_FAILED, "copy of $list", error)
                }
            }
        }
    }

    private fun write(
        account: String,
        state: AppState,
        list: LibraryList,
        change: PlaylistChange?
    ) {
        fun save(name: String, rows: List<Release>) =
            app.library.cache(account, name, JsonCodec.encodeReleases(rows))
        when (list) {
            LibraryList.Albums -> save("albums", state.albums)

            LibraryList.Artists -> save("artists", state.artists)

            LibraryList.Playlists -> {
                save("playlists", state.playlists)
                for ((id, rows) in state.folders) save(FOLDER + id, rows)
                if (change != null) keepClosedFolders(account, state.folders.keys, change)
            }

            // The saved tracks have a copy with everything that a song holds.
            LibraryList.Favorites -> Unit
        }
    }

    /** The kept folders that the screens do not hold take the change as well. */
    private fun keepClosedFolders(account: String, open: Set<String>, change: PlaylistChange) {
        for (name in app.library.cacheKinds(account, FOLDER)) {
            val id = name.removePrefix(FOLDER)
            if (id in open) continue
            val kept = app.library.cache(account, name)?.let { text ->
                app.debugLog.readOrNull(Fault.CACHE_UNREADABLE, "folder") {
                    JsonCodec.decodeReleases(text)
                }
            } ?: continue
            val next = kept.changed(change, top = id == TidalClient.ROOT_FOLDER)
            if (next != kept) app.library.cache(account, name, JsonCodec.encodeReleases(next))
        }
    }
}

/**
 * The state with [change] in the lists of the folders, which the tab of the playlists shows. A
 * list that did not load stays unknown.
 */
internal fun AppState.withPlaylistInFolders(change: PlaylistChange) = copy(
    folders = folders.mapValues { (folder, rows) ->
        rows.changed(change, top = folder == TidalClient.ROOT_FOLDER)
    }
)

/**
 * The rows of a folder after [change]. A playlist that the folder holds keeps its place in it
 * unless its name changes, and one that is new goes to the [top] level.
 */
private fun List<Release>.changed(change: PlaylistChange, top: Boolean): List<Release> {
    val playlist = change.playlist
    return when {
        !change.there -> filterNot { it.id == playlist.id }
        any { it.id == playlist.id } -> withNamed(playlist)
        change.added && top -> withNamed(playlist)
        else -> this
    }
}

/**
 * The rows with [playlist] at the place of its name, or where it was with the same name. TIDAL
 * sends a folder in the order of the names.
 */
private fun List<Release>.withNamed(playlist: Release): List<Release> {
    if (any { it.id == playlist.id && it.title == playlist.title }) {
        return map { if (it.id == playlist.id) playlist else it }
    }
    val others = filterNot { it.id == playlist.id }
    val after = others.indexOfFirst { it.title.compareTo(playlist.title, ignoreCase = true) > 0 }
    val place = if (after < 0) others.size else after
    return others.take(place) + playlist + others.drop(place)
}
