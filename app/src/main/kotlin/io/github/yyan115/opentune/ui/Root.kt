package io.github.yyan115.opentune.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OutputStop
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.isDevicePlaylist
import io.github.yyan115.opentune.data.openOrLog
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@UnstableApi
@Composable
fun OpenTuneRoot(
    vm: MainViewModel,
    state: AppState,
    initialDestination: Destination = Destination.Home,
    initialPlayer: Boolean = false,
    initialSettings: Boolean = false,
    initialLyrics: Boolean = false,
    showDownloadQueue: Boolean = false,
    onDownloadQueueShown: () -> Unit = {},
    showPlayer: Boolean = false,
    onPlayerShown: () -> Unit = {},
    link: io.github.yyan115.opentune.core.TidalLink? = null,
    onLinkTaken: () -> Unit = {}
) {
    // The position changes twice a second. Only the mini player reads it, so the rest of the screen does not recompose.
    val position = LocalPlaybackPosition.current.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val pagesVm: PagesViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    var destinationName by rememberSaveable { mutableStateOf(initialDestination.name) }
    var libraryFilter by rememberSaveable { mutableIntStateOf(0) }
    var settings by rememberSaveable { mutableStateOf(initialSettings) }
    var settingsPage by rememberSaveable { mutableStateOf<String?>(null) }
    var downloadQueue by rememberSaveable { mutableStateOf(false) }
    var cancelAllDownloads by rememberSaveable { mutableStateOf(false) }
    var nowPlaying by rememberSaveable { mutableStateOf(initialPlayer) }
    val sheetScope = rememberCoroutineScope()
    // While the app is on the screen it looks for changes that were made elsewhere, such as on the TIDAL website, and it looks at once when it comes back.
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_START) {
        vm.foreground(true)
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) {
        vm.foreground(false)
    }
    // How far the full player is open. A drag of the small player or of the full player moves it, and so do the buttons that open and close it.
    val sheet = remember { PlayerSheet(nowPlaying, sheetScope) }
    val windowHeight = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height
    SideEffect { sheet.height = windowHeight.toFloat() }
    LaunchedEffect(nowPlaying) { sheet.follow(nowPlaying) }
    val playerShown by remember { derivedStateOf { sheet.progress > 0.001f } }
    var queue by rememberSaveable { mutableStateOf(false) }
    var trackMenu by remember { mutableStateOf<Track?>(null) }
    var addToPlaylist by remember { mutableStateOf<Track?>(null) }
    var newPlaylist by remember { mutableStateOf(false) }
    var addSongs by remember { mutableStateOf(false) }
    var newPlaylistTrack by remember { mutableStateOf<Track?>(null) }
    var playlistTitle by remember { mutableStateOf("") }
    var playlistPosition by remember { mutableStateOf<Int?>(null) }
    var editPlaylist by remember { mutableStateOf(false) }
    var deletePlaylist by remember { mutableStateOf(false) }
    var removeTrack by remember { mutableStateOf<Track?>(null) }
    var detailsTrack by remember { mutableStateOf<Track?>(null) }
    var confirmStop by remember { mutableStateOf(false) }
    var navigationMenu by rememberSaveable { mutableStateOf(false) }
    var statsInfo by remember { mutableStateOf(false) }
    val configuration = LocalConfiguration.current
    val landscape = configuration.screenWidthDp > configuration.screenHeightDp
    val largeText = LocalDensity.current.fontScale > 1.3f
    val rail = landscape && !largeText
    // Without an account the app offers the music on the device, which has its own filter, so there is one place and no navigation.
    val destinations = if (state.signedIn) {
        listOf(
            Destination.Home,
            Destination.Search,
            Destination.Library,
            Destination.Device
        )
    } else {
        listOf(Destination.Device)
    }
    val destination =
        Destination.entries.firstOrNull {
            it.name == destinationName
        }?.takeIf { it in destinations }
            ?: destinations.first()
    val settingsPageOpen = SettingsPage.entries.firstOrNull { it.name == settingsPage }
    // Each visit of the debug log starts anew, with song names left out.
    val debugLog = remember(settingsPageOpen == SettingsPage.DebugLog) { DebugLogState() }
    // Everything that a screen remembers is kept while the screen is on the stack of screens, so it is still there when Settings, the player
    // or another page closes over it. A screen that was closed is forgotten, and it starts again from the top the next time.
    val saveable = rememberSaveableStateHolder()
    val kept = remember { mutableSetOf<String>() }
    val pageKeys = state.routes.map { it.key }
    val top = ScreenStack.top(
        destination.name.lowercase(),
        settings,
        settingsPageOpen,
        downloadQueue,
        state.detail?.id,
        pageKeys
    )
    val onStack = ScreenStack.onStack(
        destination.name.lowercase(),
        settings,
        settingsPageOpen,
        downloadQueue,
        state.detail?.id,
        pageKeys
    )
    LaunchedEffect(onStack) {
        kept.filter { it !in onStack }.forEach {
            saveable.removeState(it)
            kept.remove(it)
        }
    }
    val closeSettings = {
        settings = false
        settingsPage = null
        downloadQueue = false
    }
    val select: (
        Destination
    ) -> Unit = {
        destinationName = it.name
        closeSettings()
        vm.closeAll()
    }
    val navigation = destinations.size > 1
    val welcome = !state.settings.welcomeDone && !state.signedIn
    val snackbar = remember { SnackbarHostState() }
    val endOfQueue = stringResource(R.string.queue_end)
    val startOfQueue = stringResource(R.string.queue_start)
    val inDetail = state.detail != null || state.routes.isNotEmpty()
    val importer =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            vm.import(uris)
        }
    val permissions =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }
    // A download needs the permissions that apply to this version of Android. They are asked for when they are missing.
    val askPermissions = {
        val missing = Permissions.missing(context)
        if (missing.isNotEmpty()) permissions.launch(missing)
    }
    val importAudio = { importer.launch(arrayOf("audio/*")) }
    val folderPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri !=
                null
            ) {
                vm.addDeviceFolder(uri)
            }
        }
    val addFolder = { folderPicker.launch(null) }
    val openLogin = { startLogin(context, vm) }
    val openTrackMenu: (Track) -> Unit = {
        trackMenu = it
        playlistPosition = null
    }
    // A page opens over everything else, so the player, the settings and the lists behind it make way.
    val openRelease: (Release) -> Unit = { release ->
        closeSettings()
        nowPlaying = false
        queue =
            false
        vm.open(release)
    }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            vm.messageShown()
        }
    }
    // A tap on the notification of a download opens the queue from wherever the app was. Back leads to the list of what is on the device.
    LaunchedEffect(showDownloadQueue) {
        if (showDownloadQueue) {
            nowPlaying = false
            queue = false
            trackMenu = null
            detailsTrack = null
            select(Destination.Device)
            downloadQueue = true
            onDownloadQueueShown()
        }
    }
    // A tap on the player notification opens the full player over wherever the app was, while a song is loaded, playing or paused. The queue may
    // still be on its way from the player when the app starts, so the request is decided once the player has reported it: with nothing loaded the
    // app stays as it was, and the request ends.
    LaunchedEffect(showPlayer, state.playback.known) {
        if (!showPlayer || !state.playback.known) return@LaunchedEffect
        if (state.playback.track != null) {
            queue = false
            trackMenu = null
            detailsTrack = null
            closeSettings()
            downloadQueue = false
            // The player is what the tap asked for, so it is there at once and does not slide over the screen that was open before.
            sheet.openAtOnce()
            nowPlaying = true
        } else {
            onPlayerShown()
        }
    }
    LaunchedEffect(state.signedIn) { if (state.signedIn) vm.finishWelcome() }
    // The handle under the cursor of a text field and the keyboard are windows of their own, so they would stay on top of a video or of the full
    // player. They belong to the focus of the field, which ends when something opens over it.
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val covered = state.video != null || nowPlaying
    LaunchedEffect(covered) { if (covered) focus.clearFocus() }
    // A link of TIDAL opens over whatever the app showed. On a first launch it waits for the first screens, so that it opens after a sign-in there.
    val firstScreens = welcome || state.settings.setupPending
    LaunchedEffect(link, firstScreens) {
        if (link != null && !firstScreens) {
            nowPlaying = false
            queue = false
            trackMenu = null
            detailsTrack = null
            closeSettings()
            vm.openLink(link)
            onLinkTaken()
        }
    }
    BackHandler(
        enabled =
            state.detail != null || settings || downloadQueue || state.routes.isNotEmpty()
    ) {
        if (downloadQueue) {
            downloadQueue = false
        } else if (settingsPageOpen !=
            null
        ) {
            settingsPage = settingsPageOpen.parent?.name
        } else if (settings) {
            closeSettings()
        } else {
            vm.closeDetail()
        }
    }

    // The permissions page follows the first screen when there is anything to ask. It stays until the listener continues.
    val setupPending = state.settings.setupPending
    val setup = setupPending
    if (welcome) {
        WelcomeScreen(onSignIn = openLogin, onLocalOnly = vm::finishWelcome)
    } else if (setup) {
        SetupScreen(state.settings.downloadFolder, onFolderPicked = { tree ->
            vm.setDownloadFolder(tree, announce = false)
        }, onContinue = vm::finishSetup)
    } else {
        Row(
            Modifier.fillMaxSize().then(
                if (landscape) {
                    Modifier.windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Start)
                    )
                } else {
                    Modifier
                }
            )
        ) {
            if (rail && navigation) OpenTuneRail(destinations, destination, select)
            // The header is part of this column and not of the scaffold, so that it is measured before the screen, in the same pass. In the content of the
            // scaffold it was measured after the screen, so a screen that opened was measured while the header still had the height of the screen it replaced.
            // The surface gives the header the colours of the theme, as the scaffold does for its own content.
            Surface(Modifier.weight(1f), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxSize()) {
                    val title = if (downloadQueue) {
                        stringResource(R.string.downloads_queue_title)
                    } else if (settings) {
                        stringResource(settingsPageOpen?.title ?: R.string.nav_settings)
                    } else {
                        state.detail?.let {
                            when (it.type) {
                                ReleaseType.ALBUM -> stringResource(R.string.type_album)
                                ReleaseType.ARTIST -> stringResource(R.string.type_artist)
                                ReleaseType.PLAYLIST -> stringResource(R.string.type_playlist)
                                ReleaseType.MIX -> stringResource(R.string.type_mix)
                                ReleaseType.VIDEO -> stringResource(R.string.type_video)
                                ReleaseType.FOLDER -> stringResource(R.string.type_folder)
                            }
                        } ?: stringResource(destination.title)
                    }
                    Column(Modifier.statusBarsPadding()) {
                        // A page that opens over a tab has a back button. The button and the distance of the row from the edge follow this one value.
                        val backButton = settings || inDetail || downloadQueue
                        Row(
                            Modifier.fillMaxWidth().padding(
                                start = if (backButton ||
                                    largeText
                                ) {
                                    8.dp
                                } else {
                                    24.dp
                                },
                                end = 8.dp
                            ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (backButton) {
                                IconButton(onClick = {
                                    if (downloadQueue) {
                                        downloadQueue = false
                                    } else if (settingsPageOpen !=
                                        null
                                    ) {
                                        settingsPage = settingsPageOpen.parent?.name
                                    } else if (settings) {
                                        closeSettings()
                                    } else {
                                        vm.closeDetail()
                                    }
                                }) {
                                    Icon(
                                        OpenTuneIcons.ArrowBack,
                                        stringResource(R.string.action_back)
                                    )
                                }
                            } else if (largeText &&
                                navigation
                            ) {
                                IconButton(onClick = {
                                    navigationMenu = true
                                }) { Icon(OpenTuneIcons.Menu, stringResource(R.string.nav_open)) }
                            }
                            if (!backButton && !largeText) {
                                Icon(
                                    OpenTuneIcons.Brand,
                                    null,
                                    Modifier.size(22.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.width(9.dp))
                            }
                            Text(
                                stringResource(R.string.brand_name),
                                Modifier.weight(1f),
                                fontFamily = AppFonts.body,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                letterSpacing = 2.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (!settings && !downloadQueue) {
                                state.detail?.takeIf { state.routes.isEmpty() }?.let { release ->
                                    if (vm.canEdit(release)) {
                                        IconButton(onClick = {
                                            playlistTitle =
                                                release.title
                                            editPlaylist = true
                                        }) {
                                            Icon(
                                                OpenTuneIcons.Edit,
                                                stringResource(R.string.playlist_edit)
                                            )
                                        }
                                    }
                                    if (release.type == ReleaseType.PLAYLIST && state.signedIn &&
                                        !release.isDevicePlaylist &&
                                        !vm.canEdit(release)
                                    ) {
                                        IconButton(onClick = { vm.favoritePlaylist(release) }) {
                                            val saved = state.playlists.any { it.id == release.id }
                                            Icon(
                                                if (saved) {
                                                    OpenTuneIcons.Favorite
                                                } else {
                                                    OpenTuneIcons.FavoriteBorder
                                                },
                                                if (saved) {
                                                    stringResource(R.string.playlist_unsave)
                                                } else {
                                                    stringResource(R.string.playlist_save)
                                                }
                                            )
                                        }
                                    }
                                    if (release.type == ReleaseType.ALBUM &&
                                        state.signedIn
                                    ) {
                                        IconButton(onClick = { vm.favoriteAlbum(release) }) {
                                            val saved = state.albums.any { it.id == release.id }
                                            Icon(
                                                if (saved) {
                                                    OpenTuneIcons.Favorite
                                                } else {
                                                    OpenTuneIcons.FavoriteBorder
                                                },
                                                if (saved) {
                                                    stringResource(R.string.album_unsave)
                                                } else {
                                                    stringResource(R.string.album_save)
                                                }
                                            )
                                        }
                                    }
                                }
                                if (state.settings.offline) {
                                    Icon(
                                        OpenTuneIcons.CloudOff,
                                        stringResource(R.string.status_offline),
                                        Modifier.padding(end = 8.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                                IconButton(onClick = {
                                    settings = true
                                }) {
                                    Icon(
                                        OpenTuneIcons.Settings,
                                        stringResource(R.string.nav_settings),
                                        Modifier.size(22.dp)
                                    )
                                }
                            }
                        }
                        // The title line of a page that opens from another page has the height of a button, whether or not a button stands on it. So the title of
                        // every such page sits at the same place. The space that surrounds the text of a main page lies inside that height here.
                        val subPage = settingsPageOpen != null || downloadQueue
                        val titleActions =
                            settingsPageOpen == SettingsPage.Statistics ||
                                settingsPageOpen == SettingsPage.DebugLog ||
                                downloadQueue
                        if (!inDetail || settings ||
                            downloadQueue
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(
                                    start = 24.dp,
                                    end = if (titleActions) 8.dp else 24.dp,
                                    top = if (largeText) {
                                        2.dp
                                    } else if (subPage) {
                                        0.dp
                                    } else {
                                        6.dp
                                    },
                                    bottom = if (subPage &&
                                        !largeText
                                    ) {
                                        2.dp
                                    } else {
                                        14.dp
                                    }
                                )
                                    .then(
                                        if (subPage) {
                                            Modifier.heightIn(
                                                min = LocalMinimumInteractiveComponentSize.current
                                            )
                                        } else {
                                            Modifier
                                        }
                                    ),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    title,
                                    Modifier.weight(1f).testTag("page-title"),
                                    style = if (largeText || settingsPageOpen != null ||
                                        downloadQueue
                                    ) {
                                        AppFonts.title(30, 38)
                                    } else if (destination ==
                                        Destination.Home &&
                                        !settings
                                    ) {
                                        AppFonts.title(52, 58)
                                    } else {
                                        AppFonts.title(44, 50)
                                    }
                                )
                                // The explanation of the statistics sits on the line of the title.
                                if (settingsPageOpen ==
                                    SettingsPage.Statistics
                                ) {
                                    IconButton(onClick = {
                                        statsInfo = true
                                    }) {
                                        Icon(
                                            OpenTuneIcons.Info,
                                            stringResource(R.string.stats_info_label)
                                        )
                                    }
                                }
                                if (settingsPageOpen ==
                                    SettingsPage.DebugLog
                                ) {
                                    DebugLogActions(debugLog)
                                }
                                // The button is on the page whether or not a download waits, so that it does not appear when the list loads.
                                if (downloadQueue) {
                                    TextButton(
                                        onClick = { cancelAllDownloads = true },
                                        enabled =
                                            state.downloads.waiting > 0
                                    ) {
                                        Text(stringResource(R.string.downloads_cancel_all))
                                    }
                                }
                            }
                        }
                    }
                    Scaffold(
                        modifier = Modifier.weight(1f),
                        contentWindowInsets = WindowInsets.systemBars.only(
                            WindowInsetsSides.Horizontal
                        ),
                        bottomBar = {
                            Column {
                                if (state.playback.track != null &&
                                    !settings
                                ) {
                                    MiniPlayer(
                                        state.playback, position, onOpen = {
                                            nowPlaying = true
                                        }, onPlay = vm::togglePlay, onNext = vm::next, onDismiss = {
                                            vm.stopPlayback()
                                            nowPlaying =
                                                false
                                        },
                                        onPrevious = vm::previous,
                                        sheet = sheet,
                                        onSheetReleased = {
                                            nowPlaying =
                                                it
                                        },
                                        onEnd = {
                                            sheetScope.launch {
                                                snackbar.currentSnackbarData?.dismiss()
                                                snackbar.showSnackbar(endOfQueue)
                                            }
                                        },
                                        onStart = {
                                            sheetScope.launch {
                                                snackbar.currentSnackbarData?.dismiss()
                                                snackbar.showSnackbar(startOfQueue)
                                            }
                                        }
                                    )
                                }
                                if (!settings && !downloadQueue && !landscape && !largeText &&
                                    navigation
                                ) {
                                    OpenTuneNavigation(destinations, destination, select)
                                } else {
                                    Spacer(Modifier.navigationBarsPadding())
                                }
                            }
                        },
                        snackbarHost = { SnackbarHost(snackbar) }
                    ) { padding ->
                        Box(Modifier.fillMaxSize().padding(padding)) {
                            saveable.SaveableStateProvider(top) {
                                SideEffect { kept.add(top) }
                                when {
                                    downloadQueue -> DownloadQueuePage(state, vm)

                                    settings -> when (settingsPageOpen) {
                                        SettingsPage.Permissions -> PermissionsPage()

                                        SettingsPage.DebugLog -> DebugLogPage(debugLog)

                                        SettingsPage.Repeats -> AvoidRepeatsPage(state, vm)

                                        SettingsPage.Statistics -> StatisticsPage(vm)

                                        SettingsPage.Appearance ->
                                            AppearancePage(state.settings, { next ->
                                                vm.settings { next }
                                            }, onPreview = vm::previewTheme)

                                        SettingsPage.Licenses -> LicencesPage {
                                            settingsPage =
                                                it.name
                                        }

                                        SettingsPage.Apache,
                                        SettingsPage.Inter,
                                        SettingsPage.Serif,
                                        SettingsPage.Space,
                                        SettingsPage.Mono -> LicenceDocumentPage(settingsPageOpen)

                                        null -> SettingsScreen(state, vm, openLogin) {
                                            settingsPage =
                                                it.name
                                        }
                                    }

                                    state.routes.isNotEmpty() -> PageScreen(
                                        state.routes.last(),
                                        state,
                                        vm,
                                        pagesVm,
                                        openTrackMenu
                                    )

                                    state.detail != null -> DetailScreen(state, vm, {
                                            track,
                                            index
                                        ->
                                        trackMenu =
                                            track
                                        playlistPosition = index
                                    }, onAddSongs = { addSongs = true })

                                    destination == Destination.Home -> ListenScreen(
                                        state,
                                        vm,
                                        importAudio,
                                        openLogin,
                                        { filter ->
                                            libraryFilter =
                                                filter
                                            destinationName = Destination.Library.name
                                        },
                                        { destinationName = Destination.Device.name },
                                        openTrackMenu,
                                        {
                                            nowPlaying =
                                                true
                                        }
                                    )

                                    destination == Destination.Search -> SearchScreen(
                                        state,
                                        vm,
                                        openLogin,
                                        openTrackMenu
                                    )

                                    destination == Destination.Library -> LibraryScreen(
                                        state,
                                        vm,
                                        openLogin,
                                        {
                                            newPlaylistTrack =
                                                null
                                            playlistTitle = ""
                                            newPlaylist = true
                                        },
                                        openTrackMenu,
                                        libraryFilter,
                                        { libraryFilter = it }
                                    )

                                    else ->
                                        OnDeviceScreen(
                                            state,
                                            vm,
                                            importAudio,
                                            addFolder,
                                            openLogin,
                                            {
                                                newPlaylistTrack =
                                                    null
                                                playlistTitle = ""
                                                newPlaylist = true
                                            },
                                            { downloadQueue = true },
                                            openTrackMenu
                                        )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (navigationMenu) {
        AppSheet(onDismissRequest = { navigationMenu = false }) {
            Column(
                Modifier.navigationBarsPadding().verticalScroll(
                    rememberScrollState()
                ).padding(bottom = 16.dp)
            ) {
                destinations.forEach { item ->
                    NavigationDrawerItem(
                        selected = destination == item,
                        label = {
                            Text(stringResource(item.title))
                        },
                        icon = { Icon(item.icon, null) },
                        modifier = Modifier.padding(horizontal = 12.dp),
                        onClick = {
                            select(item)
                            navigationMenu = false
                        }
                    )
                }
            }
        }
    }

    // The sign-in finishes in the browser, so a spinner covers the screen while the app exchanges the answer.
    if (state.signingIn) SigningIn()
    if ((nowPlaying || playerShown) &&
        state.playback.track != null
    ) {
        NowPlayingScreen(
            state, vm, sheet, onClose = {
                nowPlaying =
                    false
            }, onQueue = { queue = true }, onMenu = openTrackMenu,
            onDrawn = if (showPlayer) onPlayerShown else null, onDownload = { track ->
                askPermissions()
                vm.download(track)
            }, onAlbum = { track ->
                openRelease(Release(track.albumId, track.album, track.artist, track.artwork))
            },
            onArtist = { track ->
                openRelease(
                    Release(
                        track.artistId,
                        track.artist.substringBefore(","),
                        "",
                        type = ReleaseType.ARTIST
                    )
                )
            }, initialLyrics = initialLyrics
        )
    }
    if (queue) QueueSheet(state, vm) { queue = false }
    trackMenu?.let { listed ->
        // The song of a list or of the queue is a copy, so the menu reads the saved record to know whether the song is on the device.
        val track = state.current(listed)
        AppSheet(onDismissRequest = {
            trackMenu = null
            playlistPosition = null
        }) {
            Column(
                Modifier.navigationBarsPadding().verticalScroll(
                    rememberScrollState()
                ).padding(bottom = 16.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                ) {
                    TrackArtwork(track, null, Modifier.size(52.dp))
                    Column(Modifier.weight(1f).padding(start = 14.dp)) {
                        TaggedTitle(
                            track.title,
                            track.explicit,
                            track.ai,
                            MaterialTheme.typography.titleMedium,
                            maxLines = 2
                        )
                        Text(
                            track.artist,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2
                        )
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                val saved = state.favorites.any { it.id == track.id }
                // A track that may not play has no action that would play or download it. Saving, playlists, its pages, its credits and sharing stay.
                val blocked = io.github.yyan115.opentune.core.AiContent.blocked(
                    track,
                    state.settings.allowAiContent
                )
                SettingRow(
                    if (saved) OpenTuneIcons.Favorite else OpenTuneIcons.FavoriteBorder,
                    if (saved) {
                        stringResource(R.string.track_unsave)
                    } else {
                        stringResource(R.string.track_save)
                    },
                    onClick = {
                        vm.favorite(track)
                        trackMenu =
                            null
                    }
                )
                if (!blocked) {
                    SettingRow(
                        OpenTuneIcons.PlaylistPlay,
                        stringResource(R.string.track_play_next),
                        onClick = {
                            vm.queue(track, true)
                            trackMenu =
                                null
                        }
                    )
                }
                if (!blocked) {
                    SettingRow(
                        OpenTuneIcons.QueueMusic,
                        stringResource(R.string.track_add_queue),
                        onClick = {
                            vm.queue(track)
                            trackMenu =
                                null
                        }
                    )
                }
                SettingRow(
                    OpenTuneIcons.PlaylistAdd,
                    stringResource(R.string.playlist_add),
                    onClick = {
                        addToPlaylist =
                            track
                        trackMenu = null
                    }
                )
                state.detail?.takeIf { vm.canEdit(it) }?.let { release ->
                    playlistPosition?.let { position ->
                        if (position >
                            0
                        ) {
                            SettingRow(
                                OpenTuneIcons.ArrowUpward,
                                stringResource(R.string.track_move_up),
                                onClick = {
                                    vm.moveInPlaylist(release, position, -1)
                                    trackMenu =
                                        null
                                    playlistPosition = null
                                }
                            )
                        }
                        if (position <
                            state.detailTracks.lastIndex
                        ) {
                            SettingRow(
                                OpenTuneIcons.KeyboardArrowDown,
                                stringResource(R.string.track_move_down),
                                onClick = {
                                    vm.moveInPlaylist(release, position, 1)
                                    trackMenu =
                                        null
                                    playlistPosition = null
                                }
                            )
                        }
                        SettingRow(
                            OpenTuneIcons.PlaylistRemove,
                            stringResource(R.string.track_remove_from_playlist),
                            onClick = {
                                vm.removeFromPlaylist(release, track, position)
                                trackMenu = null
                                playlistPosition =
                                    null
                            }
                        )
                    }
                }
                if (!track.onDevice &&
                    !blocked
                ) {
                    SettingRow(
                        OpenTuneIcons.Download,
                        stringResource(R.string.action_download),
                        onClick = {
                            askPermissions()
                            vm.download(track)
                            trackMenu = null
                        }
                    )
                }
                if (track.albumId.isNotBlank() &&
                    !track.isFile
                ) {
                    SettingRow(
                        OpenTuneIcons.Album,
                        stringResource(R.string.track_go_album),
                        onClick = {
                            openRelease(
                                Release(track.albumId, track.album, track.artist, track.artwork)
                            )
                            trackMenu =
                                null
                        }
                    )
                }
                if (track.artistId.isNotBlank() &&
                    !track.isFile
                ) {
                    SettingRow(
                        OpenTuneIcons.Person,
                        stringResource(R.string.track_go_artist),
                        onClick = {
                            openRelease(
                                Release(
                                    track.artistId,
                                    track.artist.substringBefore(","),
                                    "",
                                    type = ReleaseType.ARTIST
                                )
                            )
                            trackMenu =
                                null
                        }
                    )
                }
                if (!track.isFile && state.signedIn && !state.settings.offline) {
                    if (!blocked) {
                        SettingRow(
                            OpenTuneIcons.Radio,
                            stringResource(R.string.track_radio),
                            onClick = {
                                vm.playTrackRadio(track)
                                trackMenu =
                                    null
                            }
                        )
                    }
                    SettingRow(
                        OpenTuneIcons.Info,
                        stringResource(R.string.album_credits),
                        onClick = {
                            vm.showCredits("track", track.id, "${track.title} · ${track.artist}")
                            trackMenu =
                                null
                        }
                    )
                }
                if (!track.isFile) {
                    SettingRow(
                        OpenTuneIcons.Share,
                        stringResource(R.string.track_share),
                        onClick = {
                            context.startActivity(
                                Intent.createChooser(
                                    Intent(Intent.ACTION_SEND).setType("text/plain")
                                        .putExtra(
                                            Intent.EXTRA_TEXT,
                                            io.github.yyan115.opentune.core.ShareLink.track(
                                                track.id
                                            )
                                        ),
                                    resources.getString(R.string.track_share_title)
                                )
                            )
                            trackMenu =
                                null
                        }
                    )
                }
                val stored =
                    state.local.firstOrNull { it.id == track.id } ?: track.takeIf(Track::onDevice)
                if (stored !=
                    null
                ) {
                    SettingRow(
                        OpenTuneIcons.Info,
                        stringResource(R.string.track_details),
                        onClick = {
                            detailsTrack =
                                stored
                            trackMenu = null
                        }
                    )
                }
                // A file that came with a folder returns at the next scan, so it leaves with its folder. A download or a file that was added by hand can be removed.
                if (stored != null &&
                    (!stored.isFile || stored.id !in state.folderFiles)
                ) {
                    SettingRow(
                        OpenTuneIcons.RemoveCircleOutline,
                        stringResource(
                            if (stored.isFile) {
                                R.string.track_remove_file
                            } else {
                                R.string.track_remove_local
                            }
                        ),
                        onClick = {
                            removeTrack =
                                stored
                            trackMenu = null
                        }
                    )
                }
                // The menu of the full player can stop playback, and the action sits last in the menu, because a swipe on the small player now changes the track.
                if (nowPlaying &&
                    track.id == state.playback.track?.id
                ) {
                    SettingRow(
                        OpenTuneIcons.Close,
                        stringResource(R.string.player_stop),
                        onClick = {
                            confirmStop =
                                true
                            trackMenu = null
                        }
                    )
                }
            }
        }
    }
    if (cancelAllDownloads) {
        val cancellable = state.downloads.waiting
        // A download may finish while the question is open, and the question then has no subject.
        LaunchedEffect(cancellable) { if (cancellable == 0) cancelAllDownloads = false }
        if (cancellable >
            0
        ) {
            AppDialog(
                onDismissRequest = {
                    cancelAllDownloads = false
                },
                title = {
                    Text(
                        pluralStringResource(
                            R.plurals.downloads_cancel_all_title,
                            cancellable,
                            cancellable
                        )
                    )
                },
                text = { Text(stringResource(R.string.downloads_cancel_all_text)) },
                confirmButton = {
                    DialogConfirm(destructive = true, onClick = {
                        vm.cancelAllDownloads()
                        cancelAllDownloads =
                            false
                    }) { Text(stringResource(R.string.downloads_cancel_all)) }
                },
                dismissButton = {
                    DialogDismiss(onClick = {
                        cancelAllDownloads = false
                    }) { Text(stringResource(R.string.downloads_keep)) }
                }
            )
        }
    }
    // The notice is a dialog, so that it shows over the full player as well.
    val app = context.applicationContext as io.github.yyan115.opentune.OpenTuneApp
    val outputStopped by app.outputStopped.collectAsStateWithLifecycle()
    outputStopped?.let { stop ->
        AppDialog(
            onDismissRequest = { app.outputStopped.value = null },
            title = {
                Text(
                    stringResource(
                        when (stop) {
                            is OutputStop.BitPerfect -> R.string.bitperfect_failed_title

                            is OutputStop.BitPerfectUnavailable ->
                                R.string.bitperfect_unavailable_title

                            OutputStop.Unresponsive -> R.string.output_not_responding
                        }
                    )
                )
            },
            text = when (stop) {
                is OutputStop.BitPerfect -> (
                    {
                        Text(stringResource(R.string.bitperfect_failed_text, stop.label))
                    }
                    )

                is OutputStop.BitPerfectUnavailable -> (
                    {
                        Text(stringResource(R.string.bitperfect_unavailable_text, stop.label))
                    }
                    )

                OutputStop.Unresponsive -> null
            },
            confirmButton = {
                DialogConfirm(onClick = {
                    app.outputStopped.value = null
                    nowPlaying =
                        false
                    queue = false
                    vm.closeAll()
                    settings = true
                    settingsPage =
                        SettingsPage.DebugLog.name
                    downloadQueue = false
                }) { Text(stringResource(R.string.debug_log_view)) }
            },
            dismissButton = {
                DialogDismiss(onClick = {
                    app.outputStopped.value = null
                }) { Text(stringResource(R.string.action_close)) }
            }
        )
    }
    // Settings that were restored or kept from before can have bit-perfect output together with what it excludes. The listener decides which stays.
    if (!welcome && !setup && state.settings.usesBitPerfect() &&
        state.settings.changingAudio().isNotEmpty()
    ) {
        TurnOnBitPerfectDialog(state.settings, onConfirm = {
            vm.settings { it.withBitPerfect() }
        }, onCancel = { vm.settings { it.copy(bitPerfect = false) } })
    }
    if (statsInfo) {
        AppDialog(
            onDismissRequest = {
                statsInfo = false
            },
            text = { Text(stringResource(R.string.stats_info)) },
            confirmButton = {
                DialogDismiss(onClick = {
                    statsInfo = false
                }) { Text(stringResource(R.string.action_close)) }
            }
        )
    }
    state.update?.let { found ->
        AppDialog(
            onDismissRequest = vm::dismissUpdate,
            title = {
                Text(stringResource(R.string.update_title))
            },
            text = { Text(stringResource(R.string.update_text, found.version)) },
            confirmButton = {
                DialogConfirm(onClick = {
                    context.openOrLog(
                        Intent(Intent.ACTION_VIEW, Uri.parse(found.url)),
                        "release page"
                    )
                    vm.dismissUpdate()
                }) { Text(stringResource(R.string.update_download)) }
            },
            dismissButton = {
                DialogDismiss(onClick = vm::dismissUpdate) {
                    Text(stringResource(R.string.update_later))
                }
            }
        )
    }
    detailsTrack?.let { listed ->
        val track = state.current(listed)
        SourceDetailsSheet(track.quality.orEmpty(), track, vm) {
            detailsTrack =
                null
        }
    }
    state.video?.let { video -> VideoPlayerOverlay(video, state.settings.offline, vm::closeVideo) }
    state.credits?.let { credits ->
        CreditsSheet(credits, onClose = vm::dismissCredits, onPerson = { person ->
            vm.dismissCredits()
            openRelease(Release(person.id, person.name, "", type = ReleaseType.ARTIST))
        })
    }
    addToPlaylist?.let { track ->
        AddToPlaylistSheet(track, state, vm, onNew = {
            newPlaylistTrack = track
            addToPlaylist =
                null
            newPlaylist = true
        }) { addToPlaylist = null }
    }
    if (newPlaylist) {
        NewPlaylistDialog(
            accountAvailable =
                state.signedIn && !state.settings.offline && newPlaylistTrack?.isFile != true,
            onCreate = { name, home ->
                vm.createPlaylist(name, home, newPlaylistTrack)
                newPlaylist =
                    false
                newPlaylistTrack = null
            },
            onClose = {
                newPlaylist = false
                newPlaylistTrack = null
            }
        )
    }
    if (addSongs) {
        state.detail?.let { release ->
            AddSongsSheet(release, state, vm) {
                addSongs =
                    false
            }
        }
    }
    if (editPlaylist) {
        state.detail?.let { release ->
            AppDialog(
                onDismissRequest = {
                    editPlaylist =
                        false
                },
                title = { Text(stringResource(R.string.playlist_edit)) },
                text = {
                    Column {
                        OutlinedTextField(playlistTitle, {
                            playlistTitle = it
                        }, label = { Text(stringResource(R.string.field_name)) }, singleLine = true)
                        TextButton(onClick = {
                            editPlaylist = false
                            deletePlaylist = true
                        }) {
                            Text(
                                stringResource(R.string.playlist_delete),
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                },
                confirmButton = {
                    DialogConfirm(enabled = playlistTitle.isNotBlank(), onClick = {
                        vm.renamePlaylist(release, playlistTitle)
                        editPlaylist =
                            false
                        playlistTitle = ""
                    }) { Text(stringResource(R.string.action_save)) }
                },
                dismissButton = {
                    DialogDismiss(onClick = {
                        editPlaylist = false
                    }) { Text(stringResource(R.string.action_cancel)) }
                }
            )
        }
    }
    if (deletePlaylist) {
        state.detail?.let { release ->
            AppDialog(
                onDismissRequest = {
                    deletePlaylist =
                        false
                },
                title = { Text(stringResource(R.string.playlist_delete_title, release.title)) },
                text = { Text(stringResource(R.string.playlist_delete_text)) },
                confirmButton = {
                    DialogConfirm(destructive = true, onClick = {
                        vm.deletePlaylist(release)
                        deletePlaylist =
                            false
                    }) { Text(stringResource(R.string.action_delete)) }
                },
                dismissButton = {
                    DialogDismiss(onClick = {
                        deletePlaylist = false
                    }) { Text(stringResource(R.string.action_cancel)) }
                }
            )
        }
    }
    if (confirmStop) {
        AppDialog(
            onDismissRequest = {
                confirmStop = false
            },
            title = {
                Text(stringResource(R.string.player_stop_title))
            },
            text = { Text(stringResource(R.string.player_stop_text)) },
            confirmButton = {
                DialogConfirm(destructive = true, onClick = {
                    vm.stopPlayback()
                    nowPlaying =
                        false
                    confirmStop = false
                }) { Text(stringResource(R.string.player_stop_confirm)) }
            },
            dismissButton = {
                DialogDismiss(onClick = {
                    confirmStop = false
                }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
    removeTrack?.let { track ->
        AppDialog(
            onDismissRequest = {
                removeTrack = null
            },
            title = { Text(stringResource(R.string.track_remove_title)) },
            text = {
                Text(
                    if (track.isFile) {
                        stringResource(R.string.track_remove_local_text)
                    } else {
                        stringResource(R.string.track_remove_download_text)
                    }
                )
            },
            confirmButton = {
                DialogConfirm(destructive = true, onClick = {
                    vm.removeLocal(track)
                    removeTrack =
                        null
                }) { Text(stringResource(R.string.action_remove)) }
            },
            dismissButton = {
                DialogDismiss(onClick = {
                    removeTrack = null
                }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
}
