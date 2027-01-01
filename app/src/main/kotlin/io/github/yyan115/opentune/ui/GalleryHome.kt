package io.github.yyan115.opentune.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.CarouselModule
import io.github.yyan115.opentune.core.PageData
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.Track

@UnstableApi
@Composable
fun ListenScreen(
    state: AppState,
    vm: MainViewModel,
    onImport: () -> Unit,
    onLogin: () -> Unit,
    onLibrary: (Int) -> Unit,
    onDevice: () -> Unit,
    onMenu: (Track) -> Unit,
    onPlayer: () -> Unit
) {
    val pages: PagesViewModel = viewModel()
    val entries by pages.state.collectAsStateWithLifecycle()
    val online = state.signedIn && !state.settings.offline
    val network = LocalNetworkEpoch.current
    LaunchedEffect(online, network) {
        if (online) {
            pages.load(PageRoute.ForYou)
            pages.load(PageRoute.Home)
        }
    }
    ListenContent(
        state,
        vm,
        pages,
        entries,
        onImport,
        onLogin,
        onLibrary,
        onDevice,
        onMenu,
        onPlayer
    )
}

/** Home with the two pages of TIDAL as [entries] holds them: while they load, loaded or failed. */
@UnstableApi
@Composable
fun ListenContent(
    state: AppState,
    vm: MainViewModel,
    pages: PagesViewModel,
    entries: Map<String, PageUi>,
    onImport: () -> Unit,
    onLogin: () -> Unit,
    onLibrary: (Int) -> Unit,
    onDevice: () -> Unit,
    onMenu: (Track) -> Unit,
    onPlayer: () -> Unit
) {
    fun available(track: Track) = track.onDevice || state.local.any { it.id == track.id }
    val recent = if (state.settings.offline) state.recent.filter(::available) else state.recent
    val current = state.playingTrack?.takeIf { !state.settings.offline || available(it) }
    // The card continues with the last track that may play. A track that TIDAL marks as
    // AI-generated is passed over while AI content is not allowed.
    val aiAllowed = LocalAiGate.current.allowed
    val hero = current
        ?: recent.firstOrNull { !io.github.yyan115.opentune.core.AiContent.blocked(it, aiAllowed) }
    fun playHero(track: Track) {
        val list = { vm.play(recent, track) }
        if (state.playback.known) list() else vm.continueListening(list)
    }
    fun openHero() {
        if (hero != null && current?.id != hero.id) playHero(hero)
        onPlayer()
    }
    val scope = rememberCoroutineScope()
    val context = PageContext(state, vm, pages, scope, onMenu, stringResource(R.string.nav_home))
    val mixesTitle = stringResource(R.string.home_mixes)
    val online = state.signedIn && !state.settings.offline
    val forYou = entries[PageRoute.ForYou.key]?.takeIf { online }
    val home = entries[PageRoute.Home.key]?.takeIf { online }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    // The parts of Home come one after another: the rows of the two pages of TIDAL, each from the
    // cache or from TIDAL, and the card of the last track once the played tracks are read. A list
    // keeps the row in view where it is when a row comes above it, so Home opened below its top. A
    // list that stands at its top stays at its top when rows come above. One that the listener has
    // scrolled stays where it is.
    val atTop by remember(list) {
        derivedStateOf { list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0 }
    }
    val keepTop = atTop && !list.isScrollInProgress
    SideEffect { if (keepTop) list.requestScrollToItem(0) }
    PullToRefreshBox(
        isRefreshing = (forYou?.loading == true || home?.loading == true) && forYou?.page != null,
        onRefresh = {
            if (online) {
                pages.load(PageRoute.ForYou, true, vm::notify)
                pages.load(PageRoute.Home, true, vm::notify)
                vm.sync()
            }
        },
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            Modifier.fillMaxSize().testTag("home-list"),
            state = list,
            contentPadding = PaddingValues(bottom = 28.dp)
        ) {
            if (hero != null) {
                item(key = "continue") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        UpperLabel(stringResource(R.string.home_continue), Modifier.weight(1f))
                        if (available(hero)) {
                            Icon(
                                OpenTuneIcons.DownloadDone,
                                stringResource(R.string.track_available_offline),
                                Modifier.size(15.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    val configuration = LocalConfiguration.current
                    val quality = state.playback.quality.takeIf { current?.id == hero.id }.orEmpty()
                    val pauses = current?.id == hero.id && state.playback.pauses
                    val buffering = current?.id == hero.id && state.playback.buffering
                    val toggle = {
                        if (current?.id == hero.id) {
                            vm.togglePlay()
                        } else {
                            playHero(hero)
                        }
                    }
                    // A phone held upright shows the cover across the screen. A wider space, such
                    // as a tablet, an open foldable, a phone on its side or a window beside another
                    // app, shows the cover beside the title, so that the cover does not fill the
                    // screen and Home shows more.
                    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val space = maxWidth.wholeDp()
                        if (space >= MEDIUM_WIDTH) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(24.dp)
                            ) {
                                // The cover takes at most a third of the height of the screen, so a
                                // phone on its side keeps room below it.
                                val coverWidth = minOf(
                                    space * 0.4f,
                                    360.dp,
                                    (configuration.screenHeightDp * 0.35f * 1.5f).dp
                                ).coerceAtLeast(160.dp)
                                ListeningArtwork(
                                    hero,
                                    quality,
                                    Modifier.width(coverWidth),
                                    1.5f,
                                    ::openHero
                                )
                                ListeningTitle(
                                    hero,
                                    pauses,
                                    buffering,
                                    Modifier.weight(1f),
                                    toggle
                                )
                            }
                        } else {
                            Column {
                                ListeningArtwork(
                                    hero,
                                    quality,
                                    Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                                    if (configuration.screenHeightDp < 700) 1.9f else 1.6f,
                                    ::openHero
                                )
                                ListeningTitle(
                                    hero,
                                    pauses,
                                    buffering,
                                    Modifier.fillMaxWidth().padding(
                                        horizontal = 24.dp,
                                        vertical = 14.dp
                                    ),
                                    toggle
                                )
                            }
                        }
                    }
                }
            } else {
                if (!state.signedIn && !state.settings.offline) {
                    item {
                        ConnectCard(onLogin)
                        TextButton(
                            onClick = onImport,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            Icon(OpenTuneIcons.Add, null, Modifier.size(17.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.home_import_files))
                        }
                    }
                }
                // "Nothing played yet" is for a listener without any played track. One whose last
                // tracks may not play has the list of them below.
                else if (state.settings.offline && state.library.listed && state.recent.isEmpty()) {
                    item {
                        EmptyState(
                            OpenTuneIcons.Album,
                            stringResource(R.string.home_empty_title),
                            stringResource(R.string.home_empty_text),
                            stringResource(R.string.action_import_audio),
                            onImport
                        )
                    }
                }
            }
            val none = hero == null && recent.isEmpty() && state.albums.isEmpty() &&
                state.local.isEmpty()
            val pagesOfTidal = listOf(forYou, home)
            val noRows = none && pagesOfTidal.all { it?.page?.modules.isNullOrEmpty() }
            // Each page of TIDAL that failed says so in its own place. Without any row Home says
            // it in the middle instead.
            val retry = { route: PageRoute -> { pages.load(route, true) } }
            homeRows(forYou, PageRoute.ForYou, mixesTitle, context, retry.takeIf { !noRows })
            if (state.albums.isNotEmpty()) {
                item {
                    SectionTitle(
                        stringResource(R.string.home_saved_albums),
                        stringResource(R.string.action_view_all),
                        arrow = true,
                        onAction = { onLibrary(1) }
                    )
                }
                item {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(state.albums.take(12), key = Release::id) { release ->
                            ReleaseCard(release) { vm.open(release) }
                        }
                    }
                }
            }
            val others = recent.filterNot { it.id == hero?.id }.take(4)
            if (others.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.home_recently_played)) }
                items(others, key = { "recent:${it.id}" }) { track ->
                    TrackRow(
                        track,
                        false,
                        { vm.play(recent, track) },
                        { onMenu(track) }
                    )
                }
            }
            homeRows(home, PageRoute.Home, mixesTitle, context, retry.takeIf { !noRows })
            val local = state.local.filterNot { it.id == hero?.id }.take(3)
            if (local.isNotEmpty()) {
                item {
                    SectionTitle(
                        stringResource(R.string.nav_device),
                        stringResource(R.string.action_view_all),
                        arrow = true,
                        onAction = onDevice
                    )
                }
                items(local, key = { "device:${it.id}" }) { track ->
                    TrackRow(
                        track,
                        false,
                        { vm.play(state.local, track) },
                        { onMenu(track) }
                    )
                }
            }
            if (hero != null && !state.signedIn && !state.settings.offline) {
                item {
                    Spacer(Modifier.height(16.dp))
                    ConnectCard(onLogin)
                }
            }
            // Offline mode lists what is on the device, and none of the played tracks may be there.
            if (state.settings.offline && none) {
                if (!state.library.listed) {
                    loadingItem()
                } else if (state.recent.isNotEmpty()) {
                    item(key = "none-on-the-device") {
                        ErrorCard(stringResource(R.string.page_error_offline))
                    }
                }
            }
            // Without any row Home says so, and while both pages load it shows the spinner.
            if (online && (noRows || pagesOfTidal.all { it?.page == null && it?.error == null })) {
                insteadOfRows(
                    statusOf(pagesOfTidal),
                    {
                        pages.load(PageRoute.ForYou, true)
                        pages.load(PageRoute.Home, true)
                    }
                ) {
                    EmptyState(
                        OpenTuneIcons.SearchOff,
                        stringResource(R.string.page_empty_title),
                        stringResource(R.string.page_empty_text)
                    )
                }
            }
        }
    }
}

/** The rows of one page of TIDAL, or why they are missing and a way to try again. */
@UnstableApi
private fun LazyListScope.homeRows(
    entry: PageUi?,
    route: PageRoute,
    mixesTitle: String,
    context: PageContext,
    retry: ((PageRoute) -> () -> Unit)?
) {
    entry?.page?.let {
        pageContent(it.tidied(mixesTitle), entry, route.key, context, viewAll = false)
    }
    val error = entry?.takeIf { it.page == null }?.error
    if (error != null && retry != null) {
        item(key = "failed:${route.key}") { ErrorCard(error, retry(route)) }
    }
}

/**
 * Merges adjacent carousels that share a title and renames TIDAL's generic section names.
 * The rename matches the English title. In other languages TIDAL's own translated title stays.
 */
private fun PageData.tidied(mixesTitle: String): PageData {
    val result = mutableListOf<io.github.yyan115.opentune.core.PageModule>()
    for (module in modules) {
        val previous = result.lastOrNull()
        if (module is CarouselModule && previous is CarouselModule &&
            previous.title == module.title && previous.layout == module.layout
        ) {
            result[result.lastIndex] = previous.copy(
                items = previous.items + module.items,
                total = previous.total + module.total
            )
        } else {
            result += module
        }
    }
    return copy(
        modules = result.map { module ->
            if (module is CarouselModule && module.title == "Custom mixes") {
                module.copy(title = mixesTitle)
            } else {
                module
            }
        }
    )
}

@Composable
private fun ListeningArtwork(
    track: Track,
    quality: String,
    modifier: Modifier,
    ratio: Float,
    onClick: () -> Unit
) {
    Box(modifier.testTag("continue-cover").clickable(onClick = onClick)) {
        TrackArtwork(
            track,
            stringResource(R.string.player_artwork, track.album.ifBlank { track.title }),
            Modifier.fillMaxWidth().aspectRatio(ratio)
        )
        if (quality.isNotBlank()) {
            Surface(
                Modifier.align(Alignment.TopStart).padding(12.dp),
                color = androidx.compose.ui.graphics.Color(0xE0121213),
                shape = RoundedCornerShape(3.dp)
            ) {
                val readout = SourceReadout.from(quality)
                Text(
                    listOfNotNull(
                        readout.codec.ifBlank { null },
                        readout.bitsText(),
                        readout.rateText()
                    ).joinToString(" · "),
                    Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    fontFamily = AppFonts.body,
                    fontSize = 9.sp,
                    lineHeight = 14.sp,
                    color = androidx.compose.ui.graphics.Color(0xFFF1EBDD)
                )
            }
        }
    }
}

@Composable
private fun ListeningTitle(
    track: Track,
    pauses: Boolean,
    buffering: Boolean,
    modifier: Modifier,
    onPlay: () -> Unit
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 14.dp)) {
            TaggedTitle(track.title, track.explicit, track.ai, AppFonts.title(36, 40), maxLines = 2)
            Text(
                track.artist,
                Modifier.padding(top = 5.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        PlayControl(pauses, buffering, size = 54.dp, onClick = onPlay)
    }
}

/**
 * The width from which Material counts a window as medium, such as a small tablet or an open
 * foldable.
 */
private val MEDIUM_WIDTH = 600.dp
