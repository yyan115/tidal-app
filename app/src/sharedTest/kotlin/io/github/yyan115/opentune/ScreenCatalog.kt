package io.github.yyan115.opentune

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Contributor
import io.github.yyan115.opentune.core.Credit
import io.github.yyan115.opentune.core.LibraryList
import io.github.yyan115.opentune.core.LocalPlaylist
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.SearchResult
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.DownloadTransfer
import io.github.yyan115.opentune.data.Settings
import io.github.yyan115.opentune.ui.AddSongsSheet
import io.github.yyan115.opentune.ui.AddToPlaylistSheet
import io.github.yyan115.opentune.ui.AiGate
import io.github.yyan115.opentune.ui.AppDialog
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.AppearancePage
import io.github.yyan115.opentune.ui.ChangesAudio
import io.github.yyan115.opentune.ui.CreditsSheet
import io.github.yyan115.opentune.ui.CreditsUi
import io.github.yyan115.opentune.ui.DebugLogContent
import io.github.yyan115.opentune.ui.DebugLogState
import io.github.yyan115.opentune.ui.DetailScreen
import io.github.yyan115.opentune.ui.DialogConfirm
import io.github.yyan115.opentune.ui.DialogDismiss
import io.github.yyan115.opentune.ui.DownloadQueuePage
import io.github.yyan115.opentune.ui.DownloadQueueState
import io.github.yyan115.opentune.ui.EqualizerSheet
import io.github.yyan115.opentune.ui.LibraryContent
import io.github.yyan115.opentune.ui.LibraryScreen
import io.github.yyan115.opentune.ui.LibraryState
import io.github.yyan115.opentune.ui.LicenceDocumentContent
import io.github.yyan115.opentune.ui.LicenceDocuments
import io.github.yyan115.opentune.ui.LicencesContent
import io.github.yyan115.opentune.ui.ListStatus
import io.github.yyan115.opentune.ui.LocalAiGate
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.MoveToFolderDialog
import io.github.yyan115.opentune.ui.NameDialog
import io.github.yyan115.opentune.ui.NewPlaylistDialog
import io.github.yyan115.opentune.ui.NormalizationDialog
import io.github.yyan115.opentune.ui.NowPlayingScreen
import io.github.yyan115.opentune.ui.OnDeviceScreen
import io.github.yyan115.opentune.ui.OpenPages
import io.github.yyan115.opentune.ui.OutputStopDialog
import io.github.yyan115.opentune.ui.PageRoute
import io.github.yyan115.opentune.ui.PageScreenContent
import io.github.yyan115.opentune.ui.PageUi
import io.github.yyan115.opentune.ui.PermissionsPage
import io.github.yyan115.opentune.ui.PlaybackState
import io.github.yyan115.opentune.ui.PlayerSheet
import io.github.yyan115.opentune.ui.QueueSheet
import io.github.yyan115.opentune.ui.ReleasePage
import io.github.yyan115.opentune.ui.ScrobbleDialog
import io.github.yyan115.opentune.ui.SearchScreen
import io.github.yyan115.opentune.ui.SettingsPage
import io.github.yyan115.opentune.ui.SettingsScreen
import io.github.yyan115.opentune.ui.SetupScreen
import io.github.yyan115.opentune.ui.SleepTimerSheet
import io.github.yyan115.opentune.ui.SourceDetailsSheet
import io.github.yyan115.opentune.ui.TurnOffBitPerfectDialog
import io.github.yyan115.opentune.ui.TurnOnBitPerfectDialog
import io.github.yyan115.opentune.ui.VideoActions
import io.github.yyan115.opentune.ui.VideoLook
import io.github.yyan115.opentune.ui.VideoPage
import io.github.yyan115.opentune.ui.WelcomeScreen
import io.github.yyan115.opentune.ui.deviceRelease
import io.github.yyan115.opentune.ui.licenceAsset
import io.github.yyan115.opentune.ui.licenceEntries

/**
 * One screen in one state. [screen] is the name of the composable, and [state] says which state of
 * it this is. [known] is false while the content of the screen loads and after it did not come. The
 * screen says then neither that nothing is there nor counts it, see [NothingThere].
 */
class ScreenCase(
    val screen: String,
    val state: String,
    val known: Boolean = true,
    val content: @Composable (MainViewModel) -> Unit
)

/**
 * The songs and lists that the screens show. Names are long on purpose, so that a line that is too
 * long for a small screen shows.
 */
object Fixtures {
    fun track(i: Int, onDevice: Boolean = false, file: Boolean = false) = Track(
        if (file) "local:fx-$i" else "fx$i",
        "Song number $i with a title that is long enough to wrap",
        "Artist number $i",
        "Album number $i", "album$i", null, 215_000,
        localUri = if (onDevice || file) {
            "content://fixture/$i"
        } else {
            null
        },
        quality = "FLAC · 16-bit · 44.1 kHz", artistId = "artist$i",
        // A fixed day, so that a picture of the same screen is the same on every day.
        addedAt = 1_700_000_000_000L
    )
    fun tracks(count: Int, onDevice: Int = 0, files: Boolean = false) = (1..count).map {
        track(it, onDevice = it <= onDevice, file = files)
    }
    val playlist = Release(
        "fx-playlist",
        "A playlist with a name that is long enough to wrap",
        "TIDAL",
        null,
        type = ReleaseType.PLAYLIST
    )
    val albums = (1..6).map {
        Release("fx-album$it", "Album number $it", "Artist number $it", null)
    }
    val failure = "TIDAL could not be reached. Check the connection and try again."

    /** One album or playlist is open over the main screens. */
    fun opened(
        release: Release,
        tracks: List<Track> = emptyList(),
        loading: Boolean = false,
        error: String? = null
    ) = OpenPages().open(release).change(release.id) {
        ReleasePage(release, tracks, loading, error)
    }

    /** The library once the app has all of it, so a list without rows is empty. */
    val library = LibraryState(read = true, known = LibraryList.entries.toSet())
}

/** Every screen of the app in every state that it can be in, built from the real composables. */
@UnstableApi
object ScreenCatalog {
    private val nothingFound = AppState(
        signedIn = true,
        searchQuery = "zzzz",
        search = SearchResult(query = "zzzz"),
        library = Fixtures.library
    )

    /** The states of a screen that wait for its content or did not get it. */
    private val withoutContent = Regex("loading|searching|failed")

    private fun state(
        vararg parts: Pair<String, AppState>,
        content: @Composable (MainViewModel, AppState) -> Unit,
        screen: String
    ) = parts.map { (name, s) ->
        ScreenCase(screen, name, !withoutContent.matches(name)) { vm -> content(vm, s) }
    }

    /** The page of a music video without its picture, which only a player draws. */
    private fun videos(): List<ScreenCase> {
        val title = "A music video with a name that is too long for one line · Artist number 1"
        val paused = VideoLook(title, position = 61_000, duration = 215_000)
        val actions = VideoActions(onSmallWindow = {})
        return listOf(
            "playing" to paused.copy(playing = true),
            "paused" to paused,
            "loading" to VideoLook(title, loading = true),
            "failed" to paused.copy(error = Fixtures.failure)
        ).map { (state, look) ->
            ScreenCase("VideoPage", state, known = look.error == null && !look.loading) {
                VideoPage(look, actions, controls = true) {}
            }
        }
    }

    fun cases(): List<ScreenCase> = buildList {
        val songs = Fixtures.tracks(30)
        val signed = AppState(
            signedIn = true,
            settings = Settings(welcomeDone = true),
            favorites = songs,
            recent = songs.take(5),
            albums = Fixtures.albums,
            playlists = listOf(Fixtures.playlist)
        )
        val queueOf = { n: Int, shuffle: Boolean ->
            AppState(
                settings = Settings(welcomeDone = true),
                playback = PlaybackState(
                    queue = Fixtures.tracks(n),
                    index = if (n > 3) {
                        2
                    } else {
                        0
                    },
                    shuffle = shuffle,
                    nextIndex = 1,
                    playing = true,
                    duration = 215_000,
                    quality = "FLAC · 16-bit · 44.1 kHz"
                )
            )
        }

        addAll(
            state(
                "loading" to
                    AppState(opened = Fixtures.opened(Fixtures.playlist, loading = true)),
                "loaded" to AppState(opened = Fixtures.opened(Fixtures.playlist, songs)),
                "empty" to AppState(opened = Fixtures.opened(Fixtures.playlist)),
                "failed" to
                    AppState(
                        opened = Fixtures.opened(Fixtures.playlist, error = Fixtures.failure)
                    ),
                "everything on the device" to
                    AppState(
                        opened = Fixtures.opened(
                            Fixtures.playlist,
                            Fixtures.tracks(5, onDevice = 5)
                        )
                    ),
                screen = "DetailScreen",
                content = { vm, s -> DetailScreen(s, vm, { _, _ -> }) }
            )
        )
        addAll(
            state(
                "nothing asked" to AppState(signedIn = true),
                "results" to
                    AppState(
                        signedIn = true,
                        searchQuery = "number",
                        search = SearchResult(
                            tracks = songs.take(8),
                            albums = Fixtures.albums,
                            artists = Fixtures.albums
                        )
                    ),
                "no result" to nothingFound,
                "searching" to AppState(signedIn = true, searchQuery = "number", searching = true),
                "failed" to
                    AppState(
                        signedIn = true,
                        searchQuery = "number",
                        searchError = Fixtures.failure,
                        library = Fixtures.library
                    ),
                "signed out" to AppState(),
                screen = "SearchScreen",
                content = { vm, s -> SearchScreen(s, vm, {}, {}) }
            )
        )
        addAll(
            state(
                "signed out" to AppState(library = Fixtures.library),
                "signed in" to signed,
                "signed in and empty" to AppState(signedIn = true, library = Fixtures.library),
                "not loaded again" to
                    signed.copy(library = Fixtures.library.copy(error = Fixtures.failure)),
                screen = "LibraryScreen",
                content = { vm, s -> LibraryScreen(s, vm, {}, {}, {}, 0, {}) }
            )
        )
        // Every second song and album carries the mark of TIDAL for AI-generated music: with the
        // tag alone, and greyed out while AI content is not allowed.
        val marked = signed.copy(
            favorites = songs.mapIndexed { index, song ->
                song.copy(ai = index % 2 == 0, explicit = index % 4 == 0)
            }
        )
        val markedResults = AppState(
            signedIn = true,
            searchQuery = "number",
            search = SearchResult(
                tracks = marked.favorites.take(8),
                albums = Fixtures.albums.mapIndexed { index, album ->
                    album.copy(ai = index % 2 == 0)
                }
            )
        )
        for (allowed in listOf(true, false)) {
            val name = if (allowed) "songs with the AI tag" else "songs that may not play"
            add(
                ScreenCase("LibraryScreen", name) { vm ->
                    androidx.compose.runtime.CompositionLocalProvider(
                        LocalAiGate provides AiGate(allowed)
                    ) { LibraryScreen(marked, vm, {}, {}, {}, 0, {}) }
                }
            )
            add(
                ScreenCase("SearchScreen", name) { vm ->
                    androidx.compose.runtime.CompositionLocalProvider(
                        LocalAiGate provides AiGate(allowed)
                    ) { SearchScreen(markedResults, vm, {}, {}) }
                }
            )
        }
        addAll(
            state(
                "empty" to
                    AppState(
                        library = Fixtures.library,
                        downloads = DownloadQueueState(emptyList())
                    ),
                "files and playlists" to
                    AppState(
                        local = Fixtures.tracks(12, files = true),
                        localPlaylists = listOf(
                            LocalPlaylist(
                                "local:p1",
                                "A playlist of files",
                                Fixtures.tracks(3, files = true).map { it.id }
                            )
                        )
                    ),
                "downloads" to AppState(local = Fixtures.tracks(8, onDevice = 8)),
                screen = "OnDeviceScreen",
                content = { vm, s -> OnDeviceScreen(s, vm, {}, {}, {}, {}, {}, {}) }
            )
        )
        val queued = Fixtures.tracks(5)
        fun queue(waiting: Int, failed: Int, transfers: Boolean = false) = AppState(
            local = Fixtures.tracks(8, onDevice = 8).drop(5),
            downloads = DownloadQueueState(
                queued.take(waiting + failed).mapIndexed { index, song ->
                    Download(song, failed = index >= waiting)
                },
                if (transfers) DownloadTransfer(queued[0].id, 40) else null
            )
        )
        addAll(
            state(
                "a download that transfers, downloads that wait and a failed download" to
                    queue(waiting = 3, failed = 1, transfers = true),
                "downloads that wait" to queue(waiting = 2, failed = 0),
                "failed downloads only" to queue(waiting = 0, failed = 2),
                screen = "OnDeviceScreen",
                content = { vm, s -> OnDeviceScreen(s, vm, {}, {}, {}, {}, {}, {}) }
            )
        )
        addAll(LoadedScreens.cases(signed))
        addAll(
            state(
                "signed out" to AppState(),
                "signed in" to signed,
                "bit-perfect on" to signed.copy(settings = signed.settings.copy(bitPerfect = true)),
                screen = "SettingsScreen",
                content = { vm, s -> SettingsScreen(s, vm, {}, {}) }
            )
        )
        val waiting = Fixtures.track(1)
        val failed = Fixtures.track(2)
        addAll(
            state(
                "empty" to AppState(downloads = DownloadQueueState(emptyList())),
                "waiting and failed" to
                    AppState(
                        downloads = DownloadQueueState(
                            listOf(Download(waiting), Download(failed, failed = true))
                        )
                    ),
                screen = "DownloadQueuePage",
                content = { vm, s -> DownloadQueuePage(s, vm) }
            )
        )
        addAll(
            state(
                "empty" to queueOf(0, false),
                "one song" to queueOf(1, false),
                "many songs" to queueOf(40, false),
                "shuffled" to queueOf(12, true),
                screen = "QueueSheet",
                content = { vm, s -> QueueSheet(s, vm) {} }
            )
        )
        for ((name, ui) in listOf(
            "loading" to CreditsUi("An album", loading = true),
            "none" to CreditsUi("An album", loading = false),
            "failed" to CreditsUi("An album", loading = false, error = Fixtures.failure),
            "many credits" to
                CreditsUi(
                    "An album",
                    loading = false,
                    credits = (1..20).map {
                        Credit(
                            "Role $it",
                            listOf(
                                Contributor("A person with a long name $it", "$it"),
                                Contributor("Another", "x$it")
                            )
                        )
                    }
                )
        )) {
            add(
                ScreenCase("CreditsSheet", name, !withoutContent.matches(name)) {
                    CreditsSheet(ui, {}, {}, onRetry = { _, _, _ -> })
                }
            )
        }
        // A phone that failed the check of the 24-bit output says so in the sheet, and the line
        // must fit on every screen.
        add(
            ScreenCase("SourceDetailsSheet", "24-bit not supported") {
                val track = Fixtures.track(5).copy(quality = "FLAC · 24-bit · 96 kHz")
                SourceDetailsSheet(
                    track.quality.orEmpty(),
                    track,
                    null,
                    null,
                    null,
                    highResolution = false
                ) {}
            }
        )
        add(ScreenCase("SleepTimerSheet", "idle") { vm -> SleepTimerSheet(AppState(), vm) {} })
        add(
            ScreenCase("EqualizerSheet", "default") {
                EqualizerSheet(Settings(welcomeDone = true), {}, {})
            }
        )
        add(
            ScreenCase("AppearancePage", "default") {
                AppearancePage(Settings(welcomeDone = true), {}, {})
            }
        )
        add(
            ScreenCase("AddToPlaylistSheet", "with playlists") { vm ->
                AddToPlaylistSheet(
                    Fixtures.track(1),
                    AppState(
                        localPlaylists = listOf(
                            LocalPlaylist("local:p1", "A playlist of files", emptyList())
                        )
                    ),
                    vm,
                    {},
                    {}
                )
            }
        )
        add(
            ScreenCase("AddSongsSheet", "with songs") { vm ->
                AddSongsSheet(
                    Release("local:p1", "A playlist of files", "", null),
                    AppState(local = Fixtures.tracks(6, files = true)),
                    vm,
                    {
                    }
                )
            }
        )
        add(ScreenCase("NormalizationDialog", "track") { NormalizationDialog("track", {}, {}) })
        add(
            ScreenCase("ScrobbleDialog", "default") { vm ->
                ScrobbleDialog(Settings(welcomeDone = true), vm, {})
            }
        )
        add(ScreenCase("NameDialog", "new") { NameDialog("New folder", "", "Create", {}, {}) })
        add(
            ScreenCase("NewPlaylistDialog", "signed out") {
                NewPlaylistDialog(accountAvailable = false, onCreate = { _, _ -> }, onClose = {})
            }
        )
        add(
            ScreenCase("NewPlaylistDialog", "signed in") {
                NewPlaylistDialog(accountAvailable = true, onCreate = { _, _ ->
                }, onClose = {
                }, initialName = "A name that is long enough to wrap onto a second line")
            }
        )
        add(
            ScreenCase("MoveToFolderDialog", "folders") {
                MoveToFolderDialog(
                    Fixtures.playlist,
                    (1..4).map {
                        Release("f$it", "Folder $it", "", null, type = ReleaseType.FOLDER)
                    },
                    ListStatus.Known,
                    {},
                    {},
                    {}
                )
            }
        )
        add(
            ScreenCase("AppDialog", "title text and two actions") {
                AppDialog(
                    {
                    },
                    title = {
                        androidx.compose.material3.Text(
                            "A question that has a longer title than most"
                        )
                    },
                    text = {
                        androidx.compose.material3.Text(
                            "A sentence that explains what happens when the listener agrees, long enough to wrap onto a few lines on a small screen."
                        )
                    },
                    confirmButton = {
                        DialogConfirm({}) { androidx.compose.material3.Text("Confirm") }
                    },
                    dismissButton = {
                        DialogDismiss({}) { androidx.compose.material3.Text("Cancel") }
                    }
                )
            }
        )
        // The rows of a page of TIDAL: a mix with every state of its list, and the preview of an
        // artist.
        add(
            ScreenCase("PageScreen", "mix with more songs to load") { vm ->
                PageCase(
                    PageFixtures.page(
                        PageFixtures.mixHeader,
                        PageFixtures.list(20, total = 50, dataPath = "pages/data/mix")
                    ),
                    vm
                )
            }
        )
        add(
            ScreenCase("PageScreen", "mix with every song") { vm ->
                PageCase(PageFixtures.page(PageFixtures.mixHeader, PageFixtures.list(20)), vm)
            }
        )
        add(
            ScreenCase("PageScreen", "mix with one song") { vm ->
                PageCase(PageFixtures.page(PageFixtures.mixHeader, PageFixtures.list(1)), vm)
            }
        )
        add(
            ScreenCase("PageScreen", "mix without songs") { vm ->
                PageScreenContent(
                    PageRoute.mix("fx-mix"),
                    PageUi(PageFixtures.page(PageFixtures.mixHeader)),
                    AppState(signedIn = true),
                    vm,
                    androidx.lifecycle.viewmodel.compose.viewModel(),
                    {}
                )
            }
        )
        add(
            ScreenCase("PageScreen", "artist with a preview of the top songs") { vm ->
                PageCase(
                    PageFixtures.page(
                        PageFixtures.artistHeader,
                        PageFixtures.list(12, title = "Top tracks", showMore = "pages/data/top")
                    ),
                    vm
                )
            }
        )
        add(ScreenCase("PermissionsPage", "default") { PermissionsPage() })
        audioOutputDialogs()
        pagesThatLoad()
        listsWithoutRows()
        add(
            ScreenCase("SourceDetailsSheet", "24-bit song on a USB device") {
                SourceDetailsSheet(
                    "FLAC · 24-bit · 96 kHz",
                    Fixtures.track(1),
                    null,
                    facts = null,
                    path = io.github.yyan115.opentune.playback.PlaybackPath(
                        sourceBits = 24,
                        decoderBits = 24,
                        outputBits = 32,
                        outputRate = 96_000,
                        bitPerfect = true,
                        device = io.github.yyan115.opentune.playback.OutputDevice.USB,
                        deviceName = "A USB DAC with a long product name",
                        formats = listOf(
                            io.github.yyan115.opentune.core.DacFormat(44_100, 16, 12),
                            io.github.yyan115.opentune.core.DacFormat(384_000, 32, 12)
                        )
                    )
                ) {
                }
            }
        )
        add(ScreenCase("SetupScreen", "default") { SetupScreen("", {}, {}) })
        add(
            ScreenCase("SetupScreen", "chosen folder") {
                SetupScreen(
                    "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FLossless",
                    {
                    },
                    {}
                )
            }
        )
        add(ScreenCase("WelcomeScreen", "default") { WelcomeScreen({}, {}) })
        // The licences are read before the pages are drawn, as the clock of a test can go on, after
        // work in the background, on that background thread.
        add(
            ScreenCase("LicencesPage", "default") {
                val context = LocalContext.current
                val appName = androidx.compose.ui.res.stringResource(
                    io.github.yyan115.opentune.R.string.brand_name
                )
                LicencesContent(
                    androidx.compose.runtime.remember {
                        licenceEntries(licenceAsset(context, "THIRD_PARTY_NOTICES.txt"), appName)
                    }
                ) {}
            }
        )
        add(
            ScreenCase("LicenceDocumentPage", "Apache") {
                val context = LocalContext.current
                LicenceDocumentContent(
                    androidx.compose.runtime.remember {
                        licenceAsset(context, LicenceDocuments.getValue(SettingsPage.Apache))
                    }
                )
            }
        )
        for ((name, s) in listOf(
            "playing" to queueOf(5, false),
            "last song" to queueOf(1, false)
        )) {
            add(
                ScreenCase("NowPlayingScreen", name) { vm ->
                    val scope = rememberCoroutineScope()
                    NowPlayingScreen(
                        s,
                        vm,
                        androidx.compose.runtime.remember { PlayerSheet(true, scope) },
                        {},
                        {},
                        {},
                        {}
                    )
                }
            )
        }
    }

    /**
     * The states that show the data of the phone itself. The device tests show them with the cases
     * of the catalog. The picture tests leave them out, because the data is not the same in two
     * runs, and draw the same screen with the data of [LoadedScreens].
     */
    fun deviceCases(): List<ScreenCase> {
        // The log grows with every test before, and each row of a part drew it anew. So it is read
        // and its lines are built once, and every row draws the same state.
        var read: DebugLogState? = null
        return listOf(
            // The log is read before the page is drawn, for the same reason as the licences.
            ScreenCase("DebugLogPage", "of this device") {
                val app = LocalContext.current.applicationContext as OpenTuneApp
                DebugLogContent(
                    read ?: DebugLogState().also {
                        it.header = io.github.yyan115.opentune.data.DebugReport.header(app)
                        it.entries = app.debugLog.entries()
                        read = it
                    }
                )
            }
        )
    }

    /** The dialogs of the audio output: the questions about bit-perfect output and its notices. */
    private fun MutableList<ScreenCase>.audioOutputDialogs() {
        add(
            ScreenCase("TurnOnBitPerfectDialog", "both on") {
                TurnOnBitPerfectDialog(
                    Settings(welcomeDone = true, equalizer = true, normalization = "track"),
                    {
                    },
                    {}
                )
            }
        )
        add(
            ScreenCase("TurnOnBitPerfectDialog", "normalization on") {
                TurnOnBitPerfectDialog(Settings(welcomeDone = true, normalization = "album"), {
                }, {})
            }
        )
        add(
            ScreenCase("TurnOffBitPerfectDialog", "equalizer wanted") {
                TurnOffBitPerfectDialog(ChangesAudio.EQUALIZER, {}, {})
            }
        )
        val stops = listOf(
            "bit-perfect connection failed" to OutputStop.BitPerfect("24-bit 96 kHz"),
            "no bit-perfect format" to OutputStop.BitPerfectUnavailable("24-bit 96 kHz"),
            "song reduced by the phone" to OutputStop.BitPerfectReduced("24-bit 96 kHz"),
            "output not responding" to OutputStop.Unresponsive
        )
        for ((state, stop) in stops) {
            add(ScreenCase("OutputStopDialog", state) { OutputStopDialog(stop, {}, {}) })
        }
    }

    /** The pages that have nothing to show yet, because their content still loads. */
    private fun MutableList<ScreenCase>.pagesThatLoad() {
        add(
            ScreenCase("PageScreen", "album loading", known = false) { vm ->
                PageScreenContent(
                    PageRoute.album("fx-album1", "Album number 1"),
                    PageUi(loading = true),
                    AppState(signedIn = true),
                    vm,
                    androidx.lifecycle.viewmodel.compose.viewModel(),
                    {}
                )
            }
        )
        add(
            ScreenCase("LibraryScreen", "loading for the first time", known = false) { vm ->
                LibraryScreen(AppState(signedIn = true, syncing = true), vm, {}, {}, {}, 0, {})
            }
        )
        add(
            ScreenCase("LibraryScreen", "mixes loading", known = false) { vm ->
                LibraryContent(
                    AppState(signedIn = true),
                    vm,
                    androidx.lifecycle.viewmodel.compose.viewModel(),
                    PageUi(loading = true),
                    {},
                    {},
                    {},
                    4,
                    {}
                )
            }
        )
        add(
            ScreenCase("LibraryScreen", "playlists loading", known = false) { vm ->
                LibraryScreen(AppState(signedIn = true, syncing = true), vm, {}, {}, {}, 3, {})
            }
        )
        addAll(videos())
        val files = LocalPlaylist("local:p1", "A playlist of files", listOf("1", "2", "3"))
        add(
            ScreenCase("DetailScreen", "playlist of the device loading", known = false) { vm ->
                DetailScreen(
                    AppState(
                        opened = Fixtures.opened(deviceRelease(files), loading = true),
                        localPlaylists = listOf(files)
                    ),
                    vm,
                    { _, _ -> }
                )
            }
        )
        // The app starts, and the library and the queue of downloads were not read yet.
        add(
            ScreenCase("OnDeviceScreen", "loading", known = false) { vm ->
                OnDeviceScreen(AppState(), vm, {}, {}, {}, {}, {}, {})
            }
        )
        add(
            ScreenCase("DownloadQueuePage", "loading", known = false) { vm ->
                DownloadQueuePage(AppState(), vm)
            }
        )
        add(ScreenCase("LicencesPage", "loading", known = false) { LicencesContent(null) {} })
        add(
            ScreenCase("LicenceDocumentPage", "loading", known = false) {
                LicenceDocumentContent(null)
            }
        )
    }

    /** A tab of the library without a row, because its list did not come or nothing is in it. */
    private fun tab(
        state: String,
        app: AppState,
        filter: Int,
        known: Boolean = false,
        mixes: PageUi? = null,
        folder: Release? = null
    ) = ScreenCase("LibraryScreen", state, known) { vm ->
        LibraryContent(
            app,
            vm,
            androidx.lifecycle.viewmodel.compose.viewModel(),
            mixes,
            {},
            {},
            {},
            filter,
            {},
            folder
        )
    }

    private fun MutableList<ScreenCase>.listsWithoutRows() {
        val folder = Release("fx-folder", "A folder", "", null, type = ReleaseType.FOLDER)
        val failed = ListStatus.Failed(Fixtures.failure)
        val without = LibraryState(read = true, error = Fixtures.failure)
        add(tab("tracks not loaded", AppState(signedIn = true, library = without), 0))
        add(
            tab(
                "folder not loaded",
                AppState(
                    signedIn = true,
                    library = Fixtures.library.copy(missingFolders = mapOf(folder.id to failed))
                ),
                3,
                folder = folder
            )
        )
        val withoutFolders = mapOf("loading" to ListStatus.Loading, "folders not loaded" to failed)
        for ((state, status) in withoutFolders) {
            add(
                ScreenCase("MoveToFolderDialog", state, known = false) {
                    MoveToFolderDialog(Fixtures.playlist, emptyList(), status, {}, {}, {})
                }
            )
        }
        add(
            ScreenCase("AddToPlaylistSheet", "playlists not loaded", known = false) { vm ->
                AddToPlaylistSheet(
                    Fixtures.track(1),
                    AppState(signedIn = true, library = without),
                    vm,
                    {},
                    {}
                )
            }
        )
        add(
            ScreenCase("AddSongsSheet", "saved tracks not loaded", known = false) { vm ->
                AddSongsSheet(
                    Fixtures.playlist,
                    AppState(signedIn = true, library = without),
                    vm
                ) {}
            }
        )
        add(
            tab(
                "offline, no saved track on the device",
                AppState(
                    signedIn = true,
                    settings = Settings(welcomeDone = true, offline = true),
                    favorites = Fixtures.tracks(3),
                    library = Fixtures.library
                ),
                0
            )
        )
        add(
            tab(
                "no mixes",
                AppState(signedIn = true, library = Fixtures.library),
                4,
                known = true,
                mixes = PageUi(PageFixtures.page())
            )
        )
    }
}
