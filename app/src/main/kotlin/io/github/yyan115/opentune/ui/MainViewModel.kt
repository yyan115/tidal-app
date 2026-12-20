package io.github.yyan115.opentune.ui

import android.app.Application
import android.content.ComponentName
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.AiContent
import io.github.yyan115.opentune.core.BackupFile
import io.github.yyan115.opentune.core.Credit
import io.github.yyan115.opentune.core.FavoriteSync
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.LibraryFreshness
import io.github.yyan115.opentune.core.LibraryList
import io.github.yyan115.opentune.core.ListProbe
import io.github.yyan115.opentune.core.LocalPlaylist
import io.github.yyan115.opentune.core.Lyrics
import io.github.yyan115.opentune.core.LyricsCodec
import io.github.yyan115.opentune.core.PkceLogin
import io.github.yyan115.opentune.core.Problem
import io.github.yyan115.opentune.core.ProtectedStreamException
import io.github.yyan115.opentune.core.QueueOrder
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.RepeatPolicy
import io.github.yyan115.opentune.core.SavedTracks
import io.github.yyan115.opentune.core.SearchResult
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.core.Switches
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.TidalLink
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.isDevicePlaylist
import io.github.yyan115.opentune.core.withSaved
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.DebugLog.Category
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadRequests
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.data.MigrateDownloadsWorker
import io.github.yyan115.opentune.data.RefreshPace
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.playback.PlaybackCommands
import io.github.yyan115.opentune.playback.PlaybackFailures
import io.github.yyan115.opentune.playback.PlaybackQuality
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.playback.manualMarks
import io.github.yyan115.opentune.playback.songRecord
import io.github.yyan115.opentune.problemText
import io.github.yyan115.opentune.textRes
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class PlaybackState(
    val queue: List<Track> = emptyList(),
    val index: Int = 0,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val duration: Long = 0,
    val shuffle: Boolean = false,
    val repeat: Int = Player.REPEAT_MODE_OFF,
    val quality: String = "",
    val error: String? = null,
    val noConnection: Boolean = false,
    val nextIndex: Int = -1,
    val source: String = "",
    /**
     * Whether the player has reported its queue since the app connected to it. Before that, an
     * empty queue says nothing.
     */
    val known: Boolean = false
) {
    val track: Track? get() = queue.getOrNull(index)
}

enum class LyricsStatus { Idle, Loading, Ready, None, Offline, Error }
data class CreditsUi(
    val title: String,
    val loading: Boolean = true,
    val credits: List<Credit> = emptyList(),
    val error: String? = null
)

data class AppState(
    val signedIn: Boolean = false,
    val settings: Settings = Settings(),
    val local: List<Track> = emptyList(),
    val favorites: List<Track> = emptyList(),
    val recent: List<Track> = emptyList(),
    val localPlaylists: List<LocalPlaylist> = emptyList(),
    val deviceFolders: List<io.github.yyan115.opentune.data.LocalFolder> = emptyList(),
    val folderFiles: Set<String> = emptySet(),
    val scans: Map<String, io.github.yyan115.opentune.data.ScanState> = emptyMap(),
    val albums: List<Release> = emptyList(),
    val playlists: List<Release> = emptyList(),
    val search: SearchResult = SearchResult(),
    val searchQuery: String = "",
    val searching: Boolean = false,
    val searchError: String? = null,
    val syncing: Boolean = false,
    val error: String? = null,
    val message: String? = null,
    val signingIn: Boolean = false,
    val pkceLogin: PkceLogin? = null,
    val detail: Release? = null,
    val detailTracks: List<Track> = emptyList(),
    val detailAlbums: List<Release> = emptyList(),
    val detailLoading: Boolean = false,
    val downloads: DownloadQueueState = DownloadQueueState(),
    val playback: PlaybackState = PlaybackState(),
    /** Whether the song that plays waits for its download or is downloaded now. */
    val playingTrackQueued: Boolean = false,
    val lyrics: Lyrics? = null,
    val lyricsStatus: LyricsStatus = LyricsStatus.Idle,
    val lyricsTrackId: String = "",
    val routes: List<PageRoute> = emptyList(),
    val artists: List<Release> = emptyList(),
    val credits: CreditsUi? = null,
    val recentSearches: List<String> = emptyList(),
    val video: Release? = null,
    val sleepEndsAt: Long = 0,
    val sleepAtTrackEnd: Boolean = false,
    /** Playlist folder listings by folder id. The top level is stored as "root". */
    val folders: Map<String, List<Release>> = emptyMap(),
    /**
     * A release that is newer than the installed version, shown in a dialog until it is dismissed.
     */
    val update: io.github.yyan115.opentune.core.ReleaseNotice? = null
)

@OptIn(FlowPreview::class)
@UnstableApi
class MainViewModel(application: Application) : AndroidViewModel(application) {
    val app = application as OpenTuneApp
    private val ui = MutableStateFlow(
        AppState(
            signedIn = app.tidal.signedIn,
            settings = app.settings.state.value,
            pkceLogin = app.sessions.pendingPkce(),
            recentSearches = application.getSharedPreferences(
                "search",
                Application.MODE_PRIVATE
            ).getString("recent", null)
                ?.let {
                    app.debugLog.readOrNull(Fault.CACHE_UNREADABLE, "recent searches") {
                        org.json.JSONArray(it).let { array ->
                            (0 until array.length()).map(array::getString)
                        }
                    }
                }.orEmpty()
        )
    )
    val state = ui.asStateFlow()
    private val clock = MutableStateFlow(0L)

    /**
     * The playback position in milliseconds. It changes twice a second and has its own flow, so
     * that only the views which show it redraw.
     */
    val position = clock.asStateFlow()
    private val query = MutableStateFlow("")
    private val searchRetry = MutableStateFlow(0L)
    private val preferences = application.getSharedPreferences("playback", Application.MODE_PRIVATE)
    private var controller: MediaController? = null

    // Android cannot name the service of a broken install, and the token then fails at once. That
    // failure takes the same way as a service that refuses the connection: the log names it and the
    // screen says so, and the app keeps running.
    private val controllerFuture:
        com.google.common.util.concurrent.ListenableFuture<MediaController> = try {
            MediaController.Builder(
                application,
                SessionToken(application, ComponentName(application, PlaybackService::class.java))
            )
                .setListener(object : MediaController.Listener {
                    override fun onExtrasChanged(
                        controller: MediaController,
                        extras: android.os.Bundle
                    ) {
                        updateSleepTimer(extras)
                    }
                }).buildAsync()
        } catch (error: IllegalArgumentException) {
            //noinspection SilentCatch: the failed future reaches the listener of the controller, which writes PLAYER_UNREACHABLE
            com.google.common.util.concurrent.Futures.immediateFailedFuture(error)
        }
    private var loginJob: Job? = null
    private var detailJob: Job? = null
    private var syncJob: Job? = null
    private var lyricsJob: Job? = null
    private val searchPreferences = application.getSharedPreferences(
        "search",
        Application.MODE_PRIVATE
    )
    private val missingLyrics = mutableSetOf<String>()
    private var cloudFavorites = emptyList<Track>()
    private val favoriteSyncLock = Mutex()

    // The taps on Follow, on the hearts and on the saves of albums and playlists. A tap is carried
    // out only after the tap before it on the same item.
    private val switches = Switches()
    private var collectionReady = false
    private var updateChecked = false
    private val themePreview = MutableStateFlow<String?>(null)

    /**
     * The theme that the picker shows while the listener swipes. It replaces the saved theme until
     * the picker closes.
     */
    val previewTheme = themePreview.asStateFlow()
    fun previewTheme(id: String?) {
        themePreview.value = id
    }
    private var networkCallbackRegistered = false
    private val connectivity = application.getSystemService(ConnectivityManager::class.java)
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            viewModelScope.launch { if (collectionReady) sync() }
        }
    }

    /**
     * Starts to listen to the player and to the service. It is the last step of the construction,
     * see the end of the class: the player answers on the main thread, and every answer must find
     * the model complete, also a model that a test makes on a thread of its own.
     */
    private fun connect() {
        app.tidal.onLibraryWritten = ::rememberOwnChange
        controllerFuture.addListener({
            try {
                val player = controllerFuture.get()
                controller = player
                player.addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        // The queue is read again only when it changed. A change of position or of
                        // the play state leaves it as it is.
                        updatePlayback(
                            rebuildQueue = events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                                ui.value.playback.queue.size != player.mediaItemCount
                        )
                        if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) &&
                            player.playbackState == Player.STATE_ENDED
                        ) {
                            continueWithSimilarMusic(player)
                        }
                    }
                    override fun onPlayerError(error: PlaybackException) {
                        val cause = generateSequence<Throwable>(error) { it.cause }.last()
                        val unreadable = ui.value.playback.track?.isFile == true &&
                            generateSequence<Throwable>(error) { it.cause }.any {
                                it is java.io.FileNotFoundException || it is SecurityException
                            }
                        val noConnection = !unreadable && PlaybackFailures.isNoConnection(error)
                        ui.update {
                            it.copy(
                                playback = it.playback.copy(
                                    noConnection = noConnection,
                                    error = when {
                                        // A bit-perfect output that cannot play has its own
                                        // message, which names the cause. The general line would
                                        // blame the connection.
                                        app.outputStopped.value != null -> null

                                        unreadable -> app.getString(R.string.error_file_unreadable)

                                        noConnection -> app.getString(R.string.error_no_connection)

                                        cause is ServiceException ||
                                            cause is ProtectedStreamException -> app.problemText(
                                            cause
                                        )

                                        else -> app.getString(R.string.error_playback_stopped)
                                    }
                                )
                            )
                        }
                    }
                })
                restoreQueue()
                updatePlayback()
                updateSleepTimer(player.sessionExtras)
            } catch (error: Exception) {
                app.debugLog.fault(Fault.PLAYER_UNREACHABLE, null, error)
                notify(app.getString(R.string.notify_service_failed))
            }
        }, ContextCompat.getMainExecutor(app))
        viewModelScope.launch {
            while (true) {
                delay(500)
                controller?.let { player ->
                    clock.value = player.currentPosition.coerceAtLeast(0)
                    ui.update {
                        it.copy(
                            playback = it.playback.copy(
                                quality = qualityOf(it.playback.track, it.local),
                                duration = player.duration.takeIf { d -> d > 0 }
                                    ?: it.playback.track?.durationMs
                                    ?: 0
                            )
                        )
                    }
                }
            }
        }
        // A scan stores a file after a file, and a queue of downloads a song after a song. The
        // lists do not refresh after each one.
        viewModelScope.launch { RefreshPace.follow(app.library.changes) { refreshLocal() } }
        viewModelScope.launch {
            app.folders.scans.collect { scans -> ui.update { it.copy(scans = scans) } }
        }
        viewModelScope.launch {
            libraryWrite(Fault.LIBRARY_WRITE_FAILED, "folders not checked", tell = false) {
                app.folders.rescanStale()
            }
        }
        // A download whose file the listener removed is a stream again. Downloads that an earlier
        // version kept as segments move into the download folder.
        viewModelScope.launch {
            libraryWrite(
                Fault.LIBRARY_WRITE_FAILED,
                "downloads without a file not removed",
                tell = false
            ) {
                app.library.localTracks().filter {
                    it.isDownload && it.localUri?.startsWith("opentune-offline:") == false
                }
                    .filter {
                        !app.downloadFiles.readable(Uri.parse(it.localUri.orEmpty()))
                    }.forEach { app.library.removeLocal(it.id) }
                if (app.library.localTracks().any {
                        it.localUri?.startsWith("opentune-offline:") == true
                    }
                ) {
                    WorkManager.getInstance(app).enqueueUniqueWork(
                        "migrate-downloads",
                        ExistingWorkPolicy.KEEP,
                        OneTimeWorkRequestBuilder<MigrateDownloadsWorker>().build()
                    )
                }
            }
        }
        viewModelScope.launch {
            app.settings.state.collect { settings ->
                val wasOffline = ui.value.settings.offline
                ui.update { it.copy(settings = settings) }
                if (!wasOffline && settings.offline) app.http.dispatcher.cancelAll()
                if (wasOffline && !settings.offline && collectionReady) sync()
                // The check waits for the first screen to be answered, so a dialog never covers it.
                if (!updateChecked && settings.checkUpdates && !settings.offline &&
                    (settings.welcomeDone || ui.value.signedIn)
                ) {
                    updateChecked = true
                    viewModelScope.launch {
                        app.updates.newer(
                            io.github.yyan115.opentune.BuildConfig.VERSION_NAME
                        )?.let { found -> ui.update { it.copy(update = found) } }
                    }
                }
            }
        }
        viewModelScope.launch {
            // The queue can change faster than it is read. Only the newest change is read then, and
            // always the same few rows.
            combine(
                app.downloads.list.changes,
                ui.map { it.playback.track?.id }.distinctUntilChanged()
            ) { revision, playing ->
                revision to
                    playing
            }.conflate().collect { (revision, playing) ->
                val (queue, queued) = withContext(Dispatchers.IO) {
                    val list = app.downloads.list
                    DownloadQueueState(
                        list.waiting(),
                        list.failed(),
                        list.next(),
                        list.rows(0, DownloadQueueState.HEAD),
                        revision = revision
                    ) to
                        (playing != null && list.waits(playing))
                }
                ui.update {
                    it.copy(
                        downloads = queue.copy(transfer = app.downloads.transfer.value),
                        playingTrackQueued = queued
                    )
                }
            }
        }
        viewModelScope.launch {
            app.downloads.transfer.collect { transfer ->
                ui.update { it.copy(downloads = it.downloads.copy(transfer = transfer)) }
            }
        }
        viewModelScope.launch {
            combine(
                query.debounce(350).distinctUntilChanged(),
                app.settings.state.map { it.offline }.distinctUntilChanged(),
                ui.map { it.signedIn }.distinctUntilChanged(),
                searchRetry
            ) { text, offline, signedIn, _ -> Triple(text, offline, signedIn) }
                .collectLatest { (text, offline, signedIn) ->
                    ui.update { it.copy(searchQuery = text, searchError = null) }
                    if (text.isBlank() || !signedIn || offline) {
                        ui.update { it.copy(search = SearchResult(), searching = false) }
                    } else {
                        ui.update { it.copy(searching = true) }
                        try {
                            val result = app.tidal.search(text)
                            ui.update { it.copy(search = result, searching = false) }
                        } catch (error: Exception) {
                            logged(error, Fault.SEARCH_FAILED)
                            ui.update {
                                it.copy(searching = false, searchError = userMessage(error))
                            }
                        }
                    }
                }
        }
        try {
            connectivity.registerDefaultNetworkCallback(networkCallback)
            networkCallbackRegistered = true
        } catch (error: SecurityException) {
            // Local playback also works with network access disabled.
            app.debugLog.add(
                Category.NET,
                "network not watched by the screens: ${DebugLog.describe(error)}"
            )
        }
        viewModelScope.launch {
            hydrateCollection()
            collectionReady = true
            sync()
        }
    }

    private suspend fun hydrateCollection() {
        val account = app.tidal.accountId
        if (account.isBlank()) return
        val cached = withContext(Dispatchers.IO) {
            Triple(
                app.library.cache(account, "favorites"),
                app.library.cache(account, "albums"),
                app.library.cache(account, "playlists")
            )
        }
        val cachedRoot = withContext(Dispatchers.IO) {
            app.library.cache(account, "folder:${TidalClient.ROOT_FOLDER}")
        }
        cachedRoot?.let { value ->
            app.debugLog.readOrNull(Fault.CACHE_UNREADABLE, "folders") {
                JsonCodec.decodeReleases(value)
            }
        }?.let { list ->
            ui.update { it.copy(folders = it.folders + (TidalClient.ROOT_FOLDER to list)) }
        }
        val cachedArtists = withContext(Dispatchers.IO) { app.library.cache(account, "artists") }
        cachedArtists?.let { value ->
            app.debugLog.readOrNull(Fault.CACHE_UNREADABLE, "artists") {
                JsonCodec.decodeReleases(value)
            }
        }?.let { list -> ui.update { it.copy(artists = list) } }
        if (account != app.tidal.accountId) return
        cloudFavorites = cached.first?.let {
            app.debugLog.readOrNull(Fault.CACHE_UNREADABLE, "favorites") {
                JsonCodec.decodeTracks(it)
            }
        }.orEmpty()
        val albums = cached.second?.let { value ->
            app.debugLog.readOrNull(Fault.CACHE_UNREADABLE, "albums") {
                JsonCodec.decodeReleases(value)
            }
        }.orEmpty()
        val playlists = cached.third?.let { value ->
            app.debugLog.readOrNull(Fault.CACHE_UNREADABLE, "playlists") {
                JsonCodec.decodeReleases(value)
            }
        }.orEmpty()
        ui.update { it.copy(albums = albums, playlists = playlists) }
        refreshLocal()
    }

    private suspend fun refreshLocal() {
        val local = withContext(Dispatchers.IO) { app.library.localTracks() }
        val favorites = withContext(Dispatchers.IO) { app.library.favorites() }
        val recent = withContext(Dispatchers.IO) { app.library.recent() }
        val playlists = withContext(Dispatchers.IO) { app.library.playlists() }
        val folders = withContext(Dispatchers.IO) { app.library.folders() }
        val folderFiles = withContext(Dispatchers.IO) { app.library.folderFileIds() }
        val pending =
            withContext(Dispatchers.IO) { app.library.pendingFavorites(app.tidal.accountId) }
        val localById = local.associateBy(Track::id)
        ui.update {
            it.copy(
                local = local,
                favorites = SavedTracks.merge(favorites, cloudFavorites, pending).map { track ->
                    localById[track.id]
                        ?: track
                },
                recent = recent,
                localPlaylists = playlists,
                deviceFolders = folders,
                folderFiles = folderFiles
            )
        }
    }

    fun search(text: String) {
        query.value = text
        ui.update { it.copy(searchQuery = text) }
    }
    fun retrySearch() {
        searchRetry.update { it + 1 }
    }
    fun messageShown() {
        ui.update { it.copy(message = null) }
    }
    fun notify(message: String) {
        ui.update { it.copy(message = message) }
    }

    fun beginBrowserLogin(): PkceLogin {
        loginJob?.cancel()
        val login = app.tidal.beginPkce()
        app.sessions.savePkce(login)
        ui.update { it.copy(pkceLogin = login, signingIn = false, error = null) }
        return login
    }

    fun completeBrowserLogin(callback: String) {
        if (loginJob?.isActive == true) return
        val pending = app.sessions.pendingPkce() ?: run {
            val message = app.getString(R.string.login_expired)
            ui.update { it.copy(error = message) }
            notify(message)
            return
        }
        loginJob = viewModelScope.launch {
            ui.update { it.copy(signingIn = true, error = null) }
            try {
                app.tidal.completePkce(pending, callback)
                app.sessions.clearPkce()
                app.debugLog.add(Category.APP, "signed in to TIDAL")
                ui.update {
                    it.copy(pkceLogin = null, signedIn = true, signingIn = false, error = null)
                }
                notify(app.getString(R.string.settings_connected))
                sync()
                // The permissions page comes once, after the first sign-in.
                settings { if (it.setupShown) it else it.copy(setupPending = true) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                app.debugLog.fault(Fault.SIGN_IN_FAILED, null, error)
                ui.update { it.copy(signingIn = false, error = userMessage(error)) }
                notify(userMessage(error))
            }
        }
    }

    fun dismissUpdate() {
        ui.update { it.copy(update = null) }
    }

    fun cancelLogin() {
        loginJob?.cancel()
        app.sessions.clearPkce()
        ui.update { it.copy(signingIn = false, pkceLogin = null, error = null) }
    }
    fun signOut() {
        app.debugLog.add(Category.APP, "signed out of TIDAL")
        val account = app.tidal.accountId
        val saved = ui.value.local.filter { track -> cloudFavorites.any { it.id == track.id } }
        cancelLogin()
        syncJob?.cancel()
        detailJob?.cancel()
        // Nothing downloads without the account. The song that runs stops, and the songs that wait
        // leave the queue before the account is gone, so that none of them asks TIDAL for its
        // address and fails. Files that are complete stay.
        app.debugLog.add(
            Category.DL,
            "${ui.value.downloads.waiting} downloads cancelled by sign-out"
        )
        // A library that cannot be changed keeps its waiting downloads. The fault is written, and
        // the sign-out goes on.
        val running = try {
            app.downloads.stopAll()
        } catch (error: android.database.sqlite.SQLiteException) {
            logged(error, Fault.LIBRARY_WRITE_FAILED, "waiting downloads not removed")
            null
        }
        app.tidal.signOut()
        cloudFavorites = emptyList()
        // The offline switch belongs to the account, so it cannot stay on once the account is gone.
        app.settings.update { it.copy(offline = false) }
        ui.update {
            it.copy(
                signedIn = false, syncing = false, albums = emptyList(),
                playlists = emptyList(), artists = emptyList(), search = SearchResult(),
                searchError = null, detail = null, routes = emptyList()
            )
        }
        viewModelScope.launch {
            // What the tries of the downloads that left the queue kept is removed.
            libraryWrite(
                Fault.LIBRARY_WRITE_FAILED,
                "parts of cancelled downloads not removed",
                tell = false
            ) { app.downloads.dropKept(running) }
            // The saved songs of the account stay on the device together with the end of its
            // cache, or neither of them happens.
            libraryWrite(
                Fault.LIBRARY_WRITE_FAILED,
                "songs of the account not kept",
                tell = false
            ) {
                app.library.atomically {
                    saved.forEach { app.library.setFavorite(it, true) }
                    app.library.clearCache(account)
                }
            }
            refreshLocal()
        }
    }

    // What the service showed of each list when the library was loaded last. A probe that differs
    // from it means that the library changed elsewhere.
    private var libraryProbes: Map<LibraryList, ListProbe>? = null
    private var foregroundJob: Job? = null

    // When the last load of the library failed. The app looks for changes again only after a wait,
    // so that a service that answers with an error is not asked every minute.
    private var syncFailedAt: Long? = null

    /**
     * A change that the app made itself is not a change elsewhere. The probe of that list is taken
     * again, so that the change does not start a load of the whole library.
     */
    private fun rememberOwnChange(list: LibraryList) {
        if (libraryProbes == null) return
        viewModelScope.launch {
            val now = try {
                app.tidal.probeLibrary(setOf(list))
            } catch (error: Exception) {
                logged(error, Fault.LIBRARY_SYNC_FAILED, "change check of $list")
                return@launch
            }
            libraryProbes = libraryProbes?.plus(now)
        }
    }

    /**
     * Asks the service for one item of each list, and loads the library again only when a list
     * changed elsewhere, such as on the TIDAL website.
     */
    fun checkLibrary() {
        if (!collectionReady || !app.tidal.signedIn || ui.value.settings.offline ||
            ui.value.syncing
        ) {
            return
        }
        if (!LibraryFreshness.mayLook(syncFailedAt, SystemClock.elapsedRealtime())) return
        viewModelScope.launch {
            val now = try {
                app.tidal.probeLibrary()
            } catch (error: Exception) {
                logged(error, Fault.LIBRARY_SYNC_FAILED, "change check")
                return@launch
            }
            if (LibraryFreshness.changed(libraryProbes, now).isNotEmpty()) sync()
        }
    }

    /**
     * While the app is on the screen it looks for changes of the library once a minute, and it
     * looks at once when the app comes back.
     */
    fun foreground(active: Boolean) {
        foregroundJob?.cancel()
        if (!active) return
        foregroundJob = viewModelScope.launch {
            while (isActive) {
                checkLibrary()
                delay(LibraryFreshness.PROBE_INTERVAL_MS)
            }
        }
    }

    fun sync() {
        if (!app.tidal.signedIn || ui.value.settings.offline || ui.value.syncing) return
        syncJob = viewModelScope.launch {
            ui.update { it.copy(syncing = true, error = null) }
            try {
                var before: Map<LibraryList, ListProbe>? = null
                val account = app.tidal.accountId
                favoriteSyncLock.withLock {
                    drainFavorites(account)
                    // The probe is taken after the changes of the listener were sent and before the
                    // library is loaded, so that a change during the load shows at the next look.
                    before = try {
                        app.tidal.probeLibrary()
                    } catch (error: Exception) {
                        logged(error, Fault.LIBRARY_SYNC_FAILED, "change check before a sync")
                        null
                    }
                    cloudFavorites = app.tidal.allFavorites()
                    withContext(Dispatchers.IO) {
                        app.library.cache(
                            account,
                            "favorites",
                            JsonCodec.encodeTracks(cloudFavorites)
                        )
                        // A track that was removed from the saved tracks in another app stops being
                        // shown as saved.
                        val removed = SavedTracks.removedElsewhere(
                            app.library.favorites(),
                            cloudFavorites,
                            app.library.pendingFavorites(account)
                        )
                        if (removed.isNotEmpty()) app.library.clearFavorites(removed.map(Track::id))
                    }
                }
                refreshLocal()
                val albums = app.tidal.allFavoriteAlbums()
                withContext(Dispatchers.IO) {
                    app.library.cache(account, "albums", JsonCodec.encodeReleases(albums))
                }
                ui.update { it.copy(albums = albums) }
                val playlists = app.tidal.allPlaylists()
                withContext(Dispatchers.IO) {
                    app.library.cache(account, "playlists", JsonCodec.encodeReleases(playlists))
                }
                ui.update { it.copy(playlists = playlists) }
                loadFolder().join()
                val artists = app.tidal.followedArtists()
                withContext(Dispatchers.IO) {
                    app.library.cache(account, "artists", JsonCodec.encodeReleases(artists))
                }
                ui.update { it.copy(artists = artists) }
                before?.let { libraryProbes = it }
                syncFailedAt = null
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                syncFailedAt = SystemClock.elapsedRealtime()
                app.debugLog.fault(Fault.LIBRARY_LOAD_FAILED, null, error)
                ui.update { it.copy(error = userMessage(error)) }
            } finally {
                ui.update { it.copy(syncing = false) }
            }
        }
    }

    // Opens what a link of TIDAL names. A song opens its album and plays.

    /**
     * Opens the item of a link. A link that is still loading gives way to the next one, so that a
     * slow answer cannot open over a later link.
     */
    fun openLink(link: TidalLink) {
        app.debugLog.add(Category.APP, "link opened: ${link.type.name.lowercase()}")
        linkJob?.cancel()
        linkJob = viewModelScope.launch { load(link) }
    }

    private var linkJob: kotlinx.coroutines.Job? = null

    /** A link or a voice request can start the app, and the player connects a moment later. */
    private suspend fun awaitPlayer() = suspendCancellableCoroutine { ready ->
        controllerFuture.addListener({
            ready.resume(Unit)
        }, androidx.core.content.ContextCompat.getMainExecutor(app))
    }

    private suspend fun load(link: TidalLink) {
        if (!app.tidal.signedIn) {
            notify(app.getString(R.string.link_connect))
            return
        }
        if (ui.value.settings.offline) {
            notify(app.getString(R.string.link_failed))
            return
        }
        try {
            when (link.type) {
                TidalLink.Type.TRACK -> {
                    val track = app.tidal.track(link.id)
                    val album = Release(
                        track.albumId,
                        track.album,
                        track.artist,
                        track.artwork,
                        type = ReleaseType.ALBUM,
                        artistId = track.artistId
                    )
                    val songs = if (album.id.isBlank()) emptyList() else app.tidal.allTracks(album)
                    awaitPlayer()
                    if (album.id.isNotBlank()) {
                        closeAll()
                        open(album)
                    }
                    val index = songs.indexOfFirst { it.id == track.id }
                    if (index >= 0) {
                        play(songs, index, album.title)
                    } else {
                        play(listOf(track), 0, track.title)
                    }
                }

                TidalLink.Type.ALBUM -> show(app.tidal.release(ReleaseType.ALBUM, link.id))

                TidalLink.Type.ARTIST -> show(app.tidal.release(ReleaseType.ARTIST, link.id))

                TidalLink.Type.PLAYLIST -> show(app.tidal.release(ReleaseType.PLAYLIST, link.id))

                TidalLink.Type.VIDEO -> show(app.tidal.release(ReleaseType.VIDEO, link.id))

                TidalLink.Type.MIX -> show(Release(link.id, "", "", type = ReleaseType.MIX))
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            app.debugLog.fault(Fault.LINK_FAILED, null, error)
            notify(app.getString(R.string.link_failed))
        }
    }

    private fun show(release: Release) {
        closeAll()
        open(release)
    }

    /** Opens an album, artist, mix or playlist, or starts a music video. */
    fun open(release: Release) {
        when (release.type) {
            ReleaseType.ARTIST -> pushRoute(PageRoute.artist(release.id, release.title))

            ReleaseType.MIX -> pushRoute(PageRoute.mix(release.id, release.title))

            ReleaseType.VIDEO -> ui.update { it.copy(video = release) }

            ReleaseType.ALBUM -> if (app.tidal.signedIn && !ui.value.settings.offline) {
                pushRoute(PageRoute.album(release.id, release.title))
            } else {
                openDetail(release)
            }

            ReleaseType.PLAYLIST -> openDetail(release)

            ReleaseType.FOLDER -> Unit
        }
    }
    fun openPage(route: PageRoute) = pushRoute(route)
    fun closeVideo() {
        ui.update { it.copy(video = null) }
    }
    private fun pushRoute(route: PageRoute) = ui.update { state ->
        if (state.routes.lastOrNull()?.key == route.key) {
            state
        } else {
            state.copy(routes = state.routes + route, error = null)
        }
    }

    private fun openDetail(release: Release) {
        detailJob?.cancel()
        ui.update {
            it.copy(
                detail = release,
                detailLoading = true,
                detailTracks = emptyList(),
                detailAlbums = emptyList(),
                error = null
            )
        }
        detailJob = viewModelScope.launch {
            try {
                val account = app.tidal.accountId
                val tracks = when {
                    release.isDevicePlaylist -> withContext(Dispatchers.IO) {
                        app.library.playlistTracks(release.id)
                    }

                    ui.value.settings.offline -> withContext(Dispatchers.IO) {
                        val cached = app.library.cache(
                            account,
                            "release:${release.type}:${release.id}"
                        )?.let {
                            app.debugLog.readOrNull(
                                Fault.CACHE_UNREADABLE,
                                "${release.type.name.lowercase()} songs"
                            ) { JsonCodec.decodeTracks(it) }
                        }
                        val saved = app.library.localTracks()
                        val byId = saved.associateBy(Track::id)
                        cached?.mapNotNull { byId[it.id] }
                            ?: saved.filter {
                                release.type == ReleaseType.ALBUM && it.albumId == release.id
                            }
                    }

                    else -> app.tidal.allTracks(release).also { tracks ->
                        withContext(Dispatchers.IO) {
                            app.library.cache(
                                account,
                                "release:${release.type}:${release.id}",
                                JsonCodec.encodeTracks(tracks)
                            )
                        }
                    }
                }
                ui.update { it.copy(detailTracks = tracks, detailLoading = false) }
                if (release.type == ReleaseType.ARTIST && !ui.value.settings.offline) {
                    val albums = app.tidal.artistAlbums(release.id)
                    ui.update { it.copy(detailAlbums = albums) }
                }
            } catch (error: Exception) {
                logged(error, Fault.DETAIL_LOAD_FAILED, release.type.name.lowercase())
                ui.update { it.copy(detailLoading = false, error = userMessage(error)) }
            }
        }
    }
    fun closeDetail() {
        if (ui.value.routes.isNotEmpty()) {
            ui.update { it.copy(routes = it.routes.dropLast(1)) }
            return
        }
        detailJob?.cancel()
        ui.update { it.copy(detail = null, detailTracks = emptyList(), error = null) }
    }
    fun closeAll() {
        detailJob?.cancel()
        ui.update {
            it.copy(routes = emptyList(), detail = null, detailTracks = emptyList(), error = null)
        }
    }

    /**
     * Plays [tracks] from [index]. While shuffle is on, the tracks after the first one play in
     * random order. [shuffle] turns shuffle on or off first. Without it, shuffle stays as it is.
     */
    fun play(list: List<Track>, index: Int = 0, source: String = "", shuffle: Boolean? = null) {
        if (list.isEmpty()) return
        // While AI content is not allowed, a marked track is left out of the queue, and one that
        // was chosen gives its place to the next track that may play.
        val start = AiContent.startIndex(list, index, aiAllowed) ?: run {
            aiContentIsOff()
            return
        }
        val tracks = AiContent.playable(list, aiAllowed)
        preferences.edit().putString("source", source).apply()
        ui.update { it.copy(playback = it.playback.copy(source = source)) }
        val player = controller
            ?: run {
                app.debugLog.add(Category.QUEUE, "play request dropped: player not connected")
                notify(app.getString(R.string.notify_service_starting))
                return
            }
        ui.update { it.copy(playback = it.playback.copy(error = null, noConnection = false)) }
        app.debugLog.add(
            Category.QUEUE,
            "new queue: ${tracks.size} songs" + (
                if (tracks.size < list.size) {
                    ", ${list.size - tracks.size} AI songs left out"
                } else {
                    ""
                }
                ) + ", starting with this song",
            DebugLog.song(list[start])
        )
        if (shuffle != null && player.shuffleModeEnabled != shuffle) {
            player.shuffleModeEnabled = shuffle
        }
        val shuffled = shuffle ?: player.shuffleModeEnabled
        // With shuffle on, the chosen track plays first and every other track is still to come, so
        // that all of them take part.
        val queue = if (shuffled) {
            listOf(tracks[start]) + tracks.filterIndexed { position, _ -> position != start }
        } else {
            tracks
        }
        player.setMediaItems(queue.map { queueItem(it) }, if (shuffled) 0 else start, 0)
        if (shuffled) reshuffleOnceApplied(player, queue.size, queue.first().id)
        player.prepare()
        player.play()
    }

    /**
     * Shuffles the new queue once the player holds it. The service resolves the tracks before it
     * applies a new queue, so a command that is sent right after the queue would shuffle the
     * previous queue, and the new one would play in its original order.
     */
    private fun reshuffleOnceApplied(player: Player, size: Int, firstId: String) {
        val listener = object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (player.mediaItemCount != size || player.getMediaItemAt(0).mediaId != firstId) {
                    return
                }
                player.removeListener(this)
                (player as? MediaController)?.sendCustomCommand(
                    PlaybackCommands.Reshuffle,
                    android.os.Bundle.EMPTY
                )
            }
        }
        player.addListener(listener)
        // A queue that arrives unchanged raises no event, and the listener is not kept for ever.
        viewModelScope.launch {
            delay(10_000)
            player.removeListener(listener)
        }
    }
    fun togglePlay() {
        controller?.let { player ->
            if (player.isPlaying) {
                player.pause()
            } else {
                if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
                if (player.playerError != null || player.playbackState == Player.STATE_IDLE) {
                    player.prepare()
                }
                player.play()
            }
        }
    }
    private fun updateSleepTimer(extras: android.os.Bundle) {
        ui.update {
            it.copy(
                sleepEndsAt = extras.getLong(PlaybackCommands.EXTRA_ENDS_AT, 0),
                sleepAtTrackEnd = extras.getBoolean(PlaybackCommands.EXTRA_AT_TRACK_END, false)
            )
        }
    }

    /**
     * Pauses playback after [minutes], or at the end of the current track. Zero minutes without the
     * flag turns the timer off.
     */
    fun setSleepTimer(minutes: Int, endOfTrack: Boolean = false) {
        controller?.sendCustomCommand(
            PlaybackCommands.SleepTimer,
            android.os.Bundle().apply {
                putInt(PlaybackCommands.ARG_MINUTES, minutes)
                putBoolean(PlaybackCommands.ARG_END_OF_TRACK, endOfTrack)
            }
        )
    }

    fun seek(position: Long) {
        controller?.seekTo(position.coerceAtLeast(0))
    }
    fun next() {
        controller?.seekToNextMediaItem()
    }
    fun previous() {
        controller?.let {
            if (it.currentPosition > 3000) {
                it.seekTo(0)
            } else {
                it.seekToPreviousMediaItem()
            }
        }
    }
    fun toggleShuffle() {
        controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled }
    }
    fun toggleRepeat() {
        controller?.let { it.repeatMode = (it.repeatMode + 1) % 3 }
    }
    fun queue(track: Track, next: Boolean = false) {
        if (AiContent.blocked(track, aiAllowed)) {
            aiContentIsOff()
            return
        }
        val player = controller ?: return
        if (player.mediaItemCount == 0) {
            play(listOf(track))
            return
        }
        // A track added by hand plays ahead of the rest of the queue, so "Add to queue" goes after
        // the tracks that were added before it.
        app.debugLog.add(
            Category.QUEUE,
            if (next) "queued to play next" else "added to queue",
            DebugLog.song(track)
        )
        player.addMediaItem(
            QueueOrder.insertIndex(player.manualMarks(), player.currentMediaItemIndex, next),
            app.sources.unresolved(track, manual = true)
        )
        notify(app.getString(if (next) R.string.notify_plays_next else R.string.notify_added_queue))
    }
    fun removeQueue(index: Int) {
        ui.value.playback.queue.getOrNull(index)?.let {
            app.debugLog.add(Category.QUEUE, "removed from queue", DebugLog.song(it))
        }
        controller?.removeMediaItem(index)
    }
    fun moveQueue(from: Int, to: Int) {
        controller?.let {
            if (to in 0 until it.mediaItemCount) {
                it.moveMediaItem(from, to)
            }
        }
    }
    fun jumpTo(index: Int) {
        controller?.let {
            it.seekToDefaultPosition(index)
            it.play()
        }
    }
    fun clearQueue() {
        app.debugLog.add(Category.QUEUE, "queue cleared")
        controller?.clearMediaItems()
    }

    /** Stops playback and empties the queue, which hides the mini player. */
    fun stopPlayback() {
        app.debugLog.add(Category.QUEUE, "playback stopped: queue cleared")
        controller?.let {
            it.stop()
            it.clearMediaItems()
        }
    }

    fun favorite(track: Track) = viewModelScope.launch {
        val account = app.tidal.accountId
        val saved = switches.flip(
            "track:${track.id}",
            { ui.value.favorites.any { it.id == track.id } }
        ) { save ->
            try {
                withContext(Dispatchers.IO) {
                    app.library.setFavorite(track, save)
                    if (!track.isFile) app.library.queueFavorite(account, track.id, save)
                }
            } catch (error: Exception) {
                logged(error, Fault.LIBRARY_WRITE_FAILED, "favorite", DebugLog.song(track))
                notify(app.getString(R.string.notify_track_not_saved))
                return@flip null
            }
            if (!save) cloudFavorites = cloudFavorites.filterNot { it.id == track.id }
            refreshLocal()
            save
        } ?: return@launch
        // The download of saved tracks starts with the save. A track that was saved earlier, or in
        // another app, is not downloaded.
        if (saved && !track.isFile && ui.value.settings.downloadSaved &&
            DownloadRequests.hasRoom(app)
        ) {
            download(track, quiet = true)
        }
        if (!track.isFile && app.tidal.signedIn && !ui.value.settings.offline) {
            try {
                favoriteSyncLock.withLock { drainFavorites(account) }
            } catch (error: Exception) {
                logged(error, Fault.TIDAL_ACTION_FAILED, "favorite not sent", DebugLog.song(track))
                notify(app.getString(R.string.notify_saved_local_failed, userMessage(error)))
            }
        }
    }

    private suspend fun drainFavorites(account: String) {
        while (account.isNotBlank() && account == app.tidal.accountId &&
            !ui.value.settings.offline
        ) {
            val changes = withContext(Dispatchers.IO) { app.library.pendingFavorites(account) }
            if (changes.isEmpty()) return
            var refused = 0
            FavoriteSync.upload(
                changes,
                active = { account == app.tidal.accountId && !ui.value.settings.offline },
                send = { id, favorite -> app.tidal.setFavorite(id, favorite) },
                sent = { id, favorite ->
                    val track = withContext(Dispatchers.IO) {
                        app.library.favoriteSynced(account, id, favorite)
                        app.library.get(id)
                    }
                    if (account == app.tidal.accountId) {
                        cloudFavorites = if (favorite && track != null) {
                            (listOf(track) + cloudFavorites).distinctBy(Track::id)
                        } else {
                            cloudFavorites.filterNot { it.id == id }
                        }
                    }
                },
                rejected = { id, favorite, answer ->
                    // TIDAL refuses this change for good, so it leaves the waiting changes and the
                    // sync goes on. A track that could not be saved is not shown as saved.
                    withContext(Dispatchers.IO) {
                        app.debugLog.fault(
                            Fault.TIDAL_ACTION_FAILED,
                            "${if (favorite) "save" else "removal"} refused for good",
                            answer,
                            app.library.get(id)?.let(DebugLog::song)
                        )
                        app.library.favoriteSynced(account, id, favorite)
                        if (favorite) {
                            app.library.get(id)?.let {
                                app.library.setFavorite(it, false)
                            }
                        }
                    }
                    refused++
                }
            )
            if (account != app.tidal.accountId || ui.value.settings.offline) return
            if (refused > 0) {
                notify(
                    app.resources.getQuantityString(
                        R.plurals.notify_favorites_refused,
                        refused,
                        refused
                    )
                )
            }
            withContext(Dispatchers.IO) {
                app.library.cache(account, "favorites", JsonCodec.encodeTracks(cloudFavorites))
            }
            refreshLocal()
        }
    }

    /**
     * Answers the first-launch screen. The listener either signed in or chose to use local music
     * only.
     */
    fun finishWelcome() {
        settings { it.copy(welcomeDone = true) }
    }

    /** The permissions page was answered. */
    fun finishSetup() {
        settings { it.copy(setupPending = false, setupShown = true) }
    }

    /**
     * Saves new downloads in the folder that the listener picked. Downloads that exist stay where
     * they are, and the library keeps their addresses. A folder that cannot hold files is refused.
     * [announce] is false on the permissions page, which is the first set-up and says nothing about
     * a change.
     */
    fun setDownloadFolder(tree: Uri, announce: Boolean = true) =
        viewModelScope.launch(Dispatchers.IO) {
            try {
                app.contentResolver.takePersistableUriPermission(
                    tree,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                useDownloadFolder(tree, announce)
            } catch (error: Exception) {
                logged(error, Fault.DOWNLOAD_FOLDER_UNUSABLE, "folder not taken")
                notify(app.getString(R.string.notify_download_folder_unusable))
            }
        }

    /** Uses [tree] for new downloads when it can hold files. It must run off the main thread. */
    internal fun useDownloadFolder(tree: Uri, announce: Boolean) {
        if (!app.downloadFiles.usable(tree)) {
            notify(app.getString(R.string.notify_download_folder_unusable))
            return
        }
        settings { it.copy(downloadFolder = tree.toString()) }
        if (announce) notify(app.getString(R.string.notify_download_folder_changed))
    }

    fun addDeviceFolder(tree: Uri) = viewModelScope.launch(Dispatchers.IO) {
        try {
            app.folders.add(tree)
        } catch (error: Exception) {
            logged(error, Fault.FOLDER_SCAN_FAILED, "folder not added")
            notify(app.getString(R.string.notify_folder_failed))
        }
    }
    fun removeDeviceFolder(id: String) = viewModelScope.launch {
        libraryWrite(Fault.LIBRARY_WRITE_FAILED, "folder not removed") { app.folders.remove(id) }
    }
    fun rescanDeviceFolder(id: String) = viewModelScope.launch(Dispatchers.IO) {
        app.library.folders().firstOrNull { it.id == id }?.let(app.folders::rescan)
    }

    fun import(uris: List<Uri>) = viewModelScope.launch {
        var imported = 0
        var alreadyThere = 0
        for (uri in uris) {
            try {
                app.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                // A file that a download became comes back as the downloaded track, which has the
                // id of the TIDAL song and not the id of a file.
                if (app.importer.import(uri, direct = true).isFile) imported++ else alreadyThere++
            } catch (error: Exception) {
                logged(error, Fault.IMPORT_FAILED, "file added by hand")
                notify(app.getString(R.string.notify_import_failed))
            }
        }
        if (imported > 0) {
            notify(
                app.resources.getQuantityString(R.plurals.notify_files_added, imported, imported)
            )
        } else if (alreadyThere > 0) {
            notify(app.getString(R.string.notify_already_local))
        }
    }

    fun download(track: Track, quiet: Boolean = false) = viewModelScope.launch {
        // A track that may not play is not downloaded either, whichever rule or button asked for
        // it.
        if (AiContent.blocked(track, aiAllowed)) {
            if (!quiet) aiContentIsOff()
            return@launch
        }
        if (track.onDevice ||
            withContext(Dispatchers.IO) { app.library.get(track.id)?.onDevice == true }
        ) {
            if (!quiet) notify(app.getString(R.string.notify_already_local))
            return@launch
        }
        if (!app.tidal.signedIn) {
            if (!quiet) notify(app.getString(R.string.notify_download_sign_in))
            return@launch
        }
        if (ui.value.settings.offline) {
            if (!quiet) notify(app.getString(R.string.notify_download_offline))
            return@launch
        }
        val queued = libraryWrite(
            Fault.LIBRARY_WRITE_FAILED,
            "download not queued",
            tell = !quiet
        ) { app.downloads.add(listOf(track)) }
        if (queued && !quiet) notifyQueued()
    }

    /**
     * Downloads the songs of a whole page. They go into the queue in one step, however many they
     * are.
     */
    fun downloadAll(tracks: List<Track>) = viewModelScope.launch {
        if (tracks.size == 1) {
            download(tracks.single())
            return@launch
        }
        val missing = withContext(Dispatchers.IO) {
            val local = app.library.localTracks().mapTo(HashSet(), Track::id)
            AiContent.playable(tracks, aiAllowed).filterNot { it.onDevice || it.id in local }
        }
        if (missing.isEmpty()) return@launch
        if (!app.tidal.signedIn) {
            notify(app.getString(R.string.notify_download_sign_in))
            return@launch
        }
        if (ui.value.settings.offline) {
            notify(app.getString(R.string.notify_download_offline))
            return@launch
        }
        val queued = libraryWrite(Fault.LIBRARY_WRITE_FAILED, "downloads not queued") {
            app.downloads.add(missing)
        }
        if (queued) notifyQueued()
    }

    private fun notifyQueued() = notify(
        app.getString(
            if (ui.value.settings.downloadOnWifi && !app.sources.wifi()) {
                R.string.notify_download_queued_wifi
            } else {
                R.string.notify_download_queued
            }
        )
    )

    /** The rows of the queue of downloads from place [offset] on. */
    suspend fun downloadRows(offset: Int, limit: Int): List<Download> =
        withContext(Dispatchers.IO) { app.downloads.list.rows(offset, limit) }

    fun cancelDownload(track: Track) {
        app.debugLog.add(Category.DL, "download cancelled by user", DebugLog.song(track))
        viewModelScope.launch {
            libraryWrite(Fault.LIBRARY_WRITE_FAILED, "download not cancelled") {
                app.downloads.cancel(track.id)
            }
        }
    }

    /**
     * Stops every download that waits or runs. Downloads that finished stay on the device, and a
     * failed one stays in the list until it is cleared.
     */
    fun cancelAllDownloads() {
        app.debugLog.add(Category.DL, "${ui.value.downloads.waiting} downloads cancelled by user")
        viewModelScope.launch {
            libraryWrite(Fault.LIBRARY_WRITE_FAILED, "downloads not cancelled") {
                app.downloads.cancelAll()
            }
        }
    }
    fun clearDownloadHistory() {
        viewModelScope.launch {
            libraryWrite(Fault.LIBRARY_WRITE_FAILED, "failed downloads not cleared") {
                app.downloads.list.removeFailed()
            }
        }
    }

    fun removeLocal(track: Track) = viewModelScope.launch {
        try {
            controller?.let { player ->
                if (track.isFile) {
                    (player.mediaItemCount - 1 downTo 0).filter {
                        player.getMediaItemAt(it).mediaId == track.id
                    }.forEach(player::removeMediaItem)
                } else if (player.currentMediaItem?.mediaId == track.id) {
                    player.stop()
                }
            }
            withContext(Dispatchers.IO) {
                app.downloads.cancel(track.id)
                if (track.localUri?.startsWith("opentune-offline:") == true) {
                    app.sources.removeOffline(track.id)
                }
                // The file of a download lies in the download folder. A file that Android does not
                // let the app remove stays, and the track leaves the library.
                else if (track.isDownload && track.localUri != null) {
                    app.downloadFiles.delete(Uri.parse(track.localUri))
                }
                app.library.removeLocal(track.id)
                if (track.isFile && track.localUri?.startsWith("content:") == true) {
                    runCatching {
                        app.contentResolver.releasePersistableUriPermission(
                            Uri.parse(track.localUri),
                            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    }.onFailure {
                        app.debugLog.add(
                            Category.APP,
                            "file permission not released: ${DebugLog.describe(it)}",
                            DebugLog.song(track)
                        )
                    }
                }
            }
            ui.value.detail?.takeIf { it.isDevicePlaylist }?.let(::open)
        } catch (error: Exception) {
            logged(
                error,
                Fault.FILE_DELETE_FAILED,
                "song not removed from the device",
                DebugLog.song(track)
            )
            notify(app.getString(R.string.notify_remove_failed))
        }
    }

    fun createPlaylist(title: String, initialTrack: Track? = null) =
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (title.isNotBlank()) {
                    val playlist = app.library.createPlaylist(title)
                    initialTrack?.let { app.library.addToPlaylist(playlist.id, it) }
                    notify(app.getString(R.string.notify_playlist_created))
                }
            } catch (error: Exception) {
                app.debugLog.fault(Fault.PLAYLIST_SAVE_FAILED, "new playlist", error)
                notify(app.getString(R.string.notify_playlist_not_saved))
            }
        }
    fun addToPlaylist(playlist: LocalPlaylist, track: Track) = viewModelScope.launch {
        if (libraryWrite(Fault.PLAYLIST_SAVE_FAILED, "song not added") {
                app.library.addToPlaylist(playlist.id, track)
            }
        ) {
            notify(app.getString(R.string.notify_added_to, playlist.title))
        }
    }
    fun deletePlaylist(id: String) = viewModelScope.launch {
        if (libraryWrite(Fault.PLAYLIST_SAVE_FAILED, "not deleted") {
                app.library.deletePlaylist(id)
            }
        ) {
            closeDetail()
        }
    }

    fun settings(transform: (Settings) -> Settings) {
        app.settings.update(transform)
    }

    /**
     * Loads lyrics for the current track. Results, including "no lyrics", are cached on the device.
     */
    fun loadLyrics() {
        val track = ui.value.playback.track ?: return
        val current = ui.value
        if (current.lyricsTrackId == track.id && current.lyricsStatus in
            setOf(LyricsStatus.Ready, LyricsStatus.None, LyricsStatus.Loading)
        ) {
            return
        }
        lyricsJob?.cancel()
        lyricsJob = viewModelScope.launch {
            ui.update {
                it.copy(
                    lyrics = null,
                    lyricsStatus = LyricsStatus.Loading,
                    lyricsTrackId = track.id
                )
            }
            if (track.isFile || (track.onDevice && !track.id.all(Char::isDigit))) {
                ui.update { it.copy(lyricsStatus = LyricsStatus.None) }
                return@launch
            }
            val cached =
                withContext(Dispatchers.IO) { app.library.cache("shared", "lyrics:${track.id}") }
            if (cached != null && cached.isNotEmpty()) {
                app.debugLog.readOrNull(Fault.CACHE_UNREADABLE, "lyrics") {
                    LyricsCodec.decode(cached)
                }?.let { lyrics ->
                    ui.update { it.copy(lyrics = lyrics, lyricsStatus = LyricsStatus.Ready) }
                    return@launch
                }
            }
            val knownMissing = track.id in missingLyrics || (
                cached == "" && withContext(Dispatchers.IO) {
                    app.library.cacheAge("shared", "lyrics:${track.id}")
                } < MISSING_LYRICS_MS
                )
            if (knownMissing) {
                ui.update { it.copy(lyricsStatus = LyricsStatus.None) }
                return@launch
            }
            if (ui.value.settings.offline || !app.tidal.signedIn) {
                ui.update { it.copy(lyricsStatus = LyricsStatus.Offline) }
                return@launch
            }
            try {
                val lyrics = app.tidal.lyrics(track.id)
                withContext(Dispatchers.IO) {
                    app.library.cache(
                        "shared",
                        "lyrics:${track.id}",
                        lyrics?.let(LyricsCodec::encode).orEmpty()
                    )
                    app.library.pruneCache("lyrics:", 500)
                }
                if (lyrics == null) missingLyrics += track.id
                ui.update {
                    it.copy(
                        lyrics = lyrics,
                        lyricsStatus = if (lyrics == null) {
                            LyricsStatus.None
                        } else {
                            LyricsStatus.Ready
                        }
                    )
                }
            } catch (error: Exception) {
                logged(error, Fault.LYRICS_FAILED, null, DebugLog.song(track))
                ui.update { it.copy(lyricsStatus = LyricsStatus.Error) }
            }
        }
    }

    /** Plays the best matches for a spoken request such as "play Nujabes". */
    fun playFromSearch(query: String) = viewModelScope.launch {
        val text = query.trim()
        if (text.isEmpty()) return@launch
        val local = withContext(Dispatchers.IO) {
            (app.library.localTracks() + app.library.favorites() + app.library.recent()).filter {
                it.title.contains(text, true) || it.artist.contains(text, true) ||
                    it.album.contains(text, true)
            }
        }
        val remote = if (app.tidal.signedIn && !ui.value.settings.offline) {
            runCatching { app.tidal.search(text).tracks }.getOrElse {
                if (it is CancellationException) throw it
                app.debugLog.fault(Fault.SEARCH_FAILED, "voice request", it)
                emptyList()
            }
        } else {
            emptyList()
        }
        val tracks = (local + remote).distinctBy(Track::id).take(30)
        app.debugLog.add(Category.APP, "voice request: ${tracks.size} songs found")
        if (tracks.isEmpty()) {
            notify(app.getString(R.string.notify_nothing_found, text))
            return@launch
        }
        awaitPlayer()
        play(tracks, 0, app.getString(R.string.nav_search))
    }

    fun scrobbleToken(): String = app.sessions.scrobbleToken().orEmpty()

    fun saveScrobbling(enabled: Boolean, server: String, token: String) {
        try {
            app.sessions.setScrobbleToken(token)
        } catch (error: Exception) {
            // The log cleans the value after the word for a sign-in value, so these lines name the
            // step in other words.
            app.debugLog.fault(Fault.SCROBBLE_FAILED, "login not saved", error)
            notify(app.getString(R.string.notify_token_not_saved))
            return
        }
        settings {
            it.copy(
                scrobble = enabled,
                scrobbleServer = server.trim().ifBlank { "https://api.listenbrainz.org" }
            )
        }
        if (enabled) viewModelScope.launch { app.scrobbler.flush() }
    }

    suspend fun checkScrobbling(server: String, token: String): String = try {
        app.scrobbler.check(server, token.trim())?.let { name ->
            if (name.isBlank()) {
                app.getString(R.string.scrobble_token_valid)
            } else {
                app.getString(R.string.scrobble_token_ok, name)
            }
        }
            ?: app.getString(R.string.error_scrobble_token_rejected)
    } catch (error: ServiceException) {
        app.debugLog.fault(Fault.SCROBBLE_FAILED, "login check", error)
        app.problemText(error)
    } catch (error: java.io.IOException) {
        app.debugLog.fault(Fault.SCROBBLE_FAILED, "login check", error)
        app.getString(R.string.scrobble_unreachable)
    }

    suspend fun listeningStats(days: Int): ListeningStats = withContext(Dispatchers.IO) {
        val since = if (days <= 0) 0L else System.currentTimeMillis() - days * 86_400_000L
        val (plays, listened) = app.library.listeningTotals(since)
        val tracks = app.library.topTracks(since, Int.MAX_VALUE)
        val artists = tracks.groupBy { it.track.artist }.map { (name, entries) ->
            name to
                entries.sumOf { it.plays }
        }.sortedByDescending { it.second }
        ListeningStats(plays, listened / 3_600_000, listened / 60_000 % 60, tracks, artists)
    }

    /** A track that the avoid-repeats window excludes, with the time of its last play. */
    data class ExcludedTrack(val track: Track, val playedAt: Long)

    /** The tracks that the window of [hours] hours excludes now, the latest play first. */
    suspend fun excludedTracks(minutes: Int): List<ExcludedTrack> = withContext(Dispatchers.IO) {
        if (minutes <= 0) {
            emptyList()
        } else {
            app.library.excludedSince(
                System.currentTimeMillis() - minutes * 60_000L
            ).mapNotNull { (id, at) ->
                app.library.get(id)?.let { ExcludedTrack(it, at) }
            }
        }
    }

    /** Lets an excluded track play again at once. */
    fun allowAgain(track: Track) = viewModelScope.launch {
        libraryWrite(Fault.LIBRARY_WRITE_FAILED, "song not allowed again") {
            app.library.allowAgain(track.id)
        }
    }

    fun clearListeningHistory() = viewModelScope.launch {
        if (libraryWrite(Fault.LIBRARY_WRITE_FAILED, "history not cleared") {
                app.library.clearHistory()
            }
        ) {
            notify(app.getString(R.string.notify_history_cleared))
        }
    }

    fun exportBackup(destination: Uri) = exportBackup(destination) {
        io.github.yyan115.opentune.data.BackupManager(app).write(it)
    }

    /** Saves the backup that [write] gives to [destination]. */
    internal fun exportBackup(destination: Uri, write: (java.io.OutputStream) -> Unit) =
        viewModelScope.launch(Dispatchers.IO) {
            var opened = false
            try {
                app.contentResolver.openOutputStream(destination, "wt")!!.use {
                    opened = true
                    write(it)
                }
                notify(app.getString(R.string.notify_backup_saved))
            } catch (error: Exception) {
                // A cut file looks like a backup to the listener, so it does not stay.
                if (opened) discardCutBackup(destination)
                logged(error, Fault.BACKUP_FAILED)
                notify(app.getString(R.string.notify_backup_failed))
            }
        }

    /**
     * Removes the file that a failed write left at [destination]. A provider that refuses the
     * removal gets an empty file instead, which no restore takes for a backup. When that fails as
     * well, the file stays and the debug log says so.
     */
    private fun discardCutBackup(destination: Uri) {
        val removed = try {
            android.provider.DocumentsContract.deleteDocument(app.contentResolver, destination)
        } catch (error: Exception) {
            logged(error, Fault.BACKUP_FAILED, "cut file not removed")
            false
        }
        if (removed) return
        try {
            app.contentResolver.openOutputStream(destination, "wt")?.close()
        } catch (error: Exception) {
            logged(error, Fault.BACKUP_FAILED, "cut file not emptied")
        }
    }

    /** The size of a file in bytes, or -1 when the provider of the file does not tell it. */
    private fun sizeOf(source: Uri): Long {
        val named = app.contentResolver.query(
            source,
            arrayOf(OpenableColumns.SIZE),
            null,
            null,
            null
        )?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else -1L } ?: -1L
        if (named >= 0) return named
        return app.contentResolver.openAssetFileDescriptor(source, "r")?.use { it.length } ?: -1L
    }

    fun importBackup(source: Uri) = viewModelScope.launch(Dispatchers.IO) {
        try {
            // A file that is too large to be a backup is refused before any of it is read.
            if (BackupFile.tooLarge(sizeOf(source))) {
                throw io.github.yyan115.opentune.data.BackupException(
                    Problem.BACKUP_INVALID,
                    "This file is too large to be an OpenTune backup."
                )
            }
            val summary = io.github.yyan115.opentune.data.BackupManager(app).restore {
                app.contentResolver.openInputStream(source)!!
            }
            refreshLocal()
            notify(
                app.getString(
                    R.string.notify_restored,
                    app.resources.getQuantityString(
                        R.plurals.playlist_count,
                        summary.playlists,
                        summary.playlists
                    ),
                    app.resources.getQuantityString(
                        R.plurals.stats_listens,
                        summary.plays,
                        summary.plays
                    )
                )
            )
        } catch (error: IllegalArgumentException) {
            app.debugLog.fault(Fault.RESTORE_FAILED, null, error)
            notify(
                app.getString(
                    (
                        (error as? io.github.yyan115.opentune.data.BackupException)?.problem
                            ?: Problem.BACKUP_INVALID
                        ).textRes()
                )
            )
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            app.debugLog.fault(Fault.RESTORE_FAILED, "file unreadable", error)
            notify(app.getString(R.string.notify_backup_unreadable))
        }
    }

    fun retryLyrics() {
        ui.update { it.copy(lyricsStatus = LyricsStatus.Idle, lyricsTrackId = "") }
        loadLyrics()
    }

    fun showCredits(kind: String, id: String, title: String) {
        ui.update { it.copy(credits = CreditsUi(title)) }
        viewModelScope.launch {
            try {
                val credits = app.tidal.credits(kind, id)
                ui.update { state ->
                    state.credits?.let {
                        state.copy(credits = it.copy(loading = false, credits = credits))
                    }
                        ?: state
                }
            } catch (error: Exception) {
                logged(error, Fault.DETAIL_LOAD_FAILED, "credits of a $kind")
                ui.update { state ->
                    state.credits?.let {
                        state.copy(credits = it.copy(loading = false, error = userMessage(error)))
                    }
                        ?: state
                }
            }
        }
    }
    fun dismissCredits() {
        ui.update { it.copy(credits = null) }
    }

    /**
     * When the queue ends, keeps playing music that resembles the last track, as TIDAL's own apps
     * do.
     */
    private fun continueWithSimilarMusic(player: Player) {
        val state = ui.value
        val last = state.playback.queue.lastOrNull() ?: return
        val stays = when {
            !state.settings.autoplay -> "autoplay is off"
            !state.signedIn -> "no TIDAL account"
            state.settings.offline -> "offline mode is on"
            last.isFile -> "the last song is a local file"
            else -> null
        }
        if (stays != null) {
            app.debugLog.add(Category.QUEUE, "autoplay skipped: $stays")
            return
        }
        viewModelScope.launch {
            val known = state.playback.queue.map(Track::id).toSet()
            val similar = try {
                fresh(
                    playable(app.tidal.trackRadio(last.id)).filterNot {
                        it.id in
                            known
                    },
                    "autoplay"
                )
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                app.debugLog.fault(Fault.AUTOPLAY_FAILED, null, error)
                return@launch
            }
            if (similar.isEmpty()) return@launch
            val first = player.mediaItemCount
            player.addMediaItems(similar.map(app.sources::unresolved))
            player.seekTo(first, 0)
            player.play()
        }
    }

    private val aiAllowed get() = ui.value.settings.allowAiContent

    /**
     * The tracks that may play. Radio, mixes and the music that follows the queue take only these.
     */
    private fun playable(tracks: List<Track>) = AiContent.playable(tracks, aiAllowed)

    /** Tells the listener why a track that TIDAL marks as AI-generated does not play. */
    fun aiContentIsOff() = notify(app.getString(R.string.notify_ai_off))

    /**
     * The ids of the tracks that played within the window of the avoid repeats setting. Empty when
     * the setting is off.
     */
    private suspend fun recentlyPlayed(): Set<String> {
        val minutes = ui.value.settings.avoidRepeatMinutes
        return if (minutes <= 0) {
            emptySet()
        } else {
            withContext(Dispatchers.IO) {
                app.library.playedSince(System.currentTimeMillis() - minutes * 60_000L)
            }
        }
    }

    /**
     * The songs of [tracks] that were not played lately, and a line in the debug log that says how
     * many that were.
     */
    private suspend fun fresh(tracks: List<Track>, source: String): List<Track> {
        val kept = RepeatPolicy.dropRecent(tracks, Track::id, recentlyPlayed())
        app.debugLog.add(
            Category.QUEUE,
            "$source: ${kept.size} songs" + if (kept.size < tracks.size) {
                ", ${tracks.size - kept.size} played lately left out"
            } else {
                ""
            }
        )
        return kept
    }

    fun playTrackRadio(track: Track) = accountAction {
        val radio = fresh(
            playable(app.tidal.trackRadio(track.id)).filterNot { it.id == track.id },
            "track radio"
        )
        if (radio.isEmpty()) {
            notify(app.getString(R.string.notify_no_radio_track))
        } else {
            play(listOf(track) + radio)
        }
    }
    fun playArtistRadio(artistId: String) = accountAction {
        val radio = fresh(playable(app.tidal.artistRadio(artistId)), "artist radio")
        if (radio.isEmpty()) notify(app.getString(R.string.notify_no_radio_artist)) else play(radio)
    }
    fun playArtistTopTracks(artistId: String, shuffle: Boolean = false) = accountAction {
        val tracks = playable(app.tidal.artistTopTracks(artistId))
        if (tracks.isEmpty()) {
            notify(app.getString(R.string.notify_artist_empty))
        } else {
            playTracks(tracks, shuffle)
        }
    }
    fun playMix(mixId: String, shuffle: Boolean = false) = accountAction {
        val tracks = playable(app.tidal.mixTracks(mixId))
        if (tracks.isEmpty()) {
            notify(app.getString(R.string.notify_mix_empty))
        } else {
            playTracks(tracks, shuffle)
        }
    }

    /**
     * Plays [tracks] from the first one, or shuffled from a random one. Playing in order leaves
     * shuffle as it is.
     */
    fun playTracks(list: List<Track>, shuffle: Boolean, source: String = "") {
        if (list.isEmpty()) return
        val tracks = playable(list)
        if (tracks.isEmpty()) {
            aiContentIsOff()
            return
        }
        play(
            tracks,
            if (shuffle) tracks.indices.random() else 0,
            source,
            if (shuffle) true else null
        )
    }

    /**
     * Loads the playlists and folders inside a folder. The last result stays on screen until a new
     * one arrives.
     */
    fun loadFolder(id: String = TidalClient.ROOT_FOLDER) = viewModelScope.launch {
        val account = app.tidal.accountId
        if (account.isBlank()) return@launch
        if (ui.value.folders[id] == null) {
            withContext(Dispatchers.IO) { app.library.cache(account, "folder:$id") }?.let {
                app.debugLog.readOrNull(Fault.CACHE_UNREADABLE, "folder") {
                    JsonCodec.decodeReleases(it)
                }
            }
                ?.let { list -> ui.update { it.copy(folders = it.folders + (id to list)) } }
        }
        if (!ui.value.signedIn || ui.value.settings.offline) return@launch
        try {
            val list = app.tidal.playlistFolder(id)
            withContext(Dispatchers.IO) {
                app.library.cache(account, "folder:$id", JsonCodec.encodeReleases(list))
            }
            ui.update { it.copy(folders = it.folders + (id to list)) }
        } catch (error: Exception) {
            logged(error, Fault.LIBRARY_LOAD_FAILED, "playlist folder")
            if (ui.value.folders[id] == null) notify(userMessage(error))
        }
    }

    private suspend fun refreshFolders() {
        ui.value.folders.keys.plus(TidalClient.ROOT_FOLDER).forEach { loadFolder(it).join() }
    }

    fun createFolder(name: String) = accountAction {
        if (name.isBlank()) return@accountAction
        app.tidal.createFolder(name)
        refreshFolders()
        notify(app.getString(R.string.notify_folder_created))
    }

    fun renameFolder(folder: Release, name: String) = accountAction {
        if (name.isBlank()) return@accountAction
        app.tidal.renameFolder(folder.id, name)
        refreshFolders()
    }

    /**
     * Deletes a folder after moving its playlists to the top level, because TIDAL hides the
     * playlists of a deleted folder.
     */
    fun deleteFolder(folder: Release) = accountAction {
        val inside = app.tidal.playlistFolder(folder.id)
        if (inside.any { it.type == ReleaseType.FOLDER }) {
            notify(app.getString(R.string.notify_folder_nested))
            return@accountAction
        }
        inside.forEach { app.tidal.moveToFolder(it.id, TidalClient.ROOT_FOLDER) }
        app.tidal.removeFolder(folder.id)
        ui.update { it.copy(folders = it.folders - folder.id) }
        refreshFolders()
        notify(app.getString(R.string.notify_folder_deleted))
    }

    fun moveToFolder(playlist: Release, folderId: String) = accountAction {
        app.tidal.moveToFolder(playlist.id, folderId)
        refreshFolders()
    }

    fun toggleFollow(artist: Release) = accountAction {
        switches.flip("follow:${artist.id}", {
            ui.value.artists.any { it.id == artist.id }
        }) { follow ->
            app.tidal.setArtistFollowed(artist.id, follow)
            ui.update { it.copy(artists = it.artists.withSaved(artist, follow, Release::id)) }
            val next = ui.value.artists
            withContext(Dispatchers.IO) {
                app.library.cache(app.tidal.accountId, "artists", JsonCodec.encodeReleases(next))
            }
        }
    }

    fun rememberSearch(text: String) {
        val value = text.trim()
        if (value.length < 2) return
        val next = (
            listOf(value) +
                ui.value.recentSearches.filterNot { it.equals(value, ignoreCase = true) }
            ).take(10)
        ui.update { it.copy(recentSearches = next) }
        searchPreferences.edit().putString("recent", org.json.JSONArray(next).toString()).apply()
    }
    fun clearSearches() {
        ui.update { it.copy(recentSearches = emptyList()) }
        searchPreferences.edit().remove("recent").apply()
    }

    /**
     * Saves the queue as a playlist on the account or on the device. A queue with a local file can
     * only go to the device.
     */
    fun saveQueueAsPlaylist(title: String, home: PlaylistHome = PlaylistHome.Device) =
        viewModelScope.launch(Dispatchers.IO) {
            val queue = ui.value.playback.queue
            if (title.isBlank() || queue.isEmpty()) return@launch
            try {
                val onAccount = home == PlaylistHome.Account && app.tidal.signedIn &&
                    !ui.value.settings.offline && queue.none(Track::isFile)
                val name = if (onAccount) {
                    val playlist = app.tidal.createPlaylist(title.trim())
                    ui.update { it.copy(playlists = it.playlists + playlist) }
                    queue.map(Track::id).distinct().chunked(50).forEach {
                        app.tidal.addToPlaylist(playlist.id, it)
                    }
                    playlist.title
                } else {
                    val playlist = app.library.createPlaylist(title)
                    queue.forEach { app.library.addToPlaylist(playlist.id, it) }
                    playlist.title
                }
                notify(
                    app.resources.getQuantityString(
                        R.plurals.notify_queue_saved,
                        queue.size,
                        queue.size,
                        name
                    )
                )
            } catch (error: Exception) {
                logged(error, Fault.PLAYLIST_SAVE_FAILED, "queue as a playlist")
                notify(app.getString(R.string.notify_playlist_not_saved))
            }
        }

    // The tracks of the queue by their JSON text, so that a track is read once however often the
    // player reports.
    private val decodedTracks = HashMap<String, Track>()

    // A song of the player that cannot be read is written down once, not at every update.
    private val undecodable = HashSet<String>()

    /**
     * A queue item for [track], which the player reports back. The track is known, so a long queue
     * is not read from its texts on the main thread.
     */
    private fun queueItem(track: Track, manual: Boolean = false): MediaItem =
        app.sources.unresolved(track, manual).also { item ->
            item.songRecord?.let { decodedTracks[it] = track }
        }

    private fun updatePlayback(rebuildQueue: Boolean = true) {
        val player = controller ?: return
        val queue = if (!rebuildQueue) {
            ui.value.playback.queue
        } else {
            val texts = (0 until player.mediaItemCount).mapNotNull { index ->
                player.getMediaItemAt(index).songRecord
            }
            val tracks = texts.mapNotNull { text ->
                decodedTracks[text]
                    ?: if (text in undecodable) {
                        null
                    } else {
                        app.debugLog.readOrNull(Fault.QUEUE_UNREADABLE, "song of the player") {
                            JsonCodec.decodeTrack(JSONObject(text))
                        }.also {
                            if (it == null) {
                                undecodable += text
                            } else {
                                decodedTracks[text] = it
                            }
                        }
                    }
            }
            decodedTracks.keys.retainAll(texts.toSet())
            tracks
        }
        // The format comes from one place, the same as in the clock above. A controller does not
        // receive the tag of an item, and the copy of a song in the queue often has no format, so
        // reading either here blanked the format at every event of the player until the next tick.
        val quality = qualityOf(queue.getOrNull(player.currentMediaItemIndex), ui.value.local)
        loadPlayerCovers(
            queue.getOrNull(player.currentMediaItemIndex),
            queue.getOrNull(player.nextMediaItemIndex)
        )
        ui.update {
            it.copy(
                playback = it.playback.copy(
                    queue = queue, index = player.currentMediaItemIndex.coerceAtLeast(0),
                    playing = player.isPlaying,
                    buffering = player.playbackState == Player.STATE_BUFFERING,
                    shuffle = player.shuffleModeEnabled,
                    repeat = player.repeatMode, quality = quality,
                    nextIndex = player.nextMediaItemIndex, known = true,
                    error = if (player.playerError == null) {
                        null
                    } else {
                        it.playback.error
                    },
                    noConnection = player.playerError != null && it.playback.noConnection
                )
            )
        }
    }

    private var coversLoadedFor: Pair<String?, String?>? = null

    /**
     * Loads the covers of the song that plays and of the next one into memory, at the address that
     * the player uses. A song that changes while the phone is locked then shows its cover at once
     * when the screen comes back, without the empty tile of a cover that loads.
     */
    private fun loadPlayerCovers(current: Track?, next: Track?) {
        val pair = current?.id to next?.id
        if (pair == coversLoadedFor) return
        coversLoadedFor = pair
        val offline = ui.value.settings.offline
        val loader = coil3.SingletonImageLoader.get(app)
        listOfNotNull(current, next).mapNotNull {
            io.github.yyan115.opentune.core.ArtworkSize.large(it.artwork).takeIf { _ -> !offline }
                ?: it.artwork
        }.forEach { address ->
            loader.enqueue(
                coil3.request.ImageRequest.Builder(
                    app
                ).data(address).memoryCacheKey(address).build()
            )
        }
    }

    /**
     * The format of [track] as the player shows it: the stream that plays, then the record of the
     * song, then the file on the device.
     */
    private fun qualityOf(track: Track?, local: List<Track>): String = track?.let {
        PlaybackQuality.of(
            app.sources.quality(it.id),
            it.quality,
            local.firstOrNull { saved -> saved.id == it.id }?.quality
        )
    }.orEmpty()

    private fun restoreQueue() {
        if ((controller?.mediaItemCount ?: 0) > 0) return
        val saved = preferences.getString("queue", null) ?: return
        val tracks = app.debugLog.readOrNull(Fault.QUEUE_UNREADABLE, "saved queue") {
            JsonCodec.decodeTracks(saved)
        }.orEmpty()
        if (tracks.isEmpty()) return
        val index = preferences.getInt("index", 0).coerceIn(tracks.indices)
        val position = preferences.getLong("position", 0)
        val shuffle = preferences.getBoolean("shuffle", false)
        val repeat = preferences.getInt("repeat", Player.REPEAT_MODE_OFF)
        controller?.let {
            // The saved queue is in the order it was shuffled to, so shuffle is set before the
            // tracks and does not shuffle them again.
            it.shuffleModeEnabled = shuffle
            val manual = QueueOrder.decode(preferences.getString("manual", null), tracks.size)
            it.setMediaItems(
                tracks.mapIndexed { place, track -> queueItem(track, manual[place]) },
                index,
                position
            )
            it.repeatMode = repeat
            ui.update { state ->
                state.copy(
                    playback = state.playback.copy(
                        source = preferences.getString("source", "").orEmpty()
                    )
                )
            }
        }
    }

    fun canEdit(release: Release): Boolean = release.type == ReleaseType.PLAYLIST && (
        release.isDevicePlaylist || (
            app.tidal.signedIn && release.ownerId.isNotBlank() &&
                release.ownerId == app.tidal.accountId
            )
        )

    /**
     * Searches TIDAL for tracks, for the sheet that adds songs to a playlist. A failed search finds
     * nothing.
     */
    suspend fun searchTracks(text: String): List<Track> = try {
        app.tidal.search(text).tracks
    } catch (error: Exception) {
        logged(error, Fault.SEARCH_FAILED, "songs to add")
        emptyList()
    }

    private val playlistLock = kotlinx.coroutines.sync.Mutex()

    /**
     * Adds a track to a playlist of the account or to a playlist made on the device. A page of the
     * playlist that is open shows the new track.
     */
    fun addToPlaylist(playlist: Release, track: Track, quiet: Boolean = false) =
        viewModelScope.launch {
            if (!canEdit(playlist)) return@launch
            try {
                playlistLock.withLock {
                    if (playlist.isDevicePlaylist) {
                        withContext(Dispatchers.IO) {
                            app.library.addToPlaylist(playlist.id, track)
                        }
                    } else {
                        if (!app.tidal.signedIn || ui.value.settings.offline) {
                            notify(app.getString(R.string.notify_account_change))
                            return@withLock
                        }
                        app.tidal.addToPlaylist(playlist.id, track.id)
                    }
                }
                if (ui.value.detail?.id == playlist.id) openDetail(playlist)
                if (!quiet) notify(app.getString(R.string.notify_added_to, playlist.title))
            } catch (error: Exception) {
                logged(error, Fault.PLAYLIST_SAVE_FAILED, "song not added", DebugLog.song(track))
                notify(userMessage(error))
            }
        }

    /** Creates a playlist on the account or on the device and puts [initialTrack] in it. */
    fun createPlaylist(title: String, home: PlaylistHome, initialTrack: Track? = null) {
        if (home == PlaylistHome.Account && app.tidal.signedIn && initialTrack?.isFile != true) {
            createCloudPlaylist(title, initialTrack)
        } else {
            createPlaylist(title, initialTrack)
        }
    }

    fun createCloudPlaylist(title: String, initialTrack: Track? = null) = accountAction {
        val playlist = app.tidal.createPlaylist(title.trim())
        ui.update { it.copy(playlists = it.playlists + playlist) }
        initialTrack?.let { app.tidal.addToPlaylist(playlist.id, it.id) }
        notify(app.getString(R.string.notify_tidal_playlist_created))
    }

    fun addToCloudPlaylist(playlist: Release, track: Track) = accountAction {
        app.tidal.addToPlaylist(playlist.id, track.id)
        notify(app.getString(R.string.notify_added_to, playlist.title))
    }

    fun renamePlaylist(release: Release, title: String) = viewModelScope.launch {
        if (!canEdit(release) || title.isBlank()) return@launch
        try {
            if (release.isDevicePlaylist) {
                withContext(Dispatchers.IO) { app.library.renamePlaylist(release.id, title) }
            } else {
                app.tidal.renamePlaylist(release.id, title.trim())
            }
            val renamed = release.copy(title = title.trim())
            ui.update {
                it.copy(
                    detail = renamed,
                    playlists = it.playlists.map { playlist ->
                        if (playlist.id == release.id) {
                            renamed
                        } else {
                            playlist
                        }
                    }
                )
            }
        } catch (error: Exception) {
            logged(error, Fault.PLAYLIST_SAVE_FAILED, "not renamed")
            notify(userMessage(error))
        }
    }

    fun removeFromPlaylist(release: Release, track: Track, index: Int) = viewModelScope.launch {
        if (!canEdit(release)) return@launch
        try {
            if (release.isDevicePlaylist) {
                withContext(Dispatchers.IO) { app.library.removeFromPlaylist(release.id, track.id) }
            } else {
                app.tidal.removeFromPlaylist(release.id, index, track.id)
            }
            open(release)
        } catch (error: Exception) {
            logged(error, Fault.PLAYLIST_SAVE_FAILED, "song not removed", DebugLog.song(track))
            notify(userMessage(error))
        }
    }

    fun moveInPlaylist(release: Release, position: Int, delta: Int) = viewModelScope.launch {
        val tracks = ui.value.detailTracks
        val target = position + delta
        if (!canEdit(release) || position !in tracks.indices || target !in tracks.indices) {
            return@launch
        }
        try {
            if (release.isDevicePlaylist) {
                withContext(Dispatchers.IO) {
                    app.library.moveInPlaylist(release.id, position, target)
                }
            } else {
                app.tidal.moveInPlaylist(release.id, position, target, tracks[position].id)
            }
            openDetail(release)
        } catch (error: Exception) {
            logged(error, Fault.PLAYLIST_SAVE_FAILED, "song not moved")
            notify(userMessage(error))
        }
    }

    fun deletePlaylist(release: Release) = viewModelScope.launch {
        if (!canEdit(release)) return@launch
        try {
            if (release.isDevicePlaylist) {
                withContext(Dispatchers.IO) { app.library.deletePlaylist(release.id) }
            } else {
                app.tidal.deletePlaylist(release.id)
            }
            ui.update {
                it.copy(
                    playlists = it.playlists.filterNot { playlist -> playlist.id == release.id }
                )
            }
            closeDetail()
        } catch (error: Exception) {
            logged(error, Fault.PLAYLIST_SAVE_FAILED, "not deleted")
            notify(userMessage(error))
        }
    }

    fun favoriteAlbum(release: Release) = accountAction {
        switches.flip("album:${release.id}", {
            ui.value.albums.any { it.id == release.id }
        }) { save ->
            app.tidal.setAlbumFavorite(release.id, save)
            ui.update { it.copy(albums = it.albums.withSaved(release, save, Release::id)) }
        }
    }

    fun favoritePlaylist(release: Release) = accountAction {
        switches.flip(
            "playlist:${release.id}",
            { ui.value.playlists.any { it.id == release.id } }
        ) { save ->
            app.tidal.setPlaylistFavorite(release.id, save)
            ui.update { it.copy(playlists = it.playlists.withSaved(release, save, Release::id)) }
        }
    }

    private fun accountAction(action: suspend () -> Unit) = viewModelScope.launch {
        if (!app.tidal.signedIn || ui.value.settings.offline) {
            notify(app.getString(R.string.notify_account_change))
            return@launch
        }
        try {
            action()
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            app.debugLog.fault(Fault.TIDAL_ACTION_FAILED, null, error)
            notify(userMessage(error))
        }
    }
    private fun userMessage(error: Exception): String = app.problemText(error)

    /**
     * Runs a change of the library off the main thread. When the database cannot be written, as
     * with a full storage or a damaged file, the failure goes to the debug log as [fault] and the
     * screen stays. [tell] says whether the listener gets a message too. Returns whether the
     * change was made.
     */
    private suspend fun libraryWrite(
        fault: Fault,
        detail: String,
        tell: Boolean = true,
        write: () -> Unit
    ): Boolean = try {
        withContext(Dispatchers.IO) { write() }
        true
    } catch (error: Exception) {
        logged(error, fault, detail)
        if (tell) notify(userMessage(error))
        false
    }

    /** Passes a cancellation on, and writes any other failure to the debug log as [fault]. */
    @io.github.yyan115.opentune.data.WritesLog
    private fun logged(
        error: Exception,
        fault: Fault,
        detail: String? = null,
        song: DebugLog.Song? = null
    ) {
        if (error is CancellationException) throw error
        app.debugLog.fault(fault, detail, error, song)
    }

    private companion object {
        const val MISSING_LYRICS_MS = 7 * 24 * 3600_000L
    }

    override fun onCleared() {
        app.tidal.onLibraryWritten = null
        if (networkCallbackRegistered) {
            runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
                .onFailure {
                    app.debugLog.add(
                        Category.NET,
                        "network watch not ended: ${DebugLog.describe(it)}"
                    )
                }
        }
        MediaController.releaseFuture(controllerFuture)
        super.onCleared()
    }

    // Nothing stands after this block: every property above it has its value when the player
    // starts to answer.
    init {
        connect()
    }
}
