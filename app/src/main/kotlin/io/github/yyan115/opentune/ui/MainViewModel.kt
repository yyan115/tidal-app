package io.github.yyan115.opentune.ui

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.database.sqlite.SQLiteException
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.AiContent
import io.github.yyan115.opentune.core.BackupFile
import io.github.yyan115.opentune.core.Credit
import io.github.yyan115.opentune.core.FavoriteSync
import io.github.yyan115.opentune.core.FreshSongs
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.LibraryFreshness
import io.github.yyan115.opentune.core.LibraryList
import io.github.yyan115.opentune.core.ListProbe
import io.github.yyan115.opentune.core.LocalPlaylist
import io.github.yyan115.opentune.core.Lyrics
import io.github.yyan115.opentune.core.LyricsCodec
import io.github.yyan115.opentune.core.PkceLogin
import io.github.yyan115.opentune.core.PresentSongs
import io.github.yyan115.opentune.core.Problem
import io.github.yyan115.opentune.core.QueueOrder
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.SavedTracks
import io.github.yyan115.opentune.core.SearchResult
import io.github.yyan115.opentune.core.SearchWords
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.core.Switches
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.TidalLink
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.isDevicePlaylist
import io.github.yyan115.opentune.core.startingAt
import io.github.yyan115.opentune.core.wellFormed
import io.github.yyan115.opentune.core.withSaved
import io.github.yyan115.opentune.countText
import io.github.yyan115.opentune.data.AccountData
import io.github.yyan115.opentune.data.AccountHolder
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.DebugLog.Category
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadRequests
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.data.MigrateDownloadsWorker
import io.github.yyan115.opentune.data.PickedAccess
import io.github.yyan115.opentune.data.RefreshPace
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.data.addAllToPlaylist
import io.github.yyan115.opentune.data.libraryGuard
import io.github.yyan115.opentune.playback.Lately
import io.github.yyan115.opentune.playback.PlaybackCommands
import io.github.yyan115.opentune.playback.PlaybackQuality
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.playback.PlayerSteps
import io.github.yyan115.opentune.playback.QueueTracks
import io.github.yyan115.opentune.playback.SavedQueueFiles
import io.github.yyan115.opentune.playback.asOfflineMode
import io.github.yyan115.opentune.playback.isManual
import io.github.yyan115.opentune.playback.isSimilar
import io.github.yyan115.opentune.playback.manualMarks
import io.github.yyan115.opentune.playback.newQueue
import io.github.yyan115.opentune.playback.orderOfPlay
import io.github.yyan115.opentune.playback.pausesAtThePress
import io.github.yyan115.opentune.playback.playableNow
import io.github.yyan115.opentune.playback.playedLately
import io.github.yyan115.opentune.playback.removeSongsArgs
import io.github.yyan115.opentune.playback.seekByBar
import io.github.yyan115.opentune.playback.skipBack
import io.github.yyan115.opentune.problemText
import io.github.yyan115.opentune.textRes
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Hears from TIDAL about a change that was made, and about one whose answer was lost. */
private fun TidalClient.hear(made: (LibraryList) -> Unit, lost: suspend () -> Unit) {
    onLibraryWritten = made
    onChangeUnconfirmed = lost
}

/** Shows in [ui] whether TIDAL has ended the session. */
private suspend fun StateFlow<Boolean>.showIn(ui: MutableStateFlow<AppState>): Nothing =
    collect { ended -> ui.update { it.copy(sessionExpired = ended) } }

/**
 * Tells [callback] about the network, and says whether it does. Local playback also works with
 * network access disabled.
 */
private fun ConnectivityManager.watch(
    callback: ConnectivityManager.NetworkCallback,
    log: DebugLog
): Boolean = try {
    registerDefaultNetworkCallback(callback)
    true
} catch (error: SecurityException) {
    log.add(Category.NET, "network not watched by the screens: ${DebugLog.describe(error)}")
    false
}

/** Calls [step] every half second, and waits while nobody looks at the screen. */
private suspend fun StateFlow<Boolean>.everyHalfSecond(step: () -> Unit): Nothing {
    while (true) {
        delay(500)
        val _ = first { it }
        step()
    }
}

/** Says why the search for [text] failed. The results of other words do not stay under it. */
private fun AppState.searchFailed(text: String, reason: String): AppState {
    val kept = search.takeIf { it.query == text } ?: SearchResult()
    return copy(search = kept, searching = false, searchError = reason)
}

data class PlaybackState(
    val queue: List<Track> = emptyList(),
    val index: Int = 0,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    /** Whether the button of play pauses at the next press. It also does while a song loads. */
    val pauses: Boolean = playing,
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
    val known: Boolean = false,
    /** Whether the current song was added after the list, by hand or by Autoplay. */
    val besideList: Boolean = false
) {
    val track: Track? get() = queue.getOrNull(index)

    /** The list that the current song comes from, or an empty text. */
    val listName: String get() = if (besideList) "" else source
}

/** Takes the position of [player] for the bar. */
private fun MutableStateFlow<Long>.follow(player: Player) {
    value = player.currentPosition.coerceAtLeast(0)
}

/** The length of [song] as the player has read it, or else as its record gives it. */
private fun lengthOf(player: Player, song: Track?): Long =
    player.duration.takeIf { it > 0 } ?: song?.durationMs ?: 0

enum class LyricsStatus {
    Idle,
    Loading,
    Ready,
    None,
    Offline,
    SignedOut,
    Error;

    companion object {
        /** Why lyrics that are not stored cannot be asked for. */
        fun unavailable(signedIn: Boolean) = if (signedIn) Offline else SignedOut
    }
}
data class CreditsUi(
    val title: String,
    val loading: Boolean = true,
    val credits: List<Credit> = emptyList(),
    val error: String? = null,
    /** What was asked for, so that a load that failed can be asked again. */
    val kind: String = "",
    val id: String = ""
)

data class AppState(
    val signedIn: Boolean = false,
    /** TIDAL has ended the session, and nothing loads until the listener signs in again. */
    val sessionExpired: Boolean = false,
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
    /** What the app has of the library, and why the rest of it is not there. */
    val library: LibraryState = LibraryState(),
    /** Why the last sign-in failed. */
    val error: String? = null,
    val message: String? = null,
    /** Whether [message] waits until the listener can see the place where messages show. */
    val messageWaits: Boolean = false,
    val signingIn: Boolean = false,
    /** The pages over the main screens. The one that opened last is shown. */
    val opened: OpenPages = OpenPages(),
    /** What the last link names, while it waits for the listener to finish over the pages. */
    val waitingLink: LinkArrival? = null,
    /** A link has opened its page, and the root has not closed what lies over it yet. */
    val linkArrived: Boolean = false,
    val downloads: DownloadQueueState = DownloadQueueState(),
    val playback: PlaybackState = PlaybackState(),
    /** Whether the song that plays waits for its download or is downloaded now. */
    val playingTrackQueued: Boolean = false,
    val lyrics: Lyrics? = null,
    val lyricsStatus: LyricsStatus = LyricsStatus.Idle,
    val lyricsTrackId: String = "",
    val artists: List<Release> = emptyList(),
    val credits: CreditsUi? = null,
    val recentSearches: List<String> = emptyList(),
    val video: Release? = null,
    /** The end of a timed sleep timer on the clock of the time since the start, or 0. */
    val sleepEndsAt: Long = 0,
    val sleepAtTrackEnd: Boolean = false,
    /** Playlist folder listings by folder id. The top level is stored as "root". */
    val folders: Map<String, List<Release>> = emptyMap(),
    /** What a dialog asks the listener and waits for, wherever in the app they are. */
    val questions: OpenQuestions = OpenQuestions()
) {
    /** The album or the playlist that opened last, with its songs. */
    val detail: Release? get() = opened.release?.release
    val detailTracks: List<Track> get() = opened.release?.tracks.orEmpty()
}

data class OpenQuestions(
    /**
     * A release that is newer than the installed version, shown in a dialog until it is dismissed.
     */
    val update: io.github.yyan115.opentune.core.ReleaseNotice? = null,
    /** The questions about downloads of long lists, the oldest first. */
    val downloads: List<AskedDownload> = emptyList()
)

private fun AppState.offering(update: io.github.yyan115.opentune.core.ReleaseNotice?) =
    copy(questions = questions.copy(update = update))

/** The copy that the last load left of the list [name] of the account, or null without one. */
@UnstableApi
private suspend fun <T> OpenTuneApp.copyOf(account: String, name: String, read: (String) -> T): T? =
    withContext(Dispatchers.IO) {
        debugLog.readOrNull(Fault.CACHE_UNREADABLE, name.substringBefore(':')) {
            library.cache(account, name)?.let(read)
        }
    }

/**
 * The stored lyrics of the song with [id], or null without them. A library that cannot be read is
 * no reason to leave the lyrics loading for ever.
 */
@UnstableApi
private suspend fun OpenTuneApp.storedLyrics(id: String): String? = withContext(Dispatchers.IO) {
    debugLog.readOrNull(Fault.LIBRARY_UNREADABLE, "lyrics") {
        library.cache("shared", "lyrics:$id")
    }
}

/**
 * What a screen shows of the library, or [otherwise] when the library cannot be read, which
 * [failed] tells the listener.
 */
@UnstableApi
private suspend fun <T> OpenTuneApp.screenRead(
    what: String,
    otherwise: T,
    failed: () -> Unit,
    read: () -> T
): T = withContext(Dispatchers.IO) {
    debugLog.readOrNull(Fault.LIBRARY_UNREADABLE, what, read) ?: otherwise.also { failed() }
}

/** The album of [track], as far as the track names it. */
private fun albumOf(track: Track) = Release(
    track.albumId,
    track.album,
    track.artist,
    track.artwork,
    type = ReleaseType.ALBUM,
    artistId = track.artistId
)

/** Stores the recent searches. A pasted search can end in the first half of an emoji. */
private fun android.content.SharedPreferences.putRecentSearches(next: List<String>) =
    edit().putString("recent", org.json.JSONArray(next).toString().wellFormed()).apply()

/** Marks the coroutine that sends a change which waits on the device until TIDAL took it. */
private object SentAgain : CoroutineContext.Element, CoroutineContext.Key<SentAgain> {
    override val key get() = this
}

/** What the listener is told after picking single files, or null when there is nothing to tell. */
private fun importNotice(context: Context, imported: Int, alreadyThere: Int, noRoom: Int): String? {
    val said = listOfNotNull(
        context.countText(R.plurals.notify_files_added, imported, imported)
            .takeIf { imported > 0 },
        context.getString(R.string.notify_files_no_room).takeIf { noRoom > 0 }
    )
    return when {
        said.isNotEmpty() -> said.joinToString(". ")
        alreadyThere > 0 -> context.getString(R.string.notify_already_local)
        else -> null
    }
}

@OptIn(FlowPreview::class)
@UnstableApi
class MainViewModel(application: Application) : AndroidViewModel(application) {
    val app = application as OpenTuneApp

    /** Tells the listener that what they asked of the library did not happen. */
    private val unreadable = { notify(app.getString(R.string.error_generic)) }

    /** The scope of the model, in which a library that fails ends the work and not the app. */
    private val scope = viewModelScope + libraryGuard({ app.debugLog }, unreadable)
    private val ui = MutableStateFlow(
        AppState(
            signedIn = app.tidal.signedIn,
            settings = app.settings.state.value,
            recentSearches = application.getSharedPreferences(
                AccountData.SEARCHES,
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
    private val savedQueue = SavedQueueFiles(application)
    private val picked get() = PickedAccess(app, app.debugLog)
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
                .setConnectionHints(PlaybackCommands.ofTheScreen())
                .setListener(object : MediaController.Listener {
                    // A control outside the app chose what plays.
                    override fun onCustomCommand(
                        controller: MediaController,
                        command: SessionCommand,
                        args: android.os.Bundle
                    ): ListenableFuture<SessionResult> {
                        if (command == PlaybackCommands.ChosenOutside) listOnItsWay.forget()
                        val done = SessionResult(SessionResult.RESULT_SUCCESS)
                        return Futures.immediateFuture(done)
                    }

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
    private val work = AccountWork(scope)
    internal val listOnItsWay = ListOnItsWay(work)
    internal val listDownloads = ListDownloads(work, ui, ::notify)
    private val pages = PageOpener(app, work, ui)
    private val copies = LibraryCopies(app, work)
    private val credits = CreditsLoader(app, work, ui)
    private val searchNames = scope.keepSearchNamesReady(ui)

    /** The page of the last link that was tapped. */
    internal val linkPage = LinkPage(ui) {
        closeAll()
        open(it)
    }

    private var loginJob: Job? = null
    private var lyricsJob: Job? = null
    private val searchPreferences = application.getSharedPreferences(
        AccountData.SEARCHES,
        Application.MODE_PRIVATE
    )
    private val missingLyrics = mutableSetOf<String>()
    private var cloudFavorites = emptyList<Track>()
    private val favoriteSyncLock = Mutex()

    // A change that the listener made. It ends the wait of the lists after a long reading.
    private val tapped = Channel<Unit>(Channel.CONFLATED)

    // The taps on Follow, on the hearts and on the saves of albums and playlists. A tap is carried
    // out only after the tap before it on the same item.
    private var switches = Switches()

    // What the listener does with the player, in the order of doing it.
    private val steps = PlayerSteps(scope)

    private val queueTracks = QueueTracks(app.debugLog)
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

    /** Whether the app is on the screen. Nothing is read for lists that nobody sees. */
    private val shown = MutableStateFlow(true)

    // The model that closes takes these away only while they are its own. A model that opened
    // before the old one was closed keeps its own.
    private val libraryWritten: (LibraryList) -> Unit = ::rememberOwnChange
    private val changeUnconfirmed: suspend () -> Unit = ::lookAgain

    @VisibleForTesting
    internal val networkCallback = object : ConnectivityManager.NetworkCallback() {
        /**
         * Makes up what a lost connection left. The changes of the saved songs that wait are sent,
         * the pages and the search that failed load again, and the library loads when it changed
         * elsewhere or could not be loaded.
         */
        override fun onAvailable(network: Network) {
            scope.launch {
                if (!collectionReady) return@launch
                pages.retryFailed()
                if (ui.value.searchError != null) retrySearch()
                syncFailedAt = null
                val account = app.tidal.accountId
                val waiting =
                    withContext(Dispatchers.IO) { app.library.pendingFavorites(account) }
                if (waiting.isNotEmpty()) {
                    sync()
                } else if (shown.value) {
                    checkLibrary()
                }
            }
        }
    }

    /**
     * Starts to listen to the player and to the service. It is the last step of the construction,
     * see the end of the class: the player answers on the main thread, and every answer must find
     * the model complete, also a model that a test makes on a thread of its own.
     */
    private fun connect() {
        app.tidal.hear(libraryWritten, changeUnconfirmed)
        app.account.add(accountHolder)
        controllerFuture.addListener({
            try {
                val player = controllerFuture.get()
                controller = player.also(listOnItsWay::follow)
                player.addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        // The queue is read again only when it changed. A change of position or of
                        // the play state leaves it as it is.
                        updatePlayback(
                            rebuildQueue = events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                                ui.value.playback.queue.size != player.mediaItemCount
                        )
                    }
                    override fun onPlayerError(error: PlaybackException) {
                        // The service tries the song again in a moment.
                        if (app.triesSongAgain) return
                        val isFile = ui.value.playback.track?.isFile == true
                        val stopped = app.stoppedPlayback(error, isFile)
                        ui.update {
                            it.copy(
                                playback = it.playback.copy(
                                    noConnection = stopped.noConnection,
                                    error = stopped.message
                                )
                            )
                        }
                    }
                })
                restoreQueue(player)
                updateSleepTimer(player.sessionExtras)
            } catch (error: Exception) {
                app.debugLog.fault(Fault.PLAYER_UNREACHABLE, null, error)
                notify(app.getString(R.string.notify_service_failed))
            }
        }, ContextCompat.getMainExecutor(app))
        scope.launch {
            shown.everyHalfSecond {
                controller?.let { player ->
                    clock.follow(player)
                    ui.update {
                        it.copy(
                            playback = it.playback.copy(
                                quality = qualityOf(it.playback.track, it.local),
                                duration = lengthOf(player, it.playback.track)
                            )
                        )
                    }
                }
            }
        }
        // A scan stores a file after a file, and a queue of downloads a song after a song. The
        // lists do not refresh after each one.
        scope.launch { RefreshPace.follow(app.library.changes, tapped, shown) { refreshLocal() } }
        scope.launch {
            app.folders.scans.collect { scans -> ui.update { it.copy(scans = scans) } }
        }
        scope.launch {
            val _ = libraryWrite(Fault.LIBRARY_WRITE_FAILED, "folders not checked", tell = false) {
                app.folders.rescanStale()
            }
        }
        // A download whose file the listener removed is a stream again. Downloads that an earlier
        // version kept as segments move into the download folder.
        scope.launch {
            val _ = libraryWrite(
                Fault.LIBRARY_WRITE_FAILED,
                "downloads without a file not removed",
                tell = false
            ) {
                val files = app.library.localTracks().filter {
                    it.isDownload && it.localUri?.startsWith("opentune-offline:") == false
                }
                app.downloadFiles.gone.among(files).forEach { app.library.removeLocal(it.id) }
                if (app.library.localTracks().any {
                        it.localUri?.startsWith("opentune-offline:") == true
                    }
                ) {
                    MigrateDownloadsWorker.queue(app)
                }
            }
        }
        scope.launch { app.tidal.sessionExpired.showIn(ui) }
        scope.launch {
            app.settings.state.collect { settings ->
                val wasOffline = ui.value.settings.offline
                ui.update { it.copy(settings = settings) }
                if (!wasOffline && settings.offline) app.http.dispatcher.cancelAll()
                if (wasOffline != settings.offline) pages.reloadAll()
                if (wasOffline && !settings.offline && collectionReady) sync()
                // The check waits for the first screen to be answered, so a dialog never covers it.
                if (!updateChecked && settings.checkUpdates && !settings.offline &&
                    (settings.welcomeDone || ui.value.signedIn)
                ) {
                    updateChecked = true
                    scope.launch {
                        app.updates.newer(
                            io.github.yyan115.opentune.BuildConfig.VERSION_NAME
                        )?.let { found -> ui.update { it.offering(found) } }
                    }
                }
            }
        }
        scope.launch {
            // The queue can change faster than it is read. Only the newest change is read then, and
            // always the same few rows.
            combine(
                app.downloads.list.changes,
                ui.map { it.playback.track?.id }.distinctUntilChanged()
            ) { revision, playing ->
                revision to playing
            }.conflate().collect { (revision, playing) ->
                val (queue, queued) = withContext(Dispatchers.IO) {
                    DownloadQueueState.read(app, revision, playing)
                } ?: return@collect
                ui.update {
                    it.copy(
                        downloads = queue.copy(transfer = app.downloads.transfer.value),
                        playingTrackQueued = queued
                    )
                }
            }
        }
        scope.launch {
            app.downloads.transfer.collect { transfer ->
                ui.update { it.copy(downloads = it.downloads.copy(transfer = transfer)) }
            }
        }
        scope.launch {
            combine(
                query.debounce(350).distinctUntilChanged(),
                app.settings.state.map { it.offline }.distinctUntilChanged(),
                ui.map { it.signedIn }.distinctUntilChanged(),
                searchRetry
            ) { text, offline, signedIn, _ -> Triple(text, offline, signedIn) }
                .collectLatest { (text, offline, signedIn) ->
                    // The field can hold a newer text, which comes when it has waited as well. The
                    // one from before must not get back into the field, and is not searched again.
                    if (text != query.value) return@collectLatest
                    ui.update { it.copy(searchError = null) }
                    if (text.isBlank() || !signedIn || offline) {
                        ui.update { it.copy(search = SearchResult(), searching = false) }
                    } else {
                        ui.update { it.copy(searching = true) }
                        try {
                            val result = app.tidal.search(text)
                            ui.update { it.copy(search = result, searching = false) }
                        } catch (error: Exception) {
                            logged(error, Fault.SEARCH_FAILED)
                            ui.update { it.searchFailed(text, userMessage(error)) }
                        }
                    }
                }
        }
        networkCallbackRegistered = connectivity.watch(networkCallback, app.debugLog)
        scope.launch {
            hydrateCollection()
            collectionReady = true
            sync()
        }
    }

    private suspend fun hydrateCollection() {
        // A sign-out that the end of the app cut off is finished first.
        app.account.settled()
        val account = app.tidal.accountId
        if (account.isNotBlank()) {
            app.account.opened(account)
            val top = TidalClient.ROOT_FOLDER
            val tracks = app.copyOf(account, "favorites", JsonCodec::decodeTracks)
            val copies = mapOf(
                LibraryList.Albums to app.copyOf(account, "albums", JsonCodec::decodeReleases),
                LibraryList.Artists to app.copyOf(account, "artists", JsonCodec::decodeReleases),
                LibraryList.Playlists to app.copyOf(account, "playlists", JsonCodec::decodeReleases)
            )
            val folders = app.copyOf(account, "folder:$top", JsonCodec::decodeReleases)
            if (account == app.tidal.accountId) {
                cloudFavorites = tracks.orEmpty()
                ui.update { it.withCopies(tracks != null, copies, folders).copy(signedIn = true) }
            }
        }
        refreshLocal()
        ui.update { it.copy(library = it.library.copy(read = true)) }
    }

    private suspend fun refreshLocal() {
        // A library that cannot be read leaves the lists as they are, and the app stays open.
        val read = app.debugLog.readOrNull(Fault.LIBRARY_UNREADABLE, "lists") { readLocal() }
        // An open playlist of the phone shows what the library holds now, also below Settings.
        if (read != null) withContext(Dispatchers.Main.immediate) { pages.reloadDevicePlaylists() }
        // A library that was damaged tells its watchers, so the lists are read again then.
        if (withContext(Dispatchers.IO) { app.library.damaged }) {
            notify(app.getString(R.string.notify_library_damaged), waits = true)
            withContext(Dispatchers.IO) { app.library.damageTold() }
        }
    }

    private suspend fun readLocal() {
        // While an account goes, the library still holds some of it, so a reading waits for the
        // end. One that began earlier is done again.
        app.account.settled()
        val gone = app.account.gone
        val local = withContext(Dispatchers.IO) { app.library.localTracks() }
        val favorites = withContext(Dispatchers.IO) { app.library.favorites() }
        val recent = withContext(Dispatchers.IO) { app.library.recent() }
        val playlists = withContext(Dispatchers.IO) { app.library.playlists() }
        val folders = withContext(Dispatchers.IO) { app.library.folders() }
        val folderFiles = withContext(Dispatchers.IO) { app.library.folderFileIds() }
        val pending =
            withContext(Dispatchers.IO) { app.library.pendingFavorites(app.tidal.accountId) }
        if (gone != app.account.gone) return refreshLocal()
        val localById = local.associateBy(Track::id)
        ui.update {
            it.copy(
                local = local,
                // A saved song that is on the device keeps the day of its heart, by whose month
                // the list of saved songs names its parts.
                favorites = SavedTracks.merge(favorites, cloudFavorites, pending).map { track ->
                    localById[track.id]?.copy(addedAt = track.addedAt) ?: track
                },
                recent = recent,
                localPlaylists = playlists,
                deviceFolders = folders,
                folderFiles = folderFiles,
                // An open playlist shows a song as missing until its file is added.
                opened = it.opened.found(localById)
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
        ui.update { it.copy(message = null, messageWaits = false) }
    }

    /** Shows [message]. One that [waits] is not lost while something covers the messages. */
    fun notify(message: String, waits: Boolean = false) {
        ui.update { it.copy(message = message, messageWaits = waits) }
    }

    fun beginBrowserLogin(): PkceLogin {
        loginJob?.cancel()
        // Offline mode can be left on without an account, after the session was lost, and then
        // nothing shows its switch. A sign-in needs the network.
        app.settings.update { it.copy(offline = false) }
        val login = app.tidal.beginPkce()
        app.sessions.savePkce(login)
        ui.update { it.copy(signingIn = false, error = null) }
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
        loginJob = scope.launch {
            ui.update { it.copy(signingIn = true, error = null) }
            try {
                app.account.settled()
                app.tidal.completePkce(pending, callback)
                app.sessions.clearPkce()
                app.debugLog.add(Category.APP, DebugLog.SIGNED_IN)
                ui.update { it.copy(signedIn = true, signingIn = false, error = null) }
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
        ui.update { it.offering(null) }
    }

    fun cancelLogin() {
        loginJob?.cancel()
        app.sessions.clearPkce()
        ui.update { it.copy(signingIn = false, error = null) }
    }
    fun signOut() {
        app.debugLog.add(Category.APP, DebugLog.SIGNED_OUT)
        app.debugLog.add(
            Category.DL,
            "${ui.value.downloads.waiting} downloads cancelled by sign-out"
        )
        val ofAccount = cloudFavorites.mapTo(HashSet(), Track::id)
        val saved = ui.value.local.filter { it.id in ofAccount }
        cancelLogin()
        scope.launch {
            app.account.signOut(saved).join()
            refreshLocal()
        }
    }

    // What the service showed of each list when the library was loaded last. A probe that differs
    // from it means that the library changed elsewhere.
    private var libraryProbes: Map<LibraryList, ListProbe>? = null
    private var foregroundJob: Job? = null

    // Whether a change was sent whose answer was lost, until a load of the library begins after it.
    // It is there again when that load fails.
    private var unconfirmed = false

    // When the last load of the library failed. The app looks for changes again only after a wait,
    // so that a service that answers with an error is not asked every minute.
    private var syncFailedAt: Long? = null

    /** Forgets what this model holds of the account. The state of the screens is made anew. */
    private val accountHolder = AccountHolder {
        cloudFavorites = emptyList()
        libraryProbes = null
        unconfirmed = false
        syncFailedAt = null
        switches = Switches()
        playlistLocks.clear()
        query.value = ""
        pages.closeAll()
        ui.update { it.signedOut() }
        work.end()
    }

    /**
     * A change that the app made itself is not a change elsewhere. The probe of that list is taken
     * again, so that the change does not start a load of the whole library.
     */
    private fun rememberOwnChange(list: LibraryList) {
        if (libraryProbes == null) return
        work.launch {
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
     * TIDAL may hold a change whose answer was lost, and the listener sees a failure. The library
     * loads again as soon as TIDAL answers, and a playlist that is open with it, so that the screen
     * shows what is there before the listener makes the change a second time. A change that is
     * [SentAgain] by itself starts no load, which would only send it again at once.
     */
    private suspend fun lookAgain() {
        if (currentCoroutineContext()[SentAgain] != null) return
        work.launch {
            unconfirmed = true
            libraryProbes = null
            // The wait after a load that failed is for the looks of each minute.
            syncFailedAt = null
            checkLibrary()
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
        work.launch {
            val now = try {
                app.tidal.probeLibrary()
            } catch (error: Exception) {
                logged(error, Fault.LIBRARY_SYNC_FAILED, "change check")
                return@launch
            }
            // A load that failed is made up for once TIDAL answers again, also without a change.
            val failed = ui.value.library.error != null
            if (failed || LibraryFreshness.changed(libraryProbes, now).isNotEmpty()) sync()
        }
    }

    /**
     * While the app is on the screen it looks for changes of the library once a minute, and it
     * looks at once when the app comes back.
     */
    fun foreground(active: Boolean) {
        shown.value = active
        foregroundJob?.cancel()
        if (!active) return
        foregroundJob = scope.launch {
            while (isActive) {
                checkLibrary()
                delay(LibraryFreshness.PROBE_INTERVAL_MS)
            }
        }
    }

    fun sync() {
        if (!app.tidal.signedIn || ui.value.settings.offline || ui.value.syncing) return
        work.launch {
            // Taken at the start. A change whose answer is lost during this load may be missing in
            // it, so it gets a load of its own.
            val lost = unconfirmed
            unconfirmed = false
            ui.update { it.whileLibraryLoads() }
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
                    cloudFavorites =
                        app.savedSongs(account, cloudFavorites, app.tidal::allFavorites)
                }
                refreshLocal()
                ui.update { it.knows(LibraryList.Favorites) }
                copies.load(LibraryList.Albums, "albums", {
                    releaseList({ ui.value.albums }, app.tidal::allFavoriteAlbums)
                }, { list ->
                    ui.update { it.copy(albums = list).knows(LibraryList.Albums) }
                }) { ui.value.albums }
                copies.load(LibraryList.Playlists, "playlists", {
                    releaseList({ ui.value.playlists }, app.tidal::allPlaylists)
                }, { list ->
                    ui.update { it.copy(playlists = list).knows(LibraryList.Playlists) }
                }) { ui.value.playlists }
                refreshFolders()
                copies.load(LibraryList.Artists, "artists", {
                    releaseList({ ui.value.artists }, app.tidal::followedArtists)
                }, { list ->
                    ui.update { it.copy(artists = list).knows(LibraryList.Artists) }
                }) { ui.value.artists }
                before?.let { libraryProbes = it }
                syncFailedAt = null
                ui.value.opened.releases.filter { lost && canEdit(it) }.forEach { open ->
                    pages.reload(ui.value.playlists.firstOrNull { it.id == open.id } ?: open)
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                syncFailedAt = SystemClock.elapsedRealtime()
                app.debugLog.fault(Fault.LIBRARY_LOAD_FAILED, null, error)
                ui.update { it.copy(library = it.library.copy(error = userMessage(error))) }
            } finally {
                ui.update { it.copy(syncing = false) }
            }
            if (unconfirmed) lookAgain() else unconfirmed = lost && syncFailedAt != null
        }
    }

    // Opens what a link of TIDAL names. A song opens its album and plays.

    /**
     * Opens the item of a link. A link that is still loading gives way to the next one, so that a
     * slow answer cannot open over a later link.
     */
    fun openLink(link: TidalLink, windows: Windows) {
        app.debugLog.add(Category.APP, "link opened: ${link.type.name.lowercase()}")
        linkJob?.cancel()
        linkPage.tapped(windows)
        linkJob = work.launch { load(link) }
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
            notify(app.getString(R.string.link_connect), waits = true)
            return
        }
        if (ui.value.settings.offline) {
            notify(app.getString(R.string.link_failed), waits = true)
            return
        }
        try {
            when (link.type) {
                TidalLink.Type.TRACK -> {
                    // After a newer choice of what to play, only the page of the song opens.
                    val newest = listOnItsWay.chosen()
                    val track = app.tidal.track(link.id)
                    val album = albumOf(track)
                    val songs = if (album.id.isBlank()) emptyList() else app.tidal.allTracks(album)
                    awaitPlayer()
                    linkPage.arrive(album.takeIf { it.id.isNotBlank() })
                    val index = songs.indexOfFirst { it.id == track.id }
                    if (newest() && index >= 0) {
                        play(songs, index, album.title)
                    } else if (newest()) {
                        play(listOf(track), 0, track.title)
                    }
                }

                TidalLink.Type.ALBUM -> linkPage.arrive(
                    app.tidal.release(ReleaseType.ALBUM, link.id)
                )

                TidalLink.Type.ARTIST -> linkPage.arrive(
                    app.tidal.release(ReleaseType.ARTIST, link.id)
                )

                TidalLink.Type.PLAYLIST -> linkPage.arrive(
                    app.tidal.release(ReleaseType.PLAYLIST, link.id)
                )

                TidalLink.Type.VIDEO -> linkPage.arrive(
                    app.tidal.release(ReleaseType.VIDEO, link.id)
                )

                TidalLink.Type.MIX -> linkPage.arrive(
                    Release(link.id, "", "", type = ReleaseType.MIX)
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            app.debugLog.fault(Fault.LINK_FAILED, null, error)
            notify(app.getString(R.string.link_failed), waits = true)
        }
    }

    /** Opens an album, artist, mix or playlist, or starts a music video. */
    fun open(release: Release) {
        when (release.type) {
            ReleaseType.ARTIST -> openPage(PageRoute.artist(release.id, release.title))

            ReleaseType.MIX -> openPage(PageRoute.mix(release.id, release.title))

            ReleaseType.VIDEO -> {
                // The video is what the listener watches now, and a list on its way stays silent.
                listOnItsWay.forget()
                ui.update { it.copy(video = release) }
            }

            ReleaseType.ALBUM -> if (app.tidal.signedIn && !ui.value.settings.offline) {
                openPage(PageRoute.album(release.id, release.title))
            } else {
                pages.open(release)
            }

            ReleaseType.PLAYLIST -> pages.open(release)

            ReleaseType.FOLDER -> Unit
        }
    }
    fun openPage(route: PageRoute) = pages.open(route)
    fun closeVideo() {
        ui.update { it.copy(video = null) }
    }

    /** Closes the page that is shown, and the one below it shows again. */
    fun closeDetail() = pages.back()
    fun closeAll() = pages.closeAll()

    /**
     * Plays [tracks] from [index]. While shuffle is on, the tracks after the first one play in
     * random order. [shuffle] turns shuffle on or off first. Without it, shuffle stays as it is.
     */
    fun play(list: List<Track>, index: Int = 0, source: String = "", shuffle: Boolean? = null) =
        startQueue(list, index, source, shuffle)

    /** Plays [list] from the song at [index], or from any song for a shuffle when it is null. */
    private fun startQueue(list: List<Track>, index: Int?, source: String, shuffle: Boolean?) {
        if (list.isEmpty()) return
        listOnItsWay.forget()
        // While AI content is not allowed, a marked track is left out of the queue, and one that
        // was chosen gives its place to the next track that may play.
        val start = AiContent.startIndex(list, index ?: 0, aiAllowed) ?: run {
            aiContentIsOff()
            return
        }
        val tracks = AiContent.playable(list, aiAllowed)
        // Reads up to the first song that has its file, which is the chosen one in most lists.
        if ((start until tracks.size).none { !tracks[it].isMissingFile }) {
            fileIsMissing()
            return
        }
        savedQueue.source = source
        ui.update { it.copy(playback = it.playback.copy(source = source)) }
        val player = controller
            ?: run {
                app.debugLog.add(Category.QUEUE, "play request dropped: player not connected")
                notify(app.getString(R.string.notify_service_starting))
                return
            }
        ui.update { it.copy(playback = it.playback.copy(error = null, noConnection = false)) }
        steps.newList {
            // A song whose file is not there is left out. A long list is read beside the main
            // thread.
            // While shuffle is on, the list is mixed here and not by the service. The screen then
            // counts from the queue that the player gets, also for a step right after this one.
            val shuffled = shuffle ?: player.shuffleModeEnabled
            val minutes = app.settings.state.value.avoidRepeatMinutes
            // Read once, for the first song of a shuffle and for the order of the ones after it.
            val lately = playedLately(if (shuffled) minutes else 0, app.library::playedSince)
            val there = withContext(Dispatchers.Default) {
                PresentSongs.of(
                    tracks,
                    if (index == null) {
                        PresentSongs.anyStart(tracks, recent = lately.ids)
                    } else {
                        start
                    }
                )
            } ?: return@newList
            app.debugLog.add(
                Category.QUEUE,
                "new queue: ${tracks.size} songs" + (
                    if (tracks.size < list.size) {
                        ", ${list.size - tracks.size} AI songs left out"
                    } else {
                        ""
                    }
                    ) + ", starting with this song",
                DebugLog.song(there.songs[there.start])
            )
            val order = if (shuffled) orderOfPlay(there, lately, app.debugLog) else null
            val queue = newQueue(there.songs, order)
            queueTracks.know(queue)
            if (shuffle != null && player.shuffleModeEnabled != shuffle) {
                player.shuffleModeEnabled = shuffle
            }
            player.setMediaItems(queue.items, if (order == null) there.start else 0, 0)
            player.prepare()
            player.play()
        }
    }

    /** Plays the song [chosen] that the listener tapped in [list], and the list after it. */
    fun play(list: List<Track>, chosen: Track, source: String = "") {
        val (queue, start) = list.startingAt(chosen)
        play(queue, start, source)
    }

    /** Carries out [step] on the player, after a queue that is still being built. */
    private fun withPlayer(step: (MediaController) -> Unit) {
        val player = controller ?: return
        steps.now { step(player) }
    }
    fun togglePlay() {
        listOnItsWay.forget()
        withPlayer { player ->
            if (player.pausesAtThePress) {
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
        withPlayer { it.seekByBar(position.coerceAtLeast(0)) }
    }
    fun next() {
        withPlayer { it.seekToNextMediaItem() }
    }

    /** The button starts the current song again first. A swipe goes to the song before at once. */
    fun previous(restarts: Boolean = true) {
        withPlayer { if (restarts) it.skipBack() else it.seekToPreviousMediaItem() }
    }
    fun toggleShuffle() {
        steps.switchShuffle(controller ?: return)
    }
    fun toggleRepeat() {
        withPlayer { it.repeatMode = (it.repeatMode + 1) % 3 }
    }
    fun queue(track: Track, next: Boolean = false) {
        if (track.isMissingFile) {
            fileIsMissing()
            return
        }
        if (AiContent.blocked(track, aiAllowed)) {
            aiContentIsOff()
            return
        }
        steps.onQueue(controller ?: return) { player ->
            if (player.mediaItemCount == 0) {
                // The song is its own queue, set within this step. A new list would wait behind
                // the steps that wait already, and they would find the player still empty.
                app.debugLog.add(
                    Category.QUEUE,
                    "new queue of one added song",
                    DebugLog.song(track)
                )
                savedQueue.source = ""
                ui.update {
                    val playback = it.playback
                    it.copy(
                        playback = playback.copy(source = "", error = null, noConnection = false)
                    )
                }
                player.setMediaItem(app.sources.unresolved(track))
                player.prepare()
                player.play()
                return@onQueue
            }
            // A track added by hand plays ahead of the rest of the queue, so "Add to queue" goes
            // after the tracks that were added before it.
            app.debugLog.add(
                Category.QUEUE,
                if (next) "queued to play next" else "added to queue",
                DebugLog.song(track)
            )
            player.addMediaItem(
                QueueOrder.insertIndex(player.manualMarks(), player.currentMediaItemIndex, next),
                app.sources.unresolved(track, manual = true)
            )
            notify(
                app.getString(if (next) R.string.notify_plays_next else R.string.notify_added_queue)
            )
        }
    }

    fun removeQueue(index: Int) {
        ui.value.playback.queue.getOrNull(index)?.let {
            app.debugLog.add(Category.QUEUE, "removed from queue", DebugLog.song(it))
        }
        steps.onSong(controller ?: return, index) { removeMediaItem(it) }
    }
    fun moveQueue(from: Int, to: Int) {
        steps.onSong(controller ?: return, from) { at ->
            if (to in 0 until mediaItemCount) {
                moveMediaItem(at, to)
            }
        }
    }
    fun jumpTo(index: Int) {
        listOnItsWay.forget()
        steps.onSong(controller ?: return, index) {
            seekToDefaultPosition(it)
            play()
        }
    }
    fun clearQueue() {
        listOnItsWay.forget()
        app.debugLog.add(Category.QUEUE, "queue cleared")
        withPlayer { it.clearMediaItems() }
    }

    /** Stops playback and empties the queue, which hides the mini player. */
    fun stopPlayback() {
        listOnItsWay.forget()
        app.debugLog.add(Category.QUEUE, "playback stopped: queue cleared")
        withPlayer {
            it.stop()
            it.clearMediaItems()
        }
    }

    @IgnorableReturnValue fun favorite(track: Track) = work.launch {
        val account = app.tidal.accountId
        val saved = switches.flip(
            "track:${track.id}",
            { ui.value.favorites.any { it.id == track.id } }
        ) { save ->
            try {
                withContext(Dispatchers.IO) {
                    // A mark without its change would never reach TIDAL, and the next load of the
                    // saved songs would take it away.
                    app.library.atomically {
                        app.library.setFavorite(track, save)
                        // Without an account the change waits for the listener who signed in last,
                        // and it is sent to no other account.
                        if (!track.isFile) {
                            val listener = account.ifBlank { app.library.listener().orEmpty() }
                            app.library.queueFavorite(listener, track.id, save)
                        }
                    }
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
                // A removal saves nothing, so only the reason is shown for it.
                val reason = userMessage(error)
                notify(
                    if (saved) app.getString(R.string.notify_saved_local_failed, reason) else reason
                )
            }
        }
    }

    private suspend fun drainFavorites(account: String) {
        while (account.isNotBlank() && account == app.tidal.accountId &&
            !ui.value.settings.offline
        ) {
            val (changes, made) = withContext(Dispatchers.IO) { app.library.waitingHearts(account) }
            if (changes.isEmpty()) return
            var refused = 0
            FavoriteSync.upload(
                changes,
                active = { account == app.tidal.accountId && !ui.value.settings.offline },
                send = { id, favorite ->
                    withContext(SentAgain) { app.tidal.setFavorite(id, favorite) }
                },
                sent = { id, favorite ->
                    val track = withContext(Dispatchers.IO) {
                        app.library.favoriteSynced(account, id, favorite, made.getValue(id))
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
                        app.library.favoriteRefused(account, id, favorite, made.getValue(id))
                    }
                    refused++
                }
            )
            if (account != app.tidal.accountId || ui.value.settings.offline) return
            if (refused > 0) {
                notify(
                    app.countText(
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
    @IgnorableReturnValue fun setDownloadFolder(tree: Uri, announce: Boolean = true) = scope.launch(
        Dispatchers.IO
    ) {
        try {
            picked.takeFolder(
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

    @IgnorableReturnValue fun addDeviceFolder(tree: Uri) = scope.launch(Dispatchers.IO) {
        try {
            val _ = app.folders.add(tree)
        } catch (error: Exception) {
            logged(error, Fault.FOLDER_SCAN_FAILED, "folder not added")
            notify(app.getString(R.string.notify_folder_failed))
        }
    }

    @IgnorableReturnValue fun removeDeviceFolder(id: String) = scope.launch {
        var songs = emptyList<String>()
        val _ = libraryWrite(Fault.LIBRARY_WRITE_FAILED, "folder not removed") {
            songs = app.folders.remove(id)
        }
        // The songs cannot be opened any more, and the music would stop at them.
        if (songs.isNotEmpty()) {
            controller?.sendCustomCommand(PlaybackCommands.RemoveSongs, removeSongsArgs(songs))
        }
    }

    @IgnorableReturnValue
    fun rescanDeviceFolder(id: String) = scope.launch(Dispatchers.IO) {
        app.library.folders().firstOrNull { it.id == id }?.let(app.folders::rescan)
    }

    @IgnorableReturnValue fun import(uris: List<Uri>) = scope.launch {
        var imported = 0
        var alreadyThere = 0
        var noRoom = 0
        for (uri in uris) {
            var taken: PickedAccess.File? = null
            var used = false
            try {
                taken = withContext(Dispatchers.IO) { picked.takeFile(uri) }
                if (taken == PickedAccess.File.NO_ROOM) {
                    // A file that is in the library already needs no access of its own.
                    if (withContext(Dispatchers.IO) { app.importer.holds(uri) }) {
                        alreadyThere++
                    } else {
                        noRoom++
                    }
                    continue
                }
                // A file that a download became comes back as the downloaded track, which has the
                // id of the TIDAL song and not the id of a file.
                used = app.importer.import(uri, direct = true).isFile
                if (used) imported++ else alreadyThere++
            } catch (error: Exception) {
                logged(error, Fault.IMPORT_FAILED, "file added by hand")
                notify(app.getString(R.string.notify_import_failed))
            } finally {
                // A file that is not in the library needs no access, which counts to the limit.
                if (!used && taken == PickedAccess.File.NEW) picked.release(uri)
            }
        }
        if (noRoom > 0) {
            app.debugLog.add(
                Category.APP,
                "$noRoom files not added: Android keeps access to no more"
            )
        }
        importNotice(app, imported, alreadyThere, noRoom)?.let { notify(it) }
    }

    @IgnorableReturnValue fun download(track: Track, quiet: Boolean = false) = work.launch {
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
    @IgnorableReturnValue fun downloadAll(tracks: List<Track>) = work.launch {
        if (tracks.size == 1) {
            download(tracks.single())
            return@launch
        }
        val missing = withContext(Dispatchers.IO) {
            val local = app.library.localTracks().mapTo(HashSet(), Track::id)
            AiContent.playable(tracks, aiAllowed)
                .filterNot { it.isFile || it.onDevice || it.id in local }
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
        app.screenRead("queue of the downloads", emptyList(), unreadable) {
            app.downloads.list.rows(offset, limit)
        }

    fun cancelDownload(track: Track) {
        app.debugLog.add(Category.DL, "download cancelled by user", DebugLog.song(track))
        scope.launch {
            val _ = libraryWrite(Fault.LIBRARY_WRITE_FAILED, "download not cancelled") {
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
        scope.launch {
            val _ = libraryWrite(Fault.LIBRARY_WRITE_FAILED, "downloads not cancelled") {
                app.downloads.cancelAll()
            }
        }
    }
    fun clearDownloadHistory() {
        scope.launch {
            val _ = libraryWrite(Fault.LIBRARY_WRITE_FAILED, "failed downloads not cleared") {
                app.downloads.list.removeFailed()
            }
        }
    }

    @IgnorableReturnValue fun removeLocal(copy: Track) = scope.launch {
        try {
            // The song of a list or of the queue can name a file that was replaced since.
            val track = withContext(Dispatchers.IO) { app.library.get(copy.id) } ?: copy
            controller?.let { player ->
                if (track.isFile) {
                    // The service takes every place of the song out together.
                    player.sendCustomCommand(
                        PlaybackCommands.RemoveSongs,
                        removeSongsArgs(listOf(track.id))
                    )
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
                    val _ = app.downloadFiles.delete(Uri.parse(track.localUri))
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
            val _ = tapped.trySend(Unit)
            pages.reloadDevicePlaylists()
        } catch (error: Exception) {
            logged(
                error,
                Fault.FILE_DELETE_FAILED,
                "song not removed from the device",
                DebugLog.song(copy)
            )
            notify(app.getString(R.string.notify_remove_failed))
        }
    }

    @IgnorableReturnValue
    fun createPlaylist(title: String, initialTrack: Track? = null) = scope.launch(Dispatchers.IO) {
        try {
            if (title.isNotBlank()) {
                // The playlist and its first song are stored together, or neither.
                app.library.atomically {
                    val playlist = app.library.createPlaylist(title)
                    initialTrack?.let { app.library.addToPlaylist(playlist.id, it) }
                }
                val _ = tapped.trySend(Unit)
                notify(app.getString(R.string.notify_playlist_created))
            }
        } catch (error: Exception) {
            app.debugLog.fault(Fault.PLAYLIST_SAVE_FAILED, "new playlist", error)
            notify(app.getString(R.string.notify_playlist_not_saved))
        }
    }

    @IgnorableReturnValue
    fun addToPlaylist(playlist: LocalPlaylist, track: Track) = scope.launch {
        if (libraryWrite(Fault.PLAYLIST_SAVE_FAILED, "song not added") {
                app.library.addToPlaylist(playlist.id, track)
            }
        ) {
            val _ = tapped.trySend(Unit)
            notify(app.getString(R.string.notify_added_to, playlist.title))
        }
    }

    @IgnorableReturnValue fun deletePlaylist(id: String) = scope.launch {
        if (libraryWrite(Fault.PLAYLIST_SAVE_FAILED, "not deleted") {
                app.library.deletePlaylist(id)
            }
        ) {
            val _ = tapped.trySend(Unit)
            pages.close(id)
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
        lyricsJob = work.launch {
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
            val cached = app.storedLyrics(track.id)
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
                ui.update { it.copy(lyricsStatus = LyricsStatus.unavailable(app.tidal.signedIn)) }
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
    @IgnorableReturnValue fun playFromSearch(query: String) = work.launch {
        val text = query.trim()
        if (text.isEmpty()) return@launch
        val newest = listOnItsWay.chosen()
        val local = withContext(Dispatchers.IO) {
            val words = SearchWords(text)
            (app.library.localTracks() + app.library.favorites() + app.library.recent()).filter {
                words.matches(it.searchText)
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
        val found = withContext(Dispatchers.IO) {
            app.playableNow((local + remote).distinctBy(Track::id))
        }
        val tracks = found.take(30)
        app.debugLog.add(Category.APP, "voice request: ${tracks.size} songs found")
        if (tracks.isEmpty()) {
            notify(app.getString(R.string.notify_nothing_found, text))
            return@launch
        }
        awaitPlayer()
        if (newest()) play(tracks, 0, app.getString(R.string.nav_search))
    }

    fun scrobbleToken(): String = app.sessions.scrobbleToken().orEmpty()

    /**
     * Keeps the scrobbling settings. Returns null, or why nothing was changed, in the words for the
     * dialog that asked.
     */
    @IgnorableReturnValue
    fun saveScrobbling(enabled: Boolean, server: String, token: String): String? {
        val refused = app.scrobbler.refusal(enabled, server.trim(), token.trim())
        if (refused != null) return app.getString(refused)
        try {
            app.scrobbler.save(enabled, server, token)
        } catch (error: Exception) {
            // The log cleans the value after the word for a sign-in value, so these lines name the
            // step in other words.
            app.debugLog.fault(Fault.SCROBBLE_FAILED, "login not saved", error)
            notify(app.getString(R.string.notify_token_not_saved))
            return null
        }
        if (enabled) scope.launch { app.scrobbler.flush() }
        return null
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

    suspend fun listeningStats(days: Int): ListeningStats = app.screenRead(
        "statistics",
        ListeningStats(0, 0, 0, emptyList(), emptyList()),
        unreadable
    ) {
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
    suspend fun excludedTracks(minutes: Int): List<ExcludedTrack> = app.screenRead(
        "songs that rest",
        emptyList(),
        unreadable
    ) {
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
    @IgnorableReturnValue fun allowAgain(track: Track) = scope.launch {
        val _ = libraryWrite(Fault.LIBRARY_WRITE_FAILED, "song not allowed again") {
            app.library.allowAgain(track.id)
        }
    }

    @IgnorableReturnValue fun clearListeningHistory() = scope.launch {
        if (libraryWrite(Fault.LIBRARY_WRITE_FAILED, "history not cleared") {
                app.library.clearHistory()
            }
        ) {
            notify(app.getString(R.string.notify_history_cleared))
        }
    }

    @IgnorableReturnValue fun exportBackup(destination: Uri) = exportBackup(destination) {
        io.github.yyan115.opentune.data.BackupManager(app).write(it)
    }

    /** Saves the backup that [write] gives to [destination]. */
    @IgnorableReturnValue
    internal fun exportBackup(destination: Uri, write: (java.io.OutputStream) -> Unit) =
        scope.launch(Dispatchers.IO) {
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

    @IgnorableReturnValue fun importBackup(source: Uri) = scope.launch(Dispatchers.IO) {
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
                    app.countText(
                        R.plurals.playlist_count,
                        summary.playlists,
                        summary.playlists
                    ),
                    app.countText(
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
        } catch (error: SQLiteException) {
            app.debugLog.fault(Fault.RESTORE_FAILED, "library not written", error)
            // A part of the backup can be in the library by now.
            refreshLocal()
            notify(app.getString(R.string.notify_restore_not_written))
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

    fun showCredits(kind: String, id: String, title: String) = credits.show(kind, id, title)

    fun dismissCredits() {
        credits.end()
        ui.update { it.copy(credits = null) }
    }

    private val aiAllowed get() = ui.value.settings.allowAiContent

    /**
     * The tracks that may play. Radio, mixes and the music that follows the queue take only these.
     */
    private fun playable(tracks: List<Track>) = AiContent.playable(tracks, aiAllowed)

    /** Tells the listener why a song whose file is not on the device does not play. */
    fun fileIsMissing() = notify(app.getString(R.string.error_file_unreadable))

    /** Tells the listener why a track that TIDAL marks as AI-generated does not play. */
    fun aiContentIsOff() = notify(app.getString(R.string.notify_ai_off))

    // The window of the avoid repeats setting, as the player uses it for the music that follows the
    // queue.
    private val freshSongs = FreshSongs(
        { ui.value.settings.avoidRepeatMinutes },
        { since -> withContext(Dispatchers.IO) { app.library.playedSince(since) } },
        { app.debugLog.add(Category.QUEUE, it) }
    )

    /**
     * The songs of [tracks] that were not played lately, and a line in the debug log that says how
     * many that were.
     */
    private suspend fun fresh(tracks: List<Track>, source: String): List<Track> =
        freshSongs.of(tracks, source)

    @IgnorableReturnValue fun playTrackRadio(track: Track) = accountAction {
        val newest = listOnItsWay.chosen()
        val radio = fresh(
            playable(app.tidal.trackRadio(track.id)).filterNot { it.id == track.id },
            "track radio"
        )
        if (!newest()) return@accountAction
        if (radio.isEmpty()) {
            notify(app.getString(R.string.notify_no_radio_track))
        } else {
            play(listOf(track) + radio)
        }
    }

    @IgnorableReturnValue fun playArtistRadio(artistId: String) = accountAction {
        val newest = listOnItsWay.chosen()
        val radio = fresh(playable(app.tidal.artistRadio(artistId)), "artist radio")
        if (!newest()) return@accountAction
        if (radio.isEmpty()) notify(app.getString(R.string.notify_no_radio_artist)) else play(radio)
    }

    @IgnorableReturnValue
    fun playArtistTopTracks(artistId: String, shuffle: Boolean = false) = accountAction {
        val newest = listOnItsWay.chosen()
        val tracks = playable(app.tidal.artistTopTracks(artistId))
        if (!newest()) return@accountAction
        if (tracks.isEmpty()) {
            notify(app.getString(R.string.notify_artist_empty))
        } else {
            playTracks(tracks, shuffle)
        }
    }

    @IgnorableReturnValue fun playMix(mixId: String, shuffle: Boolean = false) = accountAction {
        val newest = listOnItsWay.chosen()
        val tracks = playable(app.tidal.mixTracks(mixId))
        if (!newest()) return@accountAction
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
        startQueue(tracks, if (shuffle) null else 0, source, if (shuffle) true else null)
    }

    /**
     * Loads the playlists and folders inside a folder. The last result stays on screen until a new
     * one arrives. A folder without its list keeps the reason, which its page shows.
     */
    @IgnorableReturnValue fun loadFolder(id: String = TidalClient.ROOT_FOLDER) = work.launch {
        val account = app.tidal.accountId
        if (account.isBlank()) return@launch
        ui.update { it.withoutFolder(id, null) }
        if (ui.value.folders[id] == null) {
            app.copyOf(account, "folder:$id", JsonCodec::decodeReleases)?.let { list ->
                ui.update { it.withFolder(id, list) }
            }
        }
        if (!ui.value.signedIn) return@launch
        if (ui.value.settings.offline) {
            ui.update { it.withoutFolder(id, ListStatus.Offline) }
            return@launch
        }
        try {
            copies.load(LibraryList.Playlists, "folder:$id", {
                accountList(
                    { ui.value.folders[id].orEmpty() },
                    { it.type to it.id },
                    { app.tidal.playlistFolder(id, it) }
                ).items
            }, { list -> ui.update { it.withFolder(id, list) } }) { ui.value.folders[id] }
        } catch (error: Exception) {
            logged(error, Fault.LIBRARY_LOAD_FAILED, "playlist folder")
            ui.update { it.withoutFolder(id, ListStatus.Failed(userMessage(error))) }
        }
    }

    /** Loads every folder that was opened, because one of them can be on the screen. */
    private suspend fun refreshFolders() {
        ui.value.folders.keys.plus(TidalClient.ROOT_FOLDER).forEach { loadFolder(it).join() }
    }

    @IgnorableReturnValue fun createFolder(name: String) = accountAction {
        if (name.isBlank()) return@accountAction
        val _ = app.tidal.createFolder(name)
        refreshFolders()
        notify(app.getString(R.string.notify_folder_created))
    }

    @IgnorableReturnValue fun renameFolder(folder: Release, name: String) = accountAction {
        if (name.isBlank()) return@accountAction
        app.tidal.renameFolder(folder.id, name)
        refreshFolders()
    }

    /**
     * Deletes a folder after moving its playlists to the top level, because TIDAL hides the
     * playlists of a deleted folder.
     */
    @IgnorableReturnValue fun deleteFolder(folder: Release) = accountAction {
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

    @IgnorableReturnValue fun moveToFolder(playlist: Release, folderId: String) = accountAction {
        app.tidal.moveToFolder(playlist.id, folderId)
        refreshFolders()
    }

    @IgnorableReturnValue fun toggleFollow(artist: Release) = accountAction {
        switches.flip("follow:${artist.id}", {
            ui.value.artists.any { it.id == artist.id }
        }) { follow ->
            app.tidal.setArtistFollowed(artist.id, follow)
            ui.update { it.copy(artists = it.artists.withSaved(artist, follow, Release::id)) }
            copies.keep(ui.value, LibraryList.Artists)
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
        searchPreferences.putRecentSearches(next)
    }
    fun clearSearches() {
        ui.update { it.copy(recentSearches = emptyList()) }
        searchPreferences.edit().remove("recent").apply()
    }

    /**
     * Saves the queue as a playlist on the account or on the device. A queue with a local file can
     * only go to the device.
     */
    @IgnorableReturnValue
    fun saveQueueAsPlaylist(title: String, home: PlaylistHome = PlaylistHome.Device) =
        work.launch(Dispatchers.IO) {
            val queue = ui.value.playback.queue
            if (title.isBlank() || queue.isEmpty()) return@launch
            try {
                val onAccount = home == PlaylistHome.Account && app.tidal.signedIn &&
                    !ui.value.settings.offline && queue.none(Track::isFile)
                // The message counts the songs of the playlist, which holds each song once.
                val (name, count) = if (onAccount) {
                    val playlist = app.tidal.createPlaylist(title.trim())
                    val change = PlaylistChange(playlist, added = true)
                    ui.update {
                        it.copy(playlists = it.playlists + playlist).withPlaylistInFolders(change)
                    }
                    copies.keep(ui.value, LibraryList.Playlists, change)
                    val ids = queue.map(Track::id).distinct()
                    ids.chunked(50).forEach { app.tidal.addToPlaylist(playlist.id, it) }
                    playlist.title to ids.size
                } else {
                    // All of the queue is stored, or nothing: a message that says the playlist
                    // was not saved leaves none behind.
                    val playlist = app.library.addAllToPlaylist(queue) {
                        app.library.createPlaylist(title)
                    }
                    val _ = tapped.trySend(Unit)
                    playlist.title to app.library.playlistTracks(playlist.id).size
                }
                notify(
                    app.countText(
                        R.plurals.notify_queue_saved,
                        count,
                        count,
                        name
                    )
                )
            } catch (error: Exception) {
                logged(error, Fault.PLAYLIST_SAVE_FAILED, "queue as a playlist")
                notify(app.getString(R.string.notify_playlist_not_saved))
            }
        }

    /** `answered` is set when the question for the saved queue was answered. */
    private fun updatePlayback(rebuildQueue: Boolean = true, answered: Boolean = false) {
        val player = controller ?: return
        val queue =
            if (rebuildQueue) queueTracks.of(player.currentTimeline) else ui.value.playback.queue
        // The format comes from one place, the same as in the clock above. A controller does not
        // receive the tag of an item, and the copy of a song in the queue often has no format, so
        // reading either here blanked the format at every event of the player until the next tick.
        val quality = qualityOf(queue.getOrNull(player.currentMediaItemIndex), ui.value.local)
        val song = queue.getOrNull(player.currentMediaItemIndex)
        val item = player.currentMediaItem
        // The bar shows the place and the length at once, and not with the next look at the
        // player, so that a seek or a new song does not show the old ones for a moment.
        clock.follow(player)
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
                    pauses = player.pausesAtThePress,
                    shuffle = player.shuffleModeEnabled,
                    repeat = player.repeatMode, quality = quality,
                    nextIndex = player.nextMediaItemIndex,
                    // Until the saved queue is back, an event of an empty player says nothing.
                    known = it.playback.known || answered || queue.isNotEmpty(),
                    besideList = item != null && (item.isManual() || item.isSimilar()),
                    duration = lengthOf(player, song),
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
                ).data(address).memoryCacheKey(address).asOfflineMode(offline).build()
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

    /**
     * Asks the player for the queue of the last session when it holds none, and shows it with the
     * source that the screen saved with it. The screen knows the queue once the player answered or
     * the queue arrived.
     */
    private fun restoreQueue(player: MediaController) {
        if (player.mediaItemCount > 0) {
            updatePlayback()
            return
        }
        val answer = player.sendCustomCommand(PlaybackCommands.Restore, Bundle.EMPTY)
        answer.addListener({
            val restored = runCatching {
                answer.get().extras.getBoolean(PlaybackCommands.RESULT_RESTORED)
            }
                .onFailure {
                    app.debugLog.fault(Fault.PLAYER_UNREACHABLE, "queue not restored", it)
                }
                .getOrDefault(false)
            if (restored) {
                ui.update { state ->
                    state.copy(
                        playback = state.playback.copy(
                            source = savedQueue.source
                        )
                    )
                }
            }
            if (!restored || player.mediaItemCount > 0) updatePlayback(answered = true)
        }, ContextCompat.getMainExecutor(app))
    }

    fun canEdit(release: Release): Boolean = release.type == ReleaseType.PLAYLIST && (
        release.isDevicePlaylist || (
            app.tidal.signedIn && release.ownerId.isNotBlank() &&
                release.ownerId == app.tidal.accountId
            )
        )

    /** Searches TIDAL for tracks, for the sheet that adds songs to a playlist. */
    suspend fun searchTracks(text: String): FoundSongs = try {
        FoundSongs(text, app.tidal.search(text).tracks)
    } catch (error: Exception) {
        logged(error, Fault.SEARCH_FAILED, "songs to add")
        FoundSongs(text, error = userMessage(error))
    }

    // One add at a time for each playlist. A change of a playlist of TIDAL carries the version that
    // was read, and the songs of the phone keep the order of their taps. No playlist waits for
    // another one, so that a slow answer of TIDAL holds up no playlist of the phone.
    private val playlistLocks = HashMap<String, kotlinx.coroutines.sync.Mutex>()

    /**
     * Adds a track to a playlist of the account or to a playlist made on the device. A page of the
     * playlist that is open shows the new track.
     */
    @IgnorableReturnValue
    fun addToPlaylist(playlist: Release, track: Track, quiet: Boolean = false) = work.launch {
        if (!canEdit(playlist)) return@launch
        try {
            playlistLocks.getOrPut(playlist.id) { kotlinx.coroutines.sync.Mutex() }.withLock {
                if (playlist.isDevicePlaylist) {
                    withContext(Dispatchers.IO) {
                        app.library.addToPlaylist(playlist.id, track)
                    }
                    val _ = tapped.trySend(Unit)
                } else {
                    if (!app.tidal.signedIn || ui.value.settings.offline) {
                        notify(app.getString(R.string.notify_account_change))
                        return@withLock
                    }
                    app.tidal.addToPlaylist(playlist.id, track.id)
                }
            }
            pages.edit(playlist) { songs ->
                if (songs.any { it.id == track.id }) songs else songs + track
            }
            pages.reload(playlist)
            if (!quiet) notify(app.getString(R.string.notify_added_to, playlist.title))
        } catch (error: Exception) {
            logged(error, Fault.PLAYLIST_SAVE_FAILED, "song not added", DebugLog.song(track))
            pages.changeFailed(playlist, error)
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

    @IgnorableReturnValue
    fun createCloudPlaylist(title: String, initialTrack: Track? = null) = accountAction {
        val playlist = app.tidal.createPlaylist(title.trim())
        val change = PlaylistChange(playlist, added = true)
        ui.update {
            it.copy(playlists = it.playlists + playlist).withPlaylistInFolders(change)
        }
        copies.keep(ui.value, LibraryList.Playlists, change)
        initialTrack?.let { app.tidal.addToPlaylist(playlist.id, it.id) }
        notify(app.getString(R.string.notify_tidal_playlist_created))
    }

    @IgnorableReturnValue fun renamePlaylist(release: Release, title: String) = work.launch {
        if (!canEdit(release) || title.isBlank()) return@launch
        try {
            if (release.isDevicePlaylist) {
                withContext(Dispatchers.IO) { app.library.renamePlaylist(release.id, title) }
                val _ = tapped.trySend(Unit)
            } else {
                app.tidal.renamePlaylist(release.id, title.trim())
            }
            val renamed = release.copy(title = title.trim())
            pages.rename(renamed)
            ui.update {
                it.copy(
                    playlists = it.playlists.map { playlist ->
                        if (playlist.id == release.id) {
                            renamed
                        } else {
                            playlist
                        }
                    }
                ).let { shown ->
                    if (release.isDevicePlaylist) {
                        shown
                    } else {
                        shown.withPlaylistInFolders(PlaylistChange(renamed))
                    }
                }
            }
            if (!release.isDevicePlaylist) {
                copies.keep(ui.value, LibraryList.Playlists, PlaylistChange(renamed))
            }
        } catch (error: Exception) {
            logged(error, Fault.PLAYLIST_SAVE_FAILED, "not renamed")
            pages.changeFailed(release, error)
        }
    }

    @IgnorableReturnValue
    fun removeFromPlaylist(release: Release, track: Track, index: Int) = work.launch {
        if (!canEdit(release)) return@launch
        try {
            if (release.isDevicePlaylist) {
                withContext(Dispatchers.IO) { app.library.removeFromPlaylist(release.id, track.id) }
                val _ = tapped.trySend(Unit)
            } else {
                app.tidal.removeFromPlaylist(release.id, index, track.id)
            }
            pages.edit(release) { songs ->
                songs.filterIndexed { place, song -> place != index || song.id != track.id }
            }
            pages.reload(release)
        } catch (error: Exception) {
            logged(error, Fault.PLAYLIST_SAVE_FAILED, "song not removed", DebugLog.song(track))
            pages.changeFailed(release, error)
        }
    }

    @IgnorableReturnValue
    fun moveInPlaylist(release: Release, position: Int, delta: Int) = work.launch {
        val tracks = ui.value.opened.of(release.id)?.tracks.orEmpty()
        val target = position + delta
        if (!canEdit(release) || position !in tracks.indices || target !in tracks.indices) {
            return@launch
        }
        try {
            if (release.isDevicePlaylist) {
                withContext(Dispatchers.IO) {
                    app.library.moveInPlaylist(release.id, position, target)
                }
                val _ = tapped.trySend(Unit)
            } else {
                app.tidal.moveInPlaylist(release.id, position, target, tracks[position].id)
            }
            pages.edit(release) { songs -> songs.moved(position, target, tracks[position].id) }
            pages.reload(release)
        } catch (error: Exception) {
            logged(error, Fault.PLAYLIST_SAVE_FAILED, "song not moved")
            pages.changeFailed(release, error)
        }
    }

    @IgnorableReturnValue fun deletePlaylist(release: Release) = work.launch {
        if (!canEdit(release)) return@launch
        try {
            if (release.isDevicePlaylist) {
                withContext(Dispatchers.IO) { app.library.deletePlaylist(release.id) }
                val _ = tapped.trySend(Unit)
            } else {
                app.tidal.deletePlaylist(release.id)
            }
            val change = PlaylistChange(release, there = false)
            ui.update {
                it.copy(
                    playlists = it.playlists.filterNot { playlist -> playlist.id == release.id }
                ).withPlaylistInFolders(change)
            }
            if (!release.isDevicePlaylist) {
                copies.keep(ui.value, LibraryList.Playlists, change)
            }
            pages.close(release.id)
        } catch (error: Exception) {
            logged(error, Fault.PLAYLIST_SAVE_FAILED, "not deleted")
            pages.changeFailed(release, error)
        }
    }

    @IgnorableReturnValue fun favoriteAlbum(release: Release) = accountAction {
        switches.flip("album:${release.id}", {
            ui.value.albums.any { it.id == release.id }
        }) { save ->
            app.tidal.setAlbumFavorite(release.id, save)
            ui.update { it.copy(albums = it.albums.withSaved(release, save, Release::id)) }
            copies.keep(ui.value, LibraryList.Albums)
        }
    }

    @IgnorableReturnValue fun favoritePlaylist(release: Release) = accountAction {
        switches.flip(
            "playlist:${release.id}",
            { ui.value.playlists.any { it.id == release.id } }
        ) { save ->
            app.tidal.setPlaylistFavorite(release.id, save)
            val change = PlaylistChange(release, there = save, added = save)
            ui.update {
                it.copy(playlists = it.playlists.withSaved(release, save, Release::id))
                    .withPlaylistInFolders(change)
            }
            copies.keep(ui.value, LibraryList.Playlists, change)
        }
    }

    private fun accountAction(action: suspend () -> Unit) = work.launch {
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
        if (app.tidal.onLibraryWritten === libraryWritten) app.tidal.onLibraryWritten = null
        if (app.tidal.onChangeUnconfirmed === changeUnconfirmed) {
            app.tidal.onChangeUnconfirmed = null
        }
        app.account.remove(accountHolder)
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
