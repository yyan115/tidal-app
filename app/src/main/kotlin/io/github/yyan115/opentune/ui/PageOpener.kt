package io.github.yyan115.opentune.ui

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.Track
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
        val kept = ui.value.opened.of(release.id)?.tracks.orEmpty()
        change { it.open(release) }
        reload(release, kept)
    }

    /**
     * Loads the songs of [release] again while its page is open, also when another covers it. The
     * page shows [kept] until the answer.
     */
    fun reload(release: Release, kept: List<Track> = emptyList()) {
        val id = release.id
        if (ui.value.opened.of(id) == null) return
        change { pages -> pages.change(id) { ReleasePage(release, kept, loading = true) } }
        loads.put(id, load(release))?.cancel()
    }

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

    private fun load(release: Release) = work.launch {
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
            ReleasePage(release, error = app.problemText(error))
        }
        change { pages -> pages.change(release.id) { loaded.copy(release = it.release) } }
    }
}
