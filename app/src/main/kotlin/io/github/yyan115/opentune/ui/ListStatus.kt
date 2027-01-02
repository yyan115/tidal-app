package io.github.yyan115.opentune.ui

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.LibraryFreshness
import io.github.yyan115.opentune.core.LibraryList
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track

/**
 * What the app knows of a list. Only a list that is [Known] is counted or called empty. While it
 * loads the page waits, and a list that did not come is not an empty one.
 */
sealed interface ListStatus {
    /** The list is on its way. */
    data object Loading : ListStatus

    /** The list did not come. [message] says why, or is null when the reason is not known. */
    data class Failed(val message: String?) : ListStatus

    /** The app is in offline mode and has no copy of the list. */
    data object Offline : ListStatus

    /** The app has the list, which can be empty. */
    data object Known : ListStatus
}

/**
 * What the app knows of the library. [read] is true once the library of the device and the copies
 * of the lists of the account were read. [known] names the lists of the account that the app has,
 * from its copy or from TIDAL. [error] says why the last load of the library failed.
 * [missingFolders] holds the playlist folders whose list is not there, each with the reason.
 */
data class LibraryState(
    /** Whether a reading of the library on the phone has ended. */
    val read: Boolean = false,
    val known: Set<LibraryList> = emptySet(),
    val error: String? = null,
    val missingFolders: Map<String, ListStatus> = emptyMap(),
    /** Whether the last reading failed, so that the lists of the screens are not the library. */
    val failed: Boolean = false
) {
    /** Whether the lists of the screens show what the library holds. */
    val listed get() = read && !failed
}

/** The state once the app has the list [list] of the account. */
internal fun AppState.knows(list: LibraryList) =
    copy(library = library.copy(known = library.known + list))

/**
 * The state with the copies of the lists of the account that the last load left: the lists by their
 * names, the playlists at the top level as [top], and [tracks] when there is one of the saved
 * tracks, which the caller holds. A list without a copy, null, is not known.
 */
internal fun AppState.withCopies(
    tracks: Boolean,
    copies: Map<LibraryList, List<Release>?>,
    top: List<Release>?
): AppState {
    val known = copies.filterValues { it != null }.keys
    val state = copy(
        albums = copies[LibraryList.Albums].orEmpty(),
        artists = copies[LibraryList.Artists].orEmpty(),
        playlists = copies[LibraryList.Playlists].orEmpty(),
        library = library.copy(
            known = library.known + known + listOfNotNull(LibraryList.Favorites.takeIf { tracks })
        )
    )
    // A list that TIDAL sent in the meantime is newer than its copy.
    val outdated = top == null || TidalClient.ROOT_FOLDER in folders
    return if (outdated) state else state.withFolder(TidalClient.ROOT_FOLDER, top)
}

/** The state while the library loads. The list of the playlists at the top level comes with it. */
internal fun AppState.whileLibraryLoads() = copy(
    syncing = true,
    library = library.copy(
        error = null,
        missingFolders = library.missingFolders - TidalClient.ROOT_FOLDER
    )
)

/** The state with the list of the playlist folder with the id [folder]. */
internal fun AppState.withFolder(folder: String, list: List<Release>) = copy(
    folders = folders + (folder to list),
    library = library.copy(missingFolders = library.missingFolders - folder)
)

/**
 * The state after the list of the playlist folder with the id [folder] did not come, for the
 * reason [why]. A list from before stays. Null means that the app asks for the list now.
 */
internal fun AppState.withoutFolder(folder: String, why: ListStatus?): AppState {
    val others = library.missingFolders - folder
    val missing = if (why == null || folder in folders) others else others + (folder to why)
    return copy(library = library.copy(missingFolders = missing))
}

/**
 * What the app knows of the list on the tab with the number [filter] of the library, with the page
 * of the mixes as [mixes] holds it and the playlist folder with the id [folder] open.
 */
internal fun AppState.statusOf(
    filter: Int,
    mixes: PageUi?,
    folder: String = TidalClient.ROOT_FOLDER
): ListStatus = when (filter) {
    0 -> statusOfTracks()
    1 -> statusOf(LibraryList.Albums, albums)
    2 -> statusOf(LibraryList.Artists, artists)
    3 -> if (folder == TidalClient.ROOT_FOLDER) statusOfPlaylists() else statusOfFolder(folder)
    else -> statusOfMixes(mixes)
}

/**
 * What the app knows of the list [list] with the rows [rows]. Without an account the library is
 * the one of the device.
 */
private fun AppState.statusOf(list: LibraryList, rows: List<Release>): ListStatus = when {
    rows.isNotEmpty() || list in library.known -> ListStatus.Known
    !library.listed -> ListStatus.Loading
    !signedIn -> ListStatus.Known
    syncing -> ListStatus.Loading
    settings.offline -> ListStatus.Offline
    else -> ListStatus.Failed(library.error)
}

/** In offline mode the tab lists the saved tracks that are on the device. */
internal fun AppState.statusOfTracks(): ListStatus = when {
    favorites.isEmpty() -> statusOf(LibraryList.Favorites, emptyList())
    settings.offline && favorites.none(Track::onDevice) -> ListStatus.Offline
    else -> ListStatus.Known
}

/**
 * What the app knows of the playlists of the listener. TIDAL sends the folders of the account in a
 * list of their own, so an account without playlists is known when that list is there too.
 */
internal fun AppState.statusOfPlaylists(): ListStatus {
    if (localPlaylists.isNotEmpty() || TidalClient.ROOT_FOLDER in folders) return ListStatus.Known
    val status = statusOf(LibraryList.Playlists, playlists)
    val waitsForFolders = signedIn && playlists.isEmpty() && status == ListStatus.Known
    return if (waitsForFolders) statusOfFolder(TidalClient.ROOT_FOLDER) else status
}

/**
 * What the app knows of a playlist folder. The list of the top level comes with the library, and
 * every other one when its folder opens.
 */
internal fun AppState.statusOfFolder(folder: String): ListStatus {
    val withLibrary = folder == TidalClient.ROOT_FOLDER && !syncing
    return when {
        folder in folders || !signedIn -> ListStatus.Known
        folder in library.missingFolders -> library.missingFolders.getValue(folder)
        withLibrary && settings.offline -> ListStatus.Offline
        withLibrary && library.error != null -> ListStatus.Failed(library.error)
        else -> ListStatus.Loading
    }
}

/** What the app knows of the songs of the album or the playlist that is open. */
internal fun AppState.statusOfDetail(): ListStatus {
    val error = opened.release?.error
    return when {
        opened.release?.loading == true -> ListStatus.Loading

        // In offline mode nothing is sent, so there is nothing to try again.
        error != null && settings.offline -> ListStatus.Offline

        error != null -> ListStatus.Failed(error)

        else -> ListStatus.Known
    }
}

/**
 * How many songs the playlist of the device that is open as [playlist] holds, or null when that is
 * not known. The library has the number of each playlist before the songs of this one are read.
 */
internal fun AppState.tracksIn(playlist: Release): Int? = when (statusOfDetail()) {
    ListStatus.Known -> detailTracks.size
    else -> localPlaylists.firstOrNull { it.id == playlist.id }?.trackIds?.size
}

/** What the app knows of [pages] of TIDAL that one screen shows together, when they have no row. */
internal fun statusOf(pages: List<PageUi?>): ListStatus {
    val missing = pages.filter { it?.page == null }
    val error = missing.firstNotNullOfOrNull { it?.error }
    return when {
        missing.isEmpty() -> ListStatus.Known
        error != null -> ListStatus.Failed(error)
        else -> ListStatus.Loading
    }
}

private fun AppState.statusOfMixes(mixes: PageUi?): ListStatus = when {
    mixes?.page != null || !signedIn -> ListStatus.Known
    settings.offline -> ListStatus.Offline
    mixes?.error != null -> ListStatus.Failed(mixes.error)
    else -> ListStatus.Loading
}

/**
 * Why the rows on the tab with the number [filter] could not be loaded again, which stands above
 * them. A tab without its list, with the status [status], says so in the place of the rows, and
 * offline mode loads nothing.
 */
internal fun AppState.failureAboveRows(filter: Int, status: ListStatus): String? {
    val folders = when (filter) {
        3 -> library.missingFolders[TidalClient.ROOT_FOLDER] as? ListStatus.Failed
        else -> null
    }
    val shown = status !is ListStatus.Failed && !settings.offline
    return (library.error ?: folders?.message).takeIf { shown }
}

/**
 * What a list without rows shows in their place: the loading sign while the list is on its way,
 * the message with the button to try again when it did not come, and [empty] when the app has the
 * list and nothing is in it.
 */
fun LazyListScope.insteadOfRows(
    status: ListStatus,
    onRetry: () -> Unit,
    empty: @Composable LazyItemScope.() -> Unit
) {
    when (status) {
        ListStatus.Loading -> loadingItem()

        is ListStatus.Failed -> item(key = "not-loaded") {
            ErrorCard(status.message ?: stringResource(R.string.page_error_generic), onRetry)
        }

        ListStatus.Offline -> item(key = "not-loaded") {
            ErrorCard(stringResource(R.string.page_error_offline))
        }

        ListStatus.Known -> item(key = "nothing-there", content = empty)
    }
}

/**
 * Whether to look for changes of the library after a load that failed at [failedAt]. The buttons
 * that need a list which never came are off, so it is asked for without the long wait.
 */
internal fun AppState.mayLook(failedAt: Long?, now: Long) =
    LibraryFreshness.mayLook(failedAt, now, library.known.containsAll(LibraryList.entries))

/** The state without the row of [gone] in any playlist folder, once TIDAL took it from there. */
internal fun AppState.withoutRow(gone: Release) = copy(
    folders = folders.mapValues { (_, rows) ->
        rows.filterNot { it.type == gone.type && it.id == gone.id }
    }
)
