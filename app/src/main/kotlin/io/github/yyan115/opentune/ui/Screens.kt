package io.github.yyan115.opentune.ui

import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.BuildConfig
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.AppVersion
import io.github.yyan115.opentune.core.AudioQuality
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.isDevicePlaylist
import io.github.yyan115.opentune.core.label
import io.github.yyan115.opentune.data.openOrLog
import io.github.yyan115.opentune.downloadErrorText

@Composable
fun ConnectCard(onLogin: () -> Unit) {
    OutlinedCard(
        onClick = onLogin,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)
    ) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(OpenTuneIcons.Waves, null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(
                    stringResource(R.string.action_connect_tidal),
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    stringResource(R.string.connect_card_text),
                    Modifier.padding(top = 3.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(OpenTuneIcons.ChevronRight, null)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@UnstableApi
@Composable
fun SearchScreen(state: AppState, vm: MainViewModel, onLogin: () -> Unit, onMenu: (Track) -> Unit) {
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val filters = rememberLazyListState()
    LaunchedEffect(filter) { filters.animateScrollToItem(filter) }
    val keyboard = LocalSoftwareKeyboardController.current
    val query = state.searchQuery
    val pages: PagesViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val entries by pages.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val searchLabel = stringResource(R.string.nav_search)
    val tabTitles = listOf(
        R.string.search_tab_top,
        R.string.label_tracks,
        R.string.label_albums,
        R.string.label_artists,
        R.string.label_playlists,
        R.string.label_videos
    ).map {
        stringResource(it)
    }
    val context = PageContext(state, vm, pages, scope, onMenu, searchLabel)
    val online = state.signedIn && !state.settings.offline
    LaunchedEffect(online) { if (online) pages.load(PageRoute.Explore) }
    val local = remember(state.local, query) {
        if (query.isBlank()) {
            emptyList()
        } else {
            state.local.filter {
                it.title.contains(query, true) || it.artist.contains(query, true) ||
                    it.album.contains(query, true)
            }
        }
    }
    val result = state.search
    val songs = (local + if (state.settings.offline) emptyList() else result.tracks).distinctBy(
        Track::id
    )
    val open: (
        Release
    ) -> Unit = { release ->
        vm.rememberSearch(query)
        keyboard?.hide()
        vm.open(release)
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { Spacer(Modifier.height(12.dp)) }
        item {
            OutlinedTextField(
                query, vm::search, Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                placeholder = {
                    Text(stringResource(R.string.search_hint))
                }, leadingIcon = { Icon(OpenTuneIcons.Search, null) },
                trailingIcon = {
                    if (query.isNotBlank()) {
                        IconButton(onClick = {
                            vm.search("")
                        }) { Icon(OpenTuneIcons.Close, stringResource(R.string.search_clear)) }
                    }
                },
                singleLine = true, shape = MaterialTheme.shapes.large,
                keyboardOptions = KeyboardOptions(
                    imeAction = ImeAction.Search
                ),
                keyboardActions = KeyboardActions(onSearch = {
                    keyboard?.hide()
                    vm.rememberSearch(query)
                })
            )
        }
        if (query.isBlank()) {
            if (state.recentSearches.isNotEmpty()) {
                item {
                    SectionTitle(
                        stringResource(R.string.search_recent),
                        stringResource(R.string.action_clear),
                        onAction = vm::clearSearches
                    )
                }
                item {
                    FlowRow(
                        Modifier.padding(horizontal = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        state.recentSearches.forEach { LinkPill(it) { vm.search(it) } }
                    }
                }
            }
            val explore = entries[PageRoute.Explore.key]?.page
            if (online &&
                explore != null
            ) {
                pageContent(
                    explore,
                    entries.getValue(PageRoute.Explore.key),
                    PageRoute.Explore.key,
                    context,
                    viewAll = false
                )
            } else if (state.recentSearches.isEmpty()) {
                item {
                    EmptyState(
                        OpenTuneIcons.Search,
                        stringResource(R.string.search_empty_title),
                        stringResource(
                            if (state.signedIn &&
                                !state.settings.offline
                            ) {
                                R.string.search_prompt_tidal
                            } else {
                                R.string.search_prompt_local
                            }
                        )
                    )
                }
            }
            if (!state.signedIn && !state.settings.offline) item { ConnectCard(onLogin) }
        } else {
            item {
                LazyRow(
                    state = filters,
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(tabTitles) { index, label ->
                        FilterTab(filter == index, {
                            filter =
                                index
                        }, label)
                    }
                }
            }
            if (state.searching) {
                item {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 24.dp))
                }
            }
            state.searchError?.let { error -> item { ErrorCard(error, vm::retrySearch) } }
            val play: (
                Track
            ) -> Unit = { track ->
                keyboard?.hide()
                vm.rememberSearch(query)
                vm.play(songs, songs.indexOf(track), searchLabel)
            }
            when (filter) {
                0 -> {
                    result.topRelease?.let { top ->
                        item(key = "top-hit") {
                            UpperLabel(
                                stringResource(R.string.search_top_result),
                                Modifier.padding(horizontal = 24.dp, vertical = 4.dp)
                            )
                            ReleaseRow(top) { open(top) }
                        }
                    }
                    result.topTrack?.let { top ->
                        item(key = "top-track") {
                            UpperLabel(
                                stringResource(R.string.search_top_result),
                                Modifier.padding(horizontal = 24.dp, vertical = 4.dp)
                            )
                            TrackRow(top, state.playback.track?.id == top.id, onPlay = {
                                play(top)
                            }, onMenu = { onMenu(top) })
                        }
                    }
                    if (songs.isNotEmpty()) {
                        item {
                            SectionTitle(
                                tabTitles[1],
                                if (songs.size >
                                    5
                                ) {
                                    stringResource(R.string.action_view_all)
                                } else {
                                    null
                                },
                                arrow = true
                            ) {
                                filter =
                                    1
                            }
                        }
                        items(songs.take(5), key = { "top:${it.id}" }) { track ->
                            TrackRow(
                                track,
                                state.playback.track?.id == track.id,
                                onPlay = {
                                    play(track)
                                },
                                onMenu = { onMenu(track) }
                            )
                        }
                    }
                    listOf(
                        tabTitles[2] to result.albums,
                        tabTitles[3] to result.artists,
                        tabTitles[4] to result.playlists,
                        tabTitles[5] to result.videos
                    ).forEachIndexed {
                            position,
                            (title, list)
                        ->
                        if (list.isNotEmpty()) {
                            item(key = "top-$position") {
                                Column {
                                    SectionTitle(
                                        title,
                                        stringResource(R.string.action_view_all),
                                        arrow = true
                                    ) {
                                        filter =
                                            position + 2
                                    }
                                    LazyRow(
                                        contentPadding = PaddingValues(horizontal = 20.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        itemsIndexed(list.take(12), key = { index, release ->
                                            "${release.type}:${release.id}:$index"
                                        }) { _, release -> PageCard(release) { open(release) } }
                                    }
                                }
                            }
                        }
                    }
                    if (songs.isEmpty() && result.albums.isEmpty() && result.artists.isEmpty() &&
                        result.playlists.isEmpty() &&
                        result.videos.isEmpty() &&
                        !state.searching &&
                        state.searchError == null
                    ) {
                        item {
                            EmptyState(
                                OpenTuneIcons.SearchOff,
                                stringResource(R.string.search_none),
                                if (!state.signedIn) {
                                    stringResource(R.string.search_limited)
                                } else {
                                    stringResource(R.string.search_try_title)
                                },
                                if (!state.signedIn) {
                                    stringResource(R.string.action_connect_tidal)
                                } else {
                                    null
                                },
                                onLogin
                            )
                        }
                    }
                }

                1 -> {
                    items(songs, key = Track::id) { track ->
                        TrackRow(
                            track,
                            state.playback.track?.id == track.id,
                            onPlay = {
                                play(track)
                            },
                            onMenu = { onMenu(track) }
                        )
                    }
                    if (songs.isEmpty() && !state.searching &&
                        state.searchError == null
                    ) {
                        item {
                            EmptyState(
                                OpenTuneIcons.SearchOff,
                                stringResource(R.string.search_no_tracks),
                                if (!state.signedIn) {
                                    stringResource(R.string.search_limited)
                                } else {
                                    stringResource(R.string.search_try_title)
                                },
                                if (!state.signedIn) {
                                    stringResource(R.string.action_connect_tidal)
                                } else {
                                    null
                                },
                                onLogin
                            )
                        }
                    }
                }

                else -> {
                    val releases = if (state.settings.offline) {
                        emptyList()
                    } else {
                        when (filter) {
                            2 -> result.albums
                            3 -> result.artists
                            4 -> result.playlists
                            else -> result.videos
                        }
                    }
                    items(releases, key = {
                        "${it.type}:${it.id}"
                    }) { release -> ReleaseRow(release) { open(release) } }
                    if (releases.isEmpty() && !state.searching &&
                        state.searchError == null
                    ) {
                        item {
                            EmptyState(
                                OpenTuneIcons.SearchOff,
                                stringResource(R.string.search_no_results),
                                if (!state.signedIn) {
                                    stringResource(R.string.search_connect)
                                } else {
                                    stringResource(R.string.search_try_other)
                                },
                                if (!state.signedIn) {
                                    stringResource(R.string.action_connect_tidal)
                                } else {
                                    null
                                },
                                onLogin
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ReleaseRow(release: Release, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().opens(
            accessTo(release, onClick)
        ).padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Artwork(
            release.artwork,
            null,
            Modifier.size(60.dp).then(
                if (release.type ==
                    ReleaseType.ARTIST
                ) {
                    Modifier.clip(androidx.compose.foundation.shape.CircleShape)
                } else {
                    Modifier
                }
            )
        )
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            TaggedTitle(
                release.title,
                release.explicit,
                release.ai,
                MaterialTheme.typography.bodyLarge,
                maxLines = 2
            )
            Text(
                release.artist.ifBlank {
                    release.subtitle
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Icon(OpenTuneIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun LazyListScope.releaseGrid(
    releases: List<Release>,
    columns: Int,
    onOpen: (Release) -> Unit
) {
    items(releases.chunked(columns), key = { row -> row.joinToString(":") { it.id } }) { row ->
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            row.forEach { release ->
                Column(
                    Modifier.weight(1f).opens(
                        accessTo(release) {
                            onOpen(release)
                        }
                    ).padding(bottom = 6.dp)
                ) {
                    Artwork(release.artwork, null, Modifier.fillMaxWidth().aspectRatio(1f))
                    TaggedTitle(
                        release.title,
                        release.explicit,
                        release.ai,
                        MaterialTheme.typography.titleSmall,
                        Modifier.padding(top = 10.dp),
                        maxLines = 2
                    )
                    Text(
                        release.artist.ifBlank {
                            release.subtitle
                        },
                        Modifier.padding(top = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

private val FolderStackSaver = Saver<List<Pair<String, String>>, List<String>>(save = { stack ->
    stack.flatMap { listOf(it.first, it.second) }
}, restore = { saved ->
    saved.chunked(2).map {
        it[0] to
            it[1]
    }
})

private enum class LibrarySort(@androidx.annotation.StringRes val label: Int) {
    Recent(R.string.sort_recent),
    Title(R.string.sort_title),
    Artist(R.string.sort_artist)
}

@UnstableApi
@Composable
fun LibraryScreen(
    state: AppState,
    vm: MainViewModel,
    onLogin: () -> Unit,
    onNewPlaylist: () -> Unit,
    onMenu: (Track) -> Unit,
    filter: Int,
    onFilter: (Int) -> Unit
) {
    val columns = if (LocalDensity.current.fontScale > 1.3f) 1 else 2
    val filters = rememberLazyListState()
    LaunchedEffect(filter) { filters.animateScrollToItem(filter) }
    var sort by rememberSaveable { mutableStateOf(LibrarySort.Recent) }
    var text by rememberSaveable { mutableStateOf("") }
    var sortMenu by remember { mutableStateOf(false) }
    val pages: PagesViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val entries by pages.state.collectAsStateWithLifecycle()
    val libraryTabs = listOf(
        R.string.label_tracks,
        R.string.label_albums,
        R.string.label_artists,
        R.string.label_playlists,
        R.string.library_mixes
    ).map {
        stringResource(it)
    }
    // The player names the list that plays. The tab is named like the tabs beside it.
    val savedTracks = stringResource(R.string.library_saved_tracks)
    val mixes = remember { PageRoute.path("pages/my_collection_my_mixes") }
    val scope = rememberCoroutineScope()
    val context = PageContext(state, vm, pages, scope, onMenu, libraryTabs[4])
    LaunchedEffect(filter, state.signedIn, state.settings.offline) {
        if (filter == 4 &&
            state.signedIn &&
            !state.settings.offline
        ) {
            pages.load(mixes)
        }
    }
    val online = state.signedIn && !state.settings.offline
    var folderStack by rememberSaveable(stateSaver = FolderStackSaver) {
        mutableStateOf(emptyList<Pair<String, String>>())
    }
    val openFolder = folderStack.lastOrNull()
    var newFolder by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Release?>(null) }
    var deleting by remember { mutableStateOf<Release?>(null) }
    var moving by remember { mutableStateOf<Release?>(null) }
    LaunchedEffect(filter, openFolder?.first, state.signedIn) {
        if (filter == 3 &&
            state.signedIn
        ) {
            vm.loadFolder(openFolder?.first ?: TidalClient.ROOT_FOLDER)
        }
    }
    androidx.activity.compose.BackHandler(enabled = filter == 3 && openFolder != null) {
        folderStack =
            folderStack.dropLast(1)
    }
    if (newFolder) {
        NameDialog(
            stringResource(R.string.folder_new),
            "",
            stringResource(R.string.action_create),
            vm::createFolder
        ) {
            newFolder =
                false
        }
    }
    renaming?.let { folder ->
        NameDialog(
            stringResource(R.string.folder_rename),
            folder.title,
            stringResource(R.string.action_save),
            {
                vm.renameFolder(folder, it)
            }
        ) {
            renaming =
                null
        }
    }
    moving?.let { playlist ->
        MoveToFolderDialog(playlist, state.folders[TidalClient.ROOT_FOLDER].orEmpty(), {
            vm.moveToFolder(playlist, it)
        }) {
            moving =
                null
        }
    }
    deleting?.let { folder ->
        AppDialog(
            onDismissRequest = {
                deleting = null
            },
            title = { Text(stringResource(R.string.folder_delete_title, folder.title)) },
            text = { Text(stringResource(R.string.folder_delete_text)) },
            confirmButton = {
                DialogConfirm(destructive = true, onClick = {
                    vm.deleteFolder(folder)
                    deleting =
                        null
                    if (openFolder?.first ==
                        folder.id
                    ) {
                        folderStack = emptyList()
                    }
                }) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = {
                DialogDismiss(onClick = {
                    deleting = null
                }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
    fun matches(vararg fields: String) =
        text.isBlank() || fields.any { it.contains(text.trim(), ignoreCase = true) }
    fun <T> List<T>.ordered(title: (T) -> String, artist: (T) -> String): List<T> = when (sort) {
        LibrarySort.Recent -> this

        LibrarySort.Title -> sortedBy { title(it).lowercase() }

        LibrarySort.Artist -> sortedWith(
            compareBy({
                artist(it).lowercase()
            }, { title(it).lowercase() })
        )
    }
    // A pull down refreshes the library, as it does on Home. The same sync runs when the app starts and when the network returns.
    // The refresh is also an action of the list for screen readers and switch access, which cannot pull.
    val refresh = {
        if (online) {
            vm.sync()
            if (filter == 4) pages.load(mixes, force = true)
        }
    }
    val refreshLabel = stringResource(R.string.library_refresh)
    val list = rememberLazyListState()
    // The bubble of the scrollbar names the part of the list by what the list is sorted by: the letter of a title or an artist, or the month a
    // song was saved. A list in the order of TIDAL, such as albums, has no such parts.
    val savedById = remember(state.favorites) { state.favorites.associateBy(Track::id) }
    val albumsById = remember(state.albums) { state.albums.associateBy(Release::id) }
    val titlesByKey =
        remember(state.artists, state.playlists, state.localPlaylists, state.folders) {
            state.artists.associate { "artist:${it.id}" to it.title } +
                (
                    state.playlists + state.folders.values.flatten() +
                        state.localPlaylists.map(::deviceRelease)
                    ).associate {
                    "${it.type}:${it.id}" to
                        it.title
                }
        }
    fun partOf(key: Any): String? = when (filter) {
        0 -> savedById[key]?.let { track ->
            when (sort) {
                LibrarySort.Recent -> ListPosition.month(track.addedAt)
                LibrarySort.Title -> ListPosition.letter(track.title)
                LibrarySort.Artist -> ListPosition.letter(track.artist)
            }
        }

        1 -> albumsById[key.toString().substringBefore(':')]?.let { album ->
            when (sort) {
                LibrarySort.Recent -> null
                LibrarySort.Title -> ListPosition.letter(album.title)
                LibrarySort.Artist -> ListPosition.letter(album.artist)
            }
        }

        2, 3 -> titlesByKey[key]?.let(ListPosition::letter)

        else -> null
    }
    PullToRefreshBox(
        isRefreshing = state.syncing,
        onRefresh = refresh,
        modifier = Modifier.fillMaxSize().semantics {
            customActions =
                listOf(
                    CustomAccessibilityAction(refreshLabel) {
                        refresh()
                        true
                    }
                )
        }
    ) {
        FastScroller(list, Modifier.align(Alignment.TopEnd).zIndex(1f), ::partOf)
        LazyColumn(
            Modifier.fillMaxSize().testTag("library-list"),
            state = list,
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            item { Spacer(Modifier.height(8.dp)) }
            item {
                LazyRow(
                    modifier = Modifier.testTag("library-filters"),
                    state = filters,
                    contentPadding = PaddingValues(horizontal = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(libraryTabs) { index, label ->
                        FilterTab(filter == index, { onFilter(index) }, label)
                    }
                }
            }
            state.error?.let { item { ErrorCard(it, vm::sync) } }
            if (filter in 0..2) {
                item(key = "tools") {
                    // The sort button stands in the column of the settings button above it and of the menu buttons of the rows below it.
                    Row(
                        Modifier.fillMaxWidth().padding(
                            start = 24.dp,
                            end = 8.dp,
                            top = 8.dp,
                            bottom = 8.dp
                        ),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            text,
                            {
                                text = it
                            },
                            Modifier.weight(1f),
                            singleLine = true,
                            placeholder = {
                                Text(stringResource(R.string.library_filter))
                            },
                            leadingIcon = {
                                Icon(OpenTuneIcons.Search, null, Modifier.size(18.dp))
                            },
                            shape = MaterialTheme.shapes.large,
                            trailingIcon = {
                                if (text.isNotEmpty()) {
                                    IconButton(onClick = {
                                        text = ""
                                    }) {
                                        Icon(
                                            OpenTuneIcons.Close,
                                            stringResource(R.string.library_filter_clear),
                                            Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        )
                        if (filter != 2) {
                            Box {
                                IconButton(onClick = {
                                    sortMenu = true
                                }) {
                                    Icon(
                                        OpenTuneIcons.Sort,
                                        stringResource(
                                            R.string.library_sort_by,
                                            stringResource(sort.label)
                                        )
                                    )
                                }
                                DropdownMenu(sortMenu, { sortMenu = false }) {
                                    LibrarySort.entries.forEach { option ->
                                        DropdownMenuItem(
                                            text = {
                                                Text(stringResource(option.label))
                                            },
                                            onClick = {
                                                sort =
                                                    option
                                                sortMenu = false
                                            },
                                            trailingIcon = {
                                                if (sort ==
                                                    option
                                                ) {
                                                    Icon(
                                                        OpenTuneIcons.Check,
                                                        null,
                                                        Modifier.size(18.dp)
                                                    )
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            when (filter) {
                0 -> {
                    val all = if (state.settings.offline) {
                        state.favorites.filter(Track::onDevice)
                    } else {
                        state.favorites
                    }
                    val tracks = all.filter {
                        matches(it.title, it.artist, it.album)
                    }.ordered({ it.title }, { it.artist })
                    // Download fetches the songs of the list that are not on the device, so a search narrows it. A download of more than ten songs asks first.
                    item(key = "saved-actions") {
                        TrackListTitle(tracks.size, onShuffle = {
                            vm.playTracks(tracks, shuffle = true, source = savedTracks)
                        }) {
                            if (state.signedIn &&
                                !state.settings.offline
                            ) {
                                DownloadAllButton(
                                    tracks = {
                                        tracks
                                    },
                                    onDownload = vm::downloadAll,
                                    onTitle = true,
                                    enabled = io.github.yyan115.opentune.data.BulkDownload.pending(
                                        tracks,
                                        state.settings.allowAiContent
                                    ).isNotEmpty()
                                )
                            }
                        }
                    }
                    items(tracks, key = Track::id) { track ->
                        TrackRow(
                            track,
                            state.playback.track?.id == track.id,
                            {
                                vm.play(tracks, tracks.indexOf(track), savedTracks)
                            },
                            { onMenu(track) }
                        )
                    }
                    if (tracks.isEmpty() &&
                        !state.syncing
                    ) {
                        item {
                            EmptyState(
                                OpenTuneIcons.FavoriteBorder,
                                if (text.isBlank()) {
                                    stringResource(R.string.library_no_saved)
                                } else {
                                    stringResource(R.string.library_no_matches)
                                },
                                if (text.isBlank()) {
                                    stringResource(R.string.library_no_saved_text)
                                } else {
                                    stringResource(R.string.library_try_filter)
                                },
                                if (state.signedIn ||
                                    text.isNotBlank()
                                ) {
                                    null
                                } else {
                                    stringResource(R.string.action_connect_tidal)
                                },
                                onLogin
                            )
                        }
                    }
                }

                1 -> {
                    val albums = state.albums.filter {
                        matches(it.title, it.artist)
                    }.ordered({ it.title }, { it.artist })
                    releaseGrid(albums, columns, vm::open)
                    if (albums.isEmpty() &&
                        !state.syncing
                    ) {
                        item {
                            EmptyState(
                                OpenTuneIcons.Album,
                                if (text.isBlank()) {
                                    stringResource(R.string.library_no_albums)
                                } else {
                                    stringResource(R.string.library_no_matches)
                                },
                                if (text.isBlank()) {
                                    stringResource(R.string.library_no_albums_text)
                                } else {
                                    stringResource(R.string.library_try_filter)
                                },
                                if (!state.signedIn &&
                                    text.isBlank()
                                ) {
                                    stringResource(R.string.action_connect_tidal)
                                } else {
                                    null
                                },
                                onLogin
                            )
                        }
                    }
                }

                2 -> {
                    val artists = state.artists.filter {
                        matches(it.title)
                    }.sortedBy { it.title.lowercase() }
                    items(artists, key = { "artist:${it.id}" }) { ReleaseRow(it) { vm.open(it) } }
                    if (artists.isEmpty() &&
                        !state.syncing
                    ) {
                        item {
                            EmptyState(
                                OpenTuneIcons.Person,
                                if (text.isBlank()) {
                                    stringResource(R.string.library_no_artists)
                                } else {
                                    stringResource(R.string.library_no_matches)
                                },
                                if (text.isBlank()) {
                                    stringResource(R.string.library_no_artists_text)
                                } else {
                                    stringResource(R.string.library_try_filter)
                                },
                                if (!state.signedIn &&
                                    text.isBlank()
                                ) {
                                    stringResource(R.string.action_connect_tidal)
                                } else {
                                    null
                                },
                                onLogin
                            )
                        }
                    }
                }

                3 -> {
                    val folderId = openFolder?.first ?: TidalClient.ROOT_FOLDER
                    val listing =
                        state.folders[folderId]
                            ?: if (openFolder == null) state.playlists else emptyList()
                    // Playlists made on the device sit among the playlists of the account, in one list. They carry the Local mark.
                    val listed = (
                        listing +
                            if (openFolder ==
                                null
                            ) {
                                state.localPlaylists.map(::deviceRelease)
                            } else {
                                emptyList()
                            }
                        )
                        .sortedWith(
                            compareBy({
                                it.type != ReleaseType.FOLDER
                            }, { it.title.lowercase() })
                        )
                    item(key = "playlist-actions") {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            TuneOutlinedButton(
                                onClick = onNewPlaylist,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(OpenTuneIcons.Add, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    stringResource(R.string.playlist_new),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (online &&
                                openFolder == null
                            ) {
                                TuneOutlinedButton(onClick = {
                                    newFolder = true
                                }, modifier = Modifier.weight(1f)) {
                                    Icon(OpenTuneIcons.Folder, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        stringResource(R.string.folder_new),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                    if (openFolder != null) {
                        item(key = "folder-back") {
                            TextButton(onClick = {
                                folderStack = folderStack.dropLast(1)
                            }, modifier = Modifier.padding(horizontal = 16.dp)) {
                                Icon(OpenTuneIcons.ArrowBack, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    openFolder.second,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    items(listed, key = { "${it.type}:${it.id}" }) { entry ->
                        when {
                            entry.type == ReleaseType.FOLDER -> FolderRow(entry, onOpen = {
                                folderStack =
                                    folderStack + (entry.id to entry.title)
                            }, onRename = { renaming = entry }, onDelete = {
                                deleting =
                                    entry
                            })

                            entry.isDevicePlaylist -> PlaylistListRow(entry) { vm.open(entry) }

                            else -> PlaylistRow(entry, canMove = online, onMove = {
                                moving = entry
                            }) { vm.open(entry) }
                        }
                    }
                    if (listed.isEmpty()) {
                        item(key = "playlists-empty") {
                            if (openFolder !=
                                null
                            ) {
                                Text(
                                    stringResource(R.string.folder_empty),
                                    Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                EmptyState(
                                    OpenTuneIcons.PlaylistPlay,
                                    stringResource(R.string.playlist_none),
                                    stringResource(R.string.playlist_empty_text),
                                    stringResource(R.string.playlist_new),
                                    onNewPlaylist
                                )
                            }
                        }
                    }
                }

                4 -> {
                    val entry = entries[mixes.key]
                    val page = entry?.page
                    if (page != null) {
                        pageContent(page, entry, mixes.key, context, viewAll = true)
                    } else {
                        item(key = "mixes-state") {
                            when {
                                !state.signedIn -> EmptyState(
                                    OpenTuneIcons.Waves,
                                    stringResource(R.string.mixes_none),
                                    stringResource(R.string.mixes_connect),
                                    stringResource(R.string.action_connect_tidal),
                                    onLogin
                                )

                                state.settings.offline -> EmptyState(
                                    OpenTuneIcons.CloudOff,
                                    stringResource(R.string.mixes_offline),
                                    stringResource(R.string.mixes_offline_text)
                                )

                                entry?.error != null -> ErrorCard(entry.error) {
                                    pages.load(mixes, force = true)
                                }

                                else -> Box(
                                    Modifier.fillMaxWidth().padding(32.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Spinner(Modifier.size(24.dp), strokeWidth = 1.5.dp)
                                }
                            }
                        }
                    }
                }

                else -> Unit
            }
        }
    }
}

@UnstableApi
@Composable
fun DetailScreen(
    state: AppState,
    vm: MainViewModel,
    onMenu: (Track, Int) -> Unit,
    onAddSongs: () -> Unit = {}
) {
    val release = state.detail ?: return
    val largeText = LocalDensity.current.fontScale > 1.3f
    val editable = vm.canEdit(release)
    val list = rememberLazyListState()
    // A playlist keeps the order that its owner gave it, so the bubble of the scrollbar names the place of a song in it.
    Box(Modifier.fillMaxSize()) {
        FastScroller(list, Modifier.align(Alignment.TopEnd).zIndex(1f)) { key ->
            key.toString().takeIf {
                ':' in
                    it
            }?.substringBefore(':')?.toIntOrNull()?.let { "${it + 1}" }
        }
        LazyColumn(
            Modifier.fillMaxSize().testTag("detail-list"),
            state = list,
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            // The top of the page keeps the width of a phone on a wide screen, so that its title stays under the cover and its buttons do not
            // span the screen. The songs below use the whole width.
            item {
                Column(
                    Modifier.fillMaxWidth().wrapContentWidth().widthIn(
                        max = MAX_CONTENT_WIDTH
                    ).fillMaxWidth().padding(
                        horizontal = 24.dp,
                        vertical = 12.dp
                    ).testTag("detail-header"),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val size = if (largeText) 120.dp else 248.dp
                    if (release.isDevicePlaylist &&
                        release.artwork == null
                    ) {
                        Surface(
                            Modifier.size(size),
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceContainerLow
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    OpenTuneIcons.PlaylistPlay,
                                    null,
                                    Modifier.size(size / 4),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    } else {
                        Artwork(release.artwork, null, Modifier.size(size))
                    }
                    TaggedTitle(
                        release.title,
                        release.explicit,
                        release.ai && !release.isDevicePlaylist,
                        MaterialTheme.typography.headlineLarge,
                        Modifier.padding(top = 22.dp).fillMaxWidth()
                    )
                    if (release.isDevicePlaylist) {
                        Row(
                            Modifier.padding(top = 8.dp).fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            LocalBadge(Modifier.padding(end = 8.dp))
                            Text(
                                pluralStringResource(
                                    R.plurals.track_count,
                                    state.detailTracks.size,
                                    state.detailTracks.size
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        Text(
                            release.artist,
                            Modifier.padding(top = 6.dp).fillMaxWidth(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TrackListActions(
                        onPlay = {
                            vm.play(state.detailTracks, 0, release.title)
                        },
                        onShuffle = {
                            vm.playTracks(
                                state.detailTracks,
                                shuffle = true,
                                source = release.title
                            )
                        },
                        modifier = Modifier.padding(top = 20.dp),
                        enabled = state.detailTracks.isNotEmpty()
                    ) {
                        DownloadAllButton(
                            tracks = { state.detailTracks },
                            onDownload = vm::downloadAll,
                            enabled = io.github.yyan115.opentune.data.BulkDownload.pending(
                                state.detailTracks,
                                state.settings.allowAiContent
                            ).isNotEmpty()
                        )
                    }
                    if (editable) {
                        TuneOutlinedButton(
                            onClick = onAddSongs,
                            modifier = Modifier.fillMaxWidth().padding(
                                top = 10.dp
                            ).testTag("add-songs")
                        ) {
                            Icon(OpenTuneIcons.Add, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.playlist_add_songs))
                        }
                    }
                }
            }
            if (state.detailLoading) {
                item {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(24.dp))
                }
            }
            state.error?.let { item { ErrorCard(it) { vm.open(release) } } }
            // Every row has its place in the list. The songs of a playlist or a mix come from many albums, so each shows its cover as well.
            val covers = release.type != ReleaseType.ALBUM
            itemsIndexed(state.detailTracks, key = { index, track ->
                "$index:${track.id}"
            }) { index, track ->
                TrackRow(
                    track,
                    state.playback.track?.id == track.id,
                    {
                        vm.play(state.detailTracks, index, release.title)
                    },
                    { onMenu(track, index) },
                    index,
                    cover = covers
                )
            }
            if (!state.detailLoading && state.detailTracks.isEmpty() &&
                state.error == null
            ) {
                item {
                    EmptyState(
                        OpenTuneIcons.PlaylistPlay,
                        stringResource(R.string.detail_no_tracks),
                        stringResource(R.string.detail_no_tracks_text)
                    )
                }
            }
            if (state.detailAlbums.isNotEmpty()) {
                item {
                    SectionTitle(stringResource(R.string.label_albums))
                }
            }
            items(state.detailAlbums, key = Release::id) { ReleaseRow(it) { vm.open(it) } }
        }
    }
}

/** Opens the TIDAL sign-in in the browser. The answer returns to the app through its address, and a failure shows as a message. */
@UnstableApi
fun startLogin(context: android.content.Context, vm: MainViewModel) {
    try {
        val pending = vm.beginBrowserLogin()
        CustomTabsIntent.Builder().setShowTitle(
            true
        ).setShareState(
            CustomTabsIntent.SHARE_STATE_OFF
        ).build().launchUrl(context, Uri.parse(pending.authorizationUrl))
    } catch (error: Exception) {
        vm.app.debugLog.fault(
            io.github.yyan115.opentune.data.Fault.SIGN_IN_FAILED,
            "browser not opened",
            error
        )
        vm.notify(context.getString(R.string.login_no_browser))
    }
}

/** The first Android version on which the visualizer was checked to receive the audio of the player. */
const val VISUALIZER_API = 30

@UnstableApi
@Composable
fun SettingsScreen(
    state: AppState,
    vm: MainViewModel,
    onLogin: () -> Unit,
    onOpenPage: (SettingsPage) -> Unit
) {
    val context = LocalContext.current
    var quality by remember { mutableStateOf(false) }
    var mobile by remember { mutableStateOf(false) }
    var signOut by remember { mutableStateOf(false) }
    var normalization by remember { mutableStateOf(false) }
    var equalizer by remember { mutableStateOf(false) }
    var scrobbling by remember { mutableStateOf(false) }
    var clearHistory by remember { mutableStateOf(false) }
    var mobileDataWarning by remember { mutableStateOf(false) }
    var playedWarning by remember { mutableStateOf(false) }
    var changeFolder by remember { mutableStateOf(false) }
    var bitPerfectWarning by remember { mutableStateOf(false) }
    // What the listener tried to open while bit-perfect output excludes it.
    var blockedByBitPerfect by remember { mutableStateOf<ChangesAudio?>(null) }
    val backup = androidx.activity.compose.rememberLauncherForActivityResult(
        CreateDocumentAtRoot("application/json")
    ) { uri ->
        uri?.let(vm::exportBackup)
    }
    val restore = androidx.activity.compose.rememberLauncherForActivityResult(
        OpenDocumentAtRoot()
    ) { uri ->
        uri?.let(vm::importBackup)
    }
    val downloadFolder = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        uri?.let(vm::setDownloadFolder)
    }
    val settings = state.settings
    LazyColumn(
        Modifier.fillMaxSize().testTag("settings-list"),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        item { SectionTitle(stringResource(R.string.settings_account)) }
        item {
            SettingRow(
                OpenTuneIcons.AccountCircle,
                if (state.signedIn) {
                    stringResource(R.string.settings_connected)
                } else {
                    stringResource(R.string.action_connect_tidal)
                },
                if (state.signedIn) null else stringResource(R.string.connect_card_text),
                onClick = if (state.signedIn) ({ signOut = true }) else onLogin,
                trailing = {
                    Icon(
                        if (state.signedIn) {
                            OpenTuneIcons.CheckCircle
                        } else {
                            OpenTuneIcons.ChevronRight
                        },
                        null
                    )
                }
            )
        }
        // These settings change how TIDAL is streamed and downloaded, so they appear once an account is connected.
        if (state.signedIn) {
            item { SectionTitle(stringResource(R.string.settings_tidal)) }
            item {
                SettingRow(
                    OpenTuneIcons.Wifi,
                    stringResource(R.string.settings_quality_wifi),
                    stringResource(settings.quality.labelRes()),
                    {
                        quality =
                            true
                    }
                )
            }
            item {
                SettingRow(
                    OpenTuneIcons.SignalCellularAlt,
                    stringResource(R.string.settings_quality_mobile),
                    stringResource(settings.mobileQuality.labelRes()),
                    {
                        mobile =
                            true
                    }
                )
            }
            item {
                SwitchRow(
                    OpenTuneIcons.Radio,
                    stringResource(R.string.settings_autoplay),
                    settings.autoplay,
                    { value ->
                        vm.settings { it.copy(autoplay = value) }
                    },
                    stringResource(R.string.settings_autoplay_text)
                )
            }
            item {
                SwitchRow(
                    OpenTuneIcons.AiTag,
                    stringResource(R.string.settings_allow_ai),
                    settings.allowAiContent,
                    { value ->
                        vm.settings { it.copy(allowAiContent = value) }
                    }
                )
            }
            item {
                SettingRow(
                    OpenTuneIcons.GraphicEq,
                    stringResource(R.string.normalization_title),
                    stringResource(
                        when (settings.normalization) {
                            "track" -> R.string.normalization_track
                            "album" -> R.string.normalization_album
                            else -> R.string.settings_off
                        }
                    ),
                    {
                        if (settings.usesBitPerfect()) {
                            blockedByBitPerfect =
                                ChangesAudio.NORMALIZATION
                        } else {
                            normalization = true
                        }
                    },
                    unavailable = if (settings.usesBitPerfect()) {
                        stringResource(R.string.bitperfect_incompatible)
                    } else {
                        null
                    }
                )
            }
            item {
                SwitchRow(
                    OpenTuneIcons.CloudOff,
                    stringResource(R.string.status_offline),
                    settings.offline,
                    { value ->
                        vm.settings { it.copy(offline = value) }
                    }
                )
            }
            item {
                SwitchRow(
                    OpenTuneIcons.SignalCellularAlt,
                    stringResource(R.string.settings_mobile_downloads),
                    !settings.downloadOnWifi,
                    { value ->
                        if (value) {
                            mobileDataWarning = true
                        } else {
                            vm.settings {
                                it.copy(downloadOnWifi = true)
                            }
                        }
                    }
                )
            }
            // A plain row, like the Theme row. A tap asks first, so that nobody changes where downloads go by accident.
            item {
                SettingRow(
                    OpenTuneIcons.Folder,
                    stringResource(R.string.settings_download_folder),
                    io.github.yyan115.opentune.data.DownloadFolder.summary(
                        settings.downloadFolder,
                        stringResource(R.string.volume_internal),
                        stringResource(R.string.volume_card),
                        stringResource(R.string.setup_folder_chosen)
                    ),
                    { changeFolder = true }
                )
            }
        }
        item { SectionTitle(stringResource(R.string.settings_general)) }
        item {
            SettingRow(
                OpenTuneIcons.Contrast,
                stringResource(R.string.settings_theme),
                stringResource(
                    if (settings.theme ==
                        SYSTEM_THEME
                    ) {
                        R.string.theme_system
                    } else {
                        themeFor(settings.theme, false).nameRes
                    }
                ),
                {
                    onOpenPage(SettingsPage.Appearance)
                },
                trailing = { Icon(OpenTuneIcons.ChevronRight, null) }
            )
        }
        if (hasOptionalPermissions()) {
            item {
                SettingRow(
                    OpenTuneIcons.Lock,
                    stringResource(R.string.setup_title),
                    stringResource(R.string.settings_permissions_text),
                    onClick = {
                        onOpenPage(SettingsPage.Permissions)
                    },
                    trailing = { Icon(OpenTuneIcons.ChevronRight, null) }
                )
            }
        }
        item {
            SwitchRow(
                OpenTuneIcons.Refresh,
                stringResource(R.string.settings_updates),
                settings.checkUpdates,
                { value ->
                    vm.settings { it.copy(checkUpdates = value) }
                },
                stringResource(R.string.settings_updates_text)
            )
        }
        item { SectionTitle(stringResource(R.string.settings_data)) }
        item {
            SettingRow(OpenTuneIcons.LibraryMusic, stringResource(R.string.stats_title), onClick = {
                onOpenPage(SettingsPage.Statistics)
            }, trailing = { Icon(OpenTuneIcons.ChevronRight, null) })
        }
        item {
            SettingRow(
                OpenTuneIcons.SaveAlt,
                stringResource(R.string.settings_backup),
                stringResource(R.string.settings_backup_text),
                {
                    backup.launch("opentune-backup.json")
                }
            )
        }
        item {
            SettingRow(OpenTuneIcons.Refresh, stringResource(R.string.settings_restore), onClick = {
                restore.launch(arrayOf("application/json", "*/*"))
            })
        }
        item {
            SettingRow(
                OpenTuneIcons.RemoveCircleOutline,
                stringResource(R.string.settings_clear_history),
                stringResource(R.string.settings_clear_history_text),
                {
                    clearHistory =
                        true
                }
            )
        }
        item { SectionTitle(stringResource(R.string.settings_experimental)) }
        item {
            Text(
                stringResource(R.string.settings_experimental_text),
                Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        item {
            SettingRow(
                OpenTuneIcons.Shuffle,
                stringResource(R.string.settings_repeats),
                if (settings.avoidRepeatMinutes == 0) {
                    stringResource(R.string.settings_off)
                } else {
                    repeatWindowText(settings.avoidRepeatMinutes)
                },
                {
                    onOpenPage(SettingsPage.Repeats)
                },
                trailing = { Icon(OpenTuneIcons.ChevronRight, null) }
            )
        }
        item {
            SettingRow(
                OpenTuneIcons.Equalizer,
                stringResource(R.string.eq_title),
                stringResource(
                    if (settings.equalizer) R.string.settings_on else R.string.settings_off
                ),
                {
                    if (settings.usesBitPerfect()) {
                        blockedByBitPerfect = ChangesAudio.EQUALIZER
                    } else {
                        equalizer =
                            true
                    }
                },
                unavailable = if (settings.usesBitPerfect()) {
                    stringResource(R.string.bitperfect_incompatible)
                } else {
                    null
                }
            )
        }
        item {
            SettingRow(
                OpenTuneIcons.Lyrics,
                stringResource(R.string.scrobble_title),
                if (settings.scrobble) {
                    stringResource(
                        R.string.settings_scrobble_on,
                        settings.scrobbleServer.removePrefix("https://")
                    )
                } else {
                    stringResource(R.string.settings_off)
                },
                {
                    scrobbling =
                        true
                }
            )
        }
        if (android.os.Build.VERSION.SDK_INT >=
            VISUALIZER_API
        ) {
            item {
                SwitchRow(
                    OpenTuneIcons.GraphicEq,
                    stringResource(R.string.settings_visualizer),
                    settings.visualizer,
                    { value ->
                        vm.settings { it.copy(visualizer = value) }
                    },
                    stringResource(R.string.settings_visualizer_text)
                )
            }
        }
        if (android.os.Build.VERSION.SDK_INT >=
            34
        ) {
            item {
                SwitchRow(
                    OpenTuneIcons.Waves,
                    stringResource(R.string.settings_bitperfect),
                    settings.bitPerfect,
                    { value ->
                        if (value &&
                            settings.changingAudio().isNotEmpty()
                        ) {
                            bitPerfectWarning = true
                        } else {
                            vm.settings { it.copy(bitPerfect = value) }
                        }
                    },
                    stringResource(R.string.settings_bitperfect_text)
                )
            }
        }
        if (state.signedIn) {
            // One rule decides what downloads, so turning one switch on turns the other off.
            item {
                SwitchRow(
                    OpenTuneIcons.DownloadDone,
                    stringResource(R.string.settings_download_saved),
                    settings.downloadSaved,
                    { value ->
                        vm.settings { it.withDownloadSaved(value) }
                    },
                    stringResource(R.string.settings_download_saved_text)
                )
            }
            item {
                SwitchRow(
                    OpenTuneIcons.Download,
                    stringResource(R.string.settings_download_played),
                    settings.downloadPlayed,
                    { value ->
                        if (value) {
                            playedWarning = true
                        } else {
                            vm.settings {
                                it.withDownloadPlayed(false)
                            }
                        }
                    },
                    stringResource(R.string.settings_download_played_text)
                )
            }
        }
        item { SectionTitle(stringResource(R.string.settings_about)) }
        item {
            SettingRow(
                OpenTuneIcons.Info,
                stringResource(R.string.settings_version),
                if (AppVersion.isPrerelease(BuildConfig.VERSION_NAME)) {
                    stringResource(
                        R.string.settings_version_prerelease,
                        BuildConfig.VERSION_NAME
                    )
                } else {
                    BuildConfig.VERSION_NAME
                }
            )
        }
        item {
            SettingRow(
                OpenTuneIcons.Code,
                stringResource(R.string.settings_source),
                "github.com/yyan115/tidal-app",
                {
                    context.openOrLog(
                        Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse("https://github.com/yyan115/tidal-app")
                        ),
                        "source code page"
                    )
                }
            )
        }
        item {
            SettingRow(
                OpenTuneIcons.PrivacyTip,
                stringResource(R.string.settings_privacy),
                stringResource(R.string.settings_privacy_text)
            )
        }
        item {
            SettingRow(OpenTuneIcons.Log, stringResource(R.string.debug_log), onClick = {
                onOpenPage(SettingsPage.DebugLog)
            }, trailing = { Icon(OpenTuneIcons.ChevronRight, null) })
        }
        item {
            SettingRow(
                OpenTuneIcons.Description,
                stringResource(R.string.settings_licenses),
                onClick = {
                    onOpenPage(SettingsPage.Licenses)
                },
                trailing = { Icon(OpenTuneIcons.ChevronRight, null) }
            )
        }
    }
    if (normalization) {
        NormalizationDialog(settings.normalization, { value ->
            vm.settings { it.copy(normalization = value) }
        }) {
            normalization =
                false
        }
    }
    if (equalizer) EqualizerSheet(settings, { next -> vm.settings { next } }) { equalizer = false }
    if (bitPerfectWarning) {
        TurnOnBitPerfectDialog(settings, onConfirm = {
            bitPerfectWarning = false
            vm.settings { it.withBitPerfect() }
        }, onCancel = {
            bitPerfectWarning =
                false
        })
    }
    blockedByBitPerfect?.let { wanted ->
        TurnOffBitPerfectDialog(wanted, onConfirm = {
            blockedByBitPerfect = null
            vm.settings { it.copy(bitPerfect = false) }
            if (wanted == ChangesAudio.EQUALIZER) equalizer = true else normalization = true
        }, onCancel = { blockedByBitPerfect = null })
    }
    if (scrobbling) ScrobbleDialog(settings, vm) { scrobbling = false }
    if (changeFolder) {
        AppDialog(
            onDismissRequest = {
                changeFolder = false
            },
            title = { Text(stringResource(R.string.settings_download_folder_change_title)) },
            text = { Text(stringResource(R.string.settings_download_folder_change_text)) },
            confirmButton = {
                DialogConfirm(onClick = {
                    changeFolder = false
                    downloadFolder.launch(StorageRoot.uri)
                }) { Text(stringResource(R.string.settings_download_folder_change)) }
            },
            dismissButton = {
                DialogDismiss(onClick = {
                    changeFolder = false
                }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
    if (playedWarning) {
        AppDialog(
            onDismissRequest = {
                playedWarning = false
            },
            title = { Text(stringResource(R.string.download_played_title)) },
            text = { Text(stringResource(R.string.download_played_text)) },
            confirmButton = {
                DialogConfirm(onClick = {
                    vm.settings { it.withDownloadPlayed(true) }
                    playedWarning =
                        false
                }) { Text(stringResource(R.string.download_played_enable)) }
            },
            dismissButton = {
                DialogDismiss(onClick = {
                    playedWarning = false
                }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
    if (mobileDataWarning) {
        AppDialog(
            onDismissRequest = {
                mobileDataWarning = false
            },
            title = { Text(stringResource(R.string.mobile_downloads_title)) },
            text = { Text(stringResource(R.string.mobile_downloads_text)) },
            confirmButton = {
                DialogConfirm(onClick = {
                    vm.settings { it.copy(downloadOnWifi = false) }
                    mobileDataWarning =
                        false
                }) { Text(stringResource(R.string.mobile_downloads_allow)) }
            },
            dismissButton = {
                DialogDismiss(onClick = {
                    mobileDataWarning = false
                }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
    if (clearHistory) {
        AppDialog(
            onDismissRequest = {
                clearHistory = false
            },
            title = { Text(stringResource(R.string.history_clear_title)) },
            text = { Text(stringResource(R.string.history_clear_text)) },
            confirmButton = {
                DialogConfirm(destructive = true, onClick = {
                    vm.clearListeningHistory()
                    clearHistory =
                        false
                }) { Text(stringResource(R.string.action_clear)) }
            },
            dismissButton = {
                DialogDismiss(onClick = {
                    clearHistory = false
                }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
    if (quality ||
        mobile
    ) {
        AppDialog(
            onDismissRequest = {
                quality = false
                mobile = false
            },
            title = {
                Text(
                    if (mobile) {
                        stringResource(R.string.settings_quality_mobile)
                    } else {
                        stringResource(R.string.settings_quality_wifi)
                    }
                )
            },
            text = {
                Column {
                    AudioQuality.entries.forEach { value ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                if (mobile) {
                                    vm.settings {
                                        it.copy(mobileQuality = value)
                                    }
                                } else {
                                    vm.settings { it.copy(quality = value) }
                                }
                                quality = false
                                mobile = false
                            }.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                if (mobile) {
                                    settings.mobileQuality == value
                                } else {
                                    settings.quality ==
                                        value
                                },
                                onClick = null
                            )
                            Text(
                                stringResource(value.labelRes()),
                                Modifier.padding(start = 12.dp),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            }
        )
    }
    if (signOut) {
        AppDialog(
            onDismissRequest = {
                signOut = false
            },
            title = {
                Text(stringResource(R.string.signout_title))
            },
            text = { Text(stringResource(R.string.signout_text)) },
            confirmButton = {
                DialogConfirm(destructive = true, onClick = {
                    vm.signOut()
                    signOut =
                        false
                }) { Text(stringResource(R.string.signout_confirm)) }
            },
            dismissButton = {
                DialogDismiss(onClick = {
                    signOut =
                        false
                }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
}
