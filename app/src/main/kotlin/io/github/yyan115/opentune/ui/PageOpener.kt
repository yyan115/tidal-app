package io.github.yyan115.opentune.ui

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.Problem
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.isDevicePlaylist
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.problemText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Opens and closes the pages over the main screens, and loads the songs of the releases among them.
 * A release that another page covers goes on loading and keeps its songs, and an answer that comes
 * after its page was closed opens nothing. It is used on the main thread.
 */
@UnstableApi
internal class PageOpener(
    private val app: OpenTuneApp,
    private val work: AccountWork,
    private val ui: MutableStateFlow<AppState>
) {
    /** The load of the songs of each release that is open, by the id of the release. */
    private val loads = HashMap<String, Job>()

    fun open(route: PageRoute) = change { it.open(route) }

    /**
     * Opens [release] and loads its songs. The release that is shown loads again. One that is open
     * already keeps its songs while they load, in every place.
     */
    fun open(release: Release) {
        change { it.open(release) }
        start(release, keepOnFailure = false)
    }

    /**
     * Loads [release] again after its songs or offline mode changed, while its page is open, also
     * when another page covers it. The page keeps the songs that it has, also when the load fails.
     */
    fun reload(release: Release) = start(release, keepOnFailure = true)

    /** Loads every open release again, after offline mode changed. */
    fun reloadAll() = ui.value.opened.releases.forEach(::reload)

    /** Loads the open playlists of the phone again, after the library changed under them. */
    fun reloadDevicePlaylists() =
        ui.value.opened.releases.filter { it.isDevicePlaylist }.forEach(::reload)

    /** The page shows the songs that it has until the answer, so that its place stays. */
    private fun start(release: Release, keepOnFailure: Boolean) {
        val id = release.id
        val kept = ui.value.opened.of(id)?.tracks ?: return
        change { pages -> pages.change(id) { ReleasePage(release, kept, loading = true) } }
        loads.put(id, load(release, kept.takeIf { keepOnFailure }.orEmpty()))?.cancel()
    }

    /**
     * Changes the songs of the open page of [release] as TIDAL or the library changed them, before
     * they are loaded again.
     */
    fun edit(release: Release, step: (List<Track>) -> List<Track>) =
        change { pages -> pages.change(release.id) { it.copy(tracks = step(it.tracks)) } }

    /**
     * Says why a change of [playlist] failed. A playlist that was changed elsewhere loads again, so
     * that the next change is made on what TIDAL holds.
     */
    fun changeFailed(playlist: Release, error: Exception) {
        ui.update { it.copy(message = app.problemText(error), messageWaits = false) }
        val problem = (error as? ServiceException)?.problem
        if (problem == Problem.PLAYLIST_CHANGED ||
            problem == Problem.HTTP_CONFLICT
        ) {
            reload(playlist)
        }
    }

    /** Loads each open release again whose songs did not come. */
    fun retryFailed() = ui.value.opened.releases
        .filter { ui.value.opened.of(it.id)?.error != null }
        .forEach { reload(it) }

    /** Gives an open release its new title. */
    fun rename(release: Release) =
        change { pages -> pages.change(release.id) { it.copy(release = release) } }

    fun back() = change(OpenPages::back)

    /** Closes the page of a release that is gone. */
    fun close(id: String) = change { it.without(id) }

    fun closeAll() = change(OpenPages::none)

    private fun change(step: (OpenPages) -> OpenPages) {
        ui.update { it.copy(opened = step(it.opened)) }
        loads.entries.removeAll { (id, load) ->
            (ui.value.opened.of(id) == null).also { closed -> if (closed) load.cancel() }
        }
    }

    private fun load(release: Release, kept: List<Track>) = work.launch {
        val loaded = try {
            val tracks = app.songsOf(release, ui.value.settings.offline)
            ReleasePage(
                release,
                tracks.orEmpty(),
                error = app.getString(R.string.page_error_offline).takeIf { tracks == null }
            )
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            app.debugLog.fault(
                Fault.DETAIL_LOAD_FAILED,
                release.type.name.lowercase(),
                error
            )
            // The songs that the page shows stay, and only a message says that they are not new.
            val message = app.problemText(error)
            if (kept.isNotEmpty()) ui.update { it.copy(message = message) }
            ReleasePage(release, kept, error = message)
        }
        change { pages -> pages.change(release.id) { loaded.copy(release = it.release) } }
    }
}

/** The list with the song [id] moved from [from] to [to], unless another song stands at [from]. */
internal fun List<Track>.moved(from: Int, to: Int, id: String): List<Track> =
    if (getOrNull(from)?.id != id || to !in indices) {
        this
    } else {
        toMutableList().also { it.add(to, it.removeAt(from)) }
    }
