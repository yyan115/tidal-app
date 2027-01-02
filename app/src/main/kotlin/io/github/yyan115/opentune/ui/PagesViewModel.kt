package io.github.yyan115.opentune.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.CarouselLayout
import io.github.yyan115.opentune.core.CarouselModule
import io.github.yyan115.opentune.core.PageCodec
import io.github.yyan115.opentune.core.PageData
import io.github.yyan115.opentune.core.PageModule
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.RetryBackoff
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.TrackListModule
import io.github.yyan115.opentune.core.askedWait
import io.github.yyan115.opentune.data.AccountHolder
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.DownloadRetry
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.data.RequestLog
import io.github.yyan115.opentune.data.libraryGuard
import io.github.yyan115.opentune.problemText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class PageUi(
    val page: PageData? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val loadedAt: Long = 0,
    /** Items appended to a module after the first response, keyed by module id. */
    val moreReleases: Map<String, List<Release>> = emptyMap(),
    val moreTracks: Map<String, List<Track>> = emptyMap(),
    val loadingMore: Set<String> = emptySet()
)

/**
 * Loads and caches TIDAL pages. The cache shows the last response at once while a fresh one loads.
 */
@androidx.media3.common.util.UnstableApi
class PagesViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as OpenTuneApp
    private val mutable = MutableStateFlow<Map<String, PageUi>>(emptyMap())
    val state: StateFlow<Map<String, PageUi>> = mutable.asStateFlow()
    private val work = AccountWork(viewModelScope + libraryGuard({ app.debugLog }))

    /** TIDAL makes the pages for the listener, so none of them stays for the next one. */
    private val accountHolder = AccountHolder {
        mutable.value = emptyMap()
        work.end()
    }

    init {
        app.account.add(accountHolder)
    }

    override fun onCleared() = app.account.remove(accountHolder)

    private fun update(key: String, transform: (PageUi) -> PageUi) = mutable.update { pages ->
        // The page that changed longest ago goes first. It is read from its copy when it opens
        // again.
        val next = pages - key + (key to transform(pages[key] ?: PageUi()))
        next.entries.toList().takeLast(MAX_CACHED_PAGES).associate { it.key to it.value }
    }

    // A copy that cannot be read is no copy, and the page comes from TIDAL.
    private suspend fun storedPage(account: String, key: String) = withContext(Dispatchers.IO) {
        app.debugLog.readOrNull(Fault.LIBRARY_UNREADABLE, "page") {
            app.library.cache(account, "page:$key")
        }
    }

    /**
     * Loads the page of [route]. [tell] gets the reason when a load that the listener asked for,
     * [force], fails for a page that stays on the screen. A page that is [opened] was not on the
     * stack of screens before.
     */
    fun load(
        route: PageRoute,
        force: Boolean = false,
        tell: (String) -> Unit = {},
        opened: Boolean = false
    ) {
        val key = route.key
        val current = mutable.value[key]
        if (current?.loading == true) return
        // A page that comes back into view keeps the rows that Load more added to it, and with them
        // the place in the list. One that is opened keeps them while it is fresh. A pull down loads
        // it anew.
        val kept = current != null && (current.isFresh() || (!opened && current.hasMore()))
        if (!force && current?.page != null && kept) return
        update(key) { it.copy(loading = true, error = null) }
        work.launch {
            val account = app.tidal.accountId
            if (current?.page == null) showKept(account, key)
            val offline = app.settings.state.value.offline
            if (offline || !app.tidal.signedIn) {
                update(key) {
                    it.copy(
                        loading = false,
                        error = if (it.page == null) {
                            app.getString(
                                if (offline) {
                                    R.string.page_error_offline
                                } else {
                                    R.string.page_error_signed_out
                                }
                            )
                        } else {
                            null
                        }
                    )
                }
                return@launch
            }
            try {
                val json = app.tidal.pageJson(route.path, route.query)
                val page = withEveryMix(PageCodec.parse(json))
                withContext(Dispatchers.IO) {
                    app.library.cache(account, "page:$key", json.toString())
                    app.library.pruneCache("page:", MAX_CACHED_PAGES)
                }
                update(key) { PageUi(page = page, loadedAt = System.currentTimeMillis()) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                val kept = mutable.value[key]?.page?.let { ", earlier page kept" }.orEmpty()
                app.debugLog.fault(
                    Fault.PAGE_LOAD_FAILED,
                    "${RequestLog.shape(key)}$kept",
                    error
                )
                if (force && mutable.value[key]?.page != null) tell(app.pageError(error))
                update(key) {
                    it.copy(
                        loading = false,
                        error = if (it.page == null) {
                            app.pageError(error)
                        } else {
                            null
                        }
                    )
                }
            }
        }
    }

    /** Shows the page that was kept from the last time, while it is asked for again. */
    private suspend fun showKept(account: String, key: String) {
        storedPage(account, key)?.let {
            app.debugLog.readOrNull(Fault.CACHE_UNREADABLE, "page ${RequestLog.shape(key)}") {
                PageCodec.parse(JSONObject(it))
            }
        }
            ?.let { page -> update(key) { it.copy(page = page) } }
    }

    /**
     * A row of mixes holds every mix of the listener, as TIDAL's app shows them. TIDAL sends the
     * first few of a row with their number, and the rest is asked for at once. A row whose rest
     * cannot be loaded keeps what TIDAL sent, and the log says why.
     */
    private suspend fun withEveryMix(page: PageData): PageData = page.copy(
        modules = page.modules.map { module ->
            val path = (module as? CarouselModule)?.dataPath
            if (module !is CarouselModule || module.layout != CarouselLayout.MIXES ||
                path == null || module.items.size >= module.total
            ) {
                return@map module
            }
            val items = module.items.toMutableList()
            try {
                while (items.size < module.total && items.size < MAX_MIXES) {
                    val next = PageCodec.releases(
                        app.tidal.moduleItems(path, items.size),
                        module.layout,
                        ReleaseType.MIX
                    ).filter { mix -> items.none { it.id == mix.id } }
                    if (next.isEmpty()) break
                    items += next
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                app.debugLog.fault(
                    Fault.PAGE_LOAD_FAILED,
                    "rest of a row of mixes: ${items.size} of ${module.total}",
                    error
                )
            }
            module.copy(items = items)
        }
    )

    private fun PageUi.hasMore() = moreReleases.isNotEmpty() || moreTracks.isNotEmpty()

    private fun PageUi.isFresh() = System.currentTimeMillis() - loadedAt in 0..<FRESH_MS

    fun loadMore(routeKey: String, module: PageModule, tell: (String) -> Unit = {}) {
        val path = when (module) {
            is CarouselModule -> module.dataPath
            is TrackListModule -> module.dataPath
            else -> null
        }
            ?: return
        val entry = mutable.value[routeKey] ?: return
        if (module.id in entry.loadingMore) return
        update(routeKey) { it.copy(loadingMore = it.loadingMore + module.id) }
        work.launch {
            try {
                when (module) {
                    is CarouselModule -> {
                        val shown = module.items.size + (entry.moreReleases[module.id]?.size ?: 0)
                        val next = PageCodec.releases(
                            app.tidal.moduleItems(path, shown),
                            module.layout,
                            layoutKind(module.layout)
                        )
                        updateShown(routeKey, entry) {
                            it.copy(
                                moreReleases = it.moreReleases +
                                    (module.id to (it.moreReleases[module.id].orEmpty() + next))
                            )
                        }
                    }

                    is TrackListModule -> {
                        val shown = module.tracks.size + (entry.moreTracks[module.id]?.size ?: 0)
                        val next = PageCodec.tracks(app.tidal.moduleItems(path, shown))
                        updateShown(routeKey, entry) {
                            it.copy(
                                moreTracks = it.moreTracks +
                                    (module.id to (it.moreTracks[module.id].orEmpty() + next))
                            )
                        }
                    }

                    else -> Unit
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                app.debugLog.fault(
                    Fault.PAGE_LOAD_FAILED,
                    "more of a row of ${RequestLog.shape(routeKey)}",
                    error
                )
                tell(app.pageError(error))
            } finally {
                // A page that was forgotten in the meantime does not come back for this.
                if (isActive) update(routeKey) { it.copy(loadingMore = it.loadingMore - module.id) }
            }
        }
    }

    /**
     * Adds rows to the page that [entry] held when they were asked for. A page that was loaded
     * again since counts its rows anew, so they do not belong to it.
     */
    private fun updateShown(key: String, entry: PageUi, transform: (PageUi) -> PageUi) =
        update(key) { if (it.page === entry.page) transform(it) else it }

    /**
     * Every track of a module, fetching the pages that have not been loaded yet. A request that
     * fails for a while is sent again. A list whose rest cannot be loaded ends with what came, and
     * [failed] says why. A [download] takes the whole list, and Play its first songs.
     */
    suspend fun allTracks(
        routeKey: String,
        module: TrackListModule,
        download: Boolean = false,
        failed: (String) -> Unit
    ): List<Track> {
        val loaded = module.tracks + mutable.value[routeKey]?.moreTracks?.get(module.id).orEmpty()
        val path = module.dataPath ?: return loaded
        if (loaded.size >= module.total) return loaded
        val result = loaded.toMutableList()
        val most = if (download) MAX_DOWNLOAD_ALL else MAX_PLAY_ALL
        try {
            while (result.size < module.total && result.size < most) {
                val count = minOf(100, most - result.size)
                val items =
                    triedAgain(download, app.debugLog) {
                        app.tidal.moduleItems(path, result.size, count)
                    }
                val next = PageCodec.tracks(items)
                if (next.isEmpty()) break
                result += next
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            app.debugLog.fault(
                Fault.PAGE_LOAD_FAILED,
                "all songs of a row: ${result.size} of ${module.total} loaded",
                error
            )
            failed(app.pageError(error))
        }
        return result.distinctBy { it.id }
    }

    private fun layoutKind(layout: CarouselLayout) = when (layout) {
        CarouselLayout.ALBUMS, CarouselLayout.MIXED -> ReleaseType.ALBUM
        CarouselLayout.PLAYLISTS -> ReleaseType.PLAYLIST
        CarouselLayout.MIXES -> ReleaseType.MIX
        CarouselLayout.ARTISTS -> ReleaseType.ARTIST
        CarouselLayout.VIDEOS -> ReleaseType.VIDEO
    }

    private companion object {
        const val FRESH_MS = 5 * 60_000L
        const val MAX_CACHED_PAGES = 60
        const val MAX_PLAY_ALL = 500

        /** A download takes every song of a list. This many stops a list that claims no end. */
        const val MAX_DOWNLOAD_ALL = 10_000

        /** A listener has a few mixes. A row that claims more than this is read no further. */
        const val MAX_MIXES = 50
    }
}

/**
 * Sends [request] again after a failure that can pass, such as a server that is busy. A download
 * has as many tries as the download of one song. Play tries once more, because the listener waits
 * to hear, and not at all when the server asks for a longer time than that.
 */
@androidx.media3.common.util.UnstableApi
private suspend fun <T> triedAgain(
    download: Boolean,
    debugLog: DebugLog,
    request: suspend () -> T
): T {
    val waits = RetryBackoff.DEFAULT_WAITS.take(if (download) DownloadRetry.TRIES - 1 else 1)
    for (wait in waits) {
        try {
            return request()
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            val asked = error.askedWait
            if (!DownloadRetry.passes(error) || (!download && (asked ?: 0) > wait)) throw error
            val why = DebugLog.describe(error)
            debugLog.add(DebugLog.Category.APP, "a request for more songs is sent again: $why")
            delay(RetryBackoff.wait(wait, asked))
        }
    }
    return request()
}

internal fun android.content.Context.pageError(error: Throwable): String = when (error) {
    is ServiceException, is io.github.yyan115.opentune.core.ProtectedStreamException -> problemText(
        error
    )

    is java.io.IOException -> getString(R.string.page_error_unreachable)

    else -> getString(R.string.page_error_generic)
}
