package io.github.yyan115.opentune.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.AlbumHeader
import io.github.yyan115.opentune.core.ArtistHeader
import io.github.yyan115.opentune.core.CarouselLayout
import io.github.yyan115.opentune.core.CarouselModule
import io.github.yyan115.opentune.core.LibraryList
import io.github.yyan115.opentune.core.LinksModule
import io.github.yyan115.opentune.core.MixHeader
import io.github.yyan115.opentune.core.PageData
import io.github.yyan115.opentune.core.PageModule
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.ReleaseType
import io.github.yyan115.opentune.core.TextModule
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.TrackListModule
import io.github.yyan115.opentune.core.takeWholeSigns
import io.github.yyan115.opentune.countString
import io.github.yyan115.opentune.data.BulkDownload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What a page needs from the rest of the app. */
@UnstableApi
class PageContext(
    val state: AppState,
    val vm: MainViewModel,
    val pages: PagesViewModel,
    val scope: CoroutineScope,
    val onMenu: (Track) -> Unit,
    val source: String = ""
)

/** The page of TIDAL that [route] names, which loads when it opens. */
@UnstableApi
@Composable
fun PageScreen(
    route: PageRoute,
    state: AppState,
    vm: MainViewModel,
    pages: PagesViewModel,
    onMenu: (Track) -> Unit
) {
    val entries by pages.state.collectAsStateWithLifecycle()
    // A page that did not load is asked for again when the connection returns.
    val network = LocalNetworkEpoch.current
    // A screen remembers this while it is on the stack, see KeptScreens.
    var shown by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(route.key, state.signedIn, state.settings.offline, network) {
        pages.load(route, opened = !shown)
        shown = true
    }
    PageScreenContent(route, entries[route.key] ?: PageUi(), state, vm, pages, onMenu)
}

/** The page of [route] as [entry] holds it: while it loads, loaded or failed. */
@OptIn(ExperimentalMaterial3Api::class)
@UnstableApi
@Composable
fun PageScreenContent(
    route: PageRoute,
    entry: PageUi,
    state: AppState,
    vm: MainViewModel,
    pages: PagesViewModel,
    onMenu: (Track) -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = remember(state, vm, pages, scope, onMenu, route.title) {
        PageContext(state, vm, pages, scope, onMenu, route.title)
    }
    val page = entry.page
    val list = rememberLazyListState()
    PullToRefreshBox(isRefreshing = entry.loading && page != null, onRefresh = {
        pages.load(route, force = true, vm::notify)
    }, modifier = Modifier.fillMaxSize()) {
        // A mix or a radio is one long list of songs, like a playlist, so its scrollbar names the
        // place of a song in the same way.
        if (page?.showsEverySong() == true) {
            FastScroller(list, Modifier.align(Alignment.TopEnd).zIndex(1f), ::placeOfSong)
        }
        LazyColumn(
            Modifier.fillMaxSize().testTag("page-list"),
            state = list,
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            if (page == null) {
                if (entry.error != null) {
                    item(key = "state") {
                        // In offline mode nothing is sent, so trying again cannot help.
                        val retry = { pages.load(route, force = true) }
                        ErrorCard(entry.error, retry.takeUnless { state.settings.offline })
                    }
                } else {
                    loadingItem()
                }
            } else {
                val headerless = page.modules.none(::isHeader)
                if (headerless) {
                    item(key = "title") {
                        Text(
                            page.title.ifBlank { route.title },
                            Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                            style = AppFonts.title(40, 46)
                        )
                    }
                }
                pageContent(
                    page,
                    entry,
                    route.key,
                    context,
                    viewAll = headerless && page.modules.size == 1
                )
                // A mix without songs has a header and nothing below it.
                if (page.modules.all(::isHeader)) {
                    item(key = "empty") {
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
}

private fun isHeader(module: PageModule) =
    module is ArtistHeader || module is AlbumHeader || module is MixHeader

/**
 * Adds the rows of a page. [viewAll] lists every item of the single module instead of a preview.
 */
@UnstableApi
fun LazyListScope.pageContent(
    page: PageData,
    entry: PageUi,
    routeKey: String,
    ctx: PageContext,
    viewAll: Boolean
) {
    val names = SectionNames(routeKey, page.modules.map { it.title })
    page.modules.forEachIndexed { index, module ->
        val key = "$routeKey:${module.id}:$index"
        when (module) {
            is ArtistHeader -> item(key = key) { ArtistHeaderRow(module, ctx, routeKey, page) }

            is AlbumHeader -> item(key = key) { AlbumHeaderRow(module, ctx, routeKey, page) }

            is MixHeader -> item(key = key) { MixHeaderRow(module, ctx, routeKey, page) }

            is TextModule -> item(key = key) {
                Text(
                    module.text,
                    Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            is LinksModule -> item(key = key) { LinksRow(module, ctx, names) }

            is CarouselModule -> carousel(module, entry, routeKey, ctx, key, viewAll, names)

            is TrackListModule -> trackList(
                module, entry, routeKey, ctx, key,
                viewAll || page.showsEverySong(), names, covers = !module.numbered,
                places = module.numbered || page.showsEverySong()
            )
        }
    }
}

@UnstableApi
private fun LazyListScope.carousel(
    module: CarouselModule,
    entry: PageUi,
    routeKey: String,
    ctx: PageContext,
    key: String,
    viewAll: Boolean,
    names: SectionNames
) {
    val items = module.items + entry.moreReleases[module.id].orEmpty()
    if (viewAll) {
        val columns = if (module.layout == CarouselLayout.VIDEOS) 1 else 2
        itemsIndexed(items.chunked(columns), key = { row, _ -> "$key:row$row" }) { _, row ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                row.forEach { release ->
                    PageCard(release, Modifier.weight(1f), fill = true) { ctx.vm.open(release) }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (module.dataPath != null && items.size < module.total) {
            item(key = "$key:more") { LoadMore(routeKey, module, entry, ctx) }
        }
    } else {
        item(key = key) {
            Column {
                val title = names.of(module.title)
                SectionTitle(
                    title,
                    module.showMore?.let { stringResource(R.string.action_view_all) },
                    arrow = true
                ) { module.showMore?.let { ctx.vm.openPage(PageRoute.path(it, title)) } }
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    itemsIndexed(items, key = { position, release ->
                        "${release.type}:${release.id}:$position"
                    }) { _, release -> PageCard(release) { ctx.vm.open(release) } }
                }
            }
        }
    }
}

/** The start of the key of a row that shows a song. Its place in the list follows. */
private const val SONG_ROW = "song:"

/**
 * The place of the song in its list that the row with [key] shows, or null when the row shows
 * something else.
 */
private fun placeOfSong(key: Any): String? = (key as? String)?.takeIf {
    it.startsWith(SONG_ROW)
}?.removePrefix(SONG_ROW)?.substringBefore(':')?.toIntOrNull()?.let { "${it + 1}" }

/**
 * The songs of a list. [places] gives each row its number in the list, and [covers] the cover of
 * its song.
 */
@UnstableApi
private fun LazyListScope.trackList(
    module: TrackListModule,
    entry: PageUi,
    routeKey: String,
    ctx: PageContext,
    key: String,
    viewAll: Boolean,
    names: SectionNames,
    covers: Boolean,
    places: Boolean
) {
    val tracks = module.tracks + entry.moreTracks[module.id].orEmpty()
    if (module.title.isNotBlank()) {
        item(key = "$key:title") {
            val title = names.of(module.title)
            SectionTitle(
                title,
                if (!viewAll && (module.showMore != null)) {
                    stringResource(R.string.action_view_all)
                } else {
                    null
                },
                arrow = true
            ) { module.showMore?.let { ctx.vm.openPage(PageRoute.path(it, title)) } }
        }
    }
    val shown = if (viewAll || module.numbered) tracks else tracks.take(PREVIEW_TRACKS)
    itemsIndexed(shown, key = { position, track ->
        "$SONG_ROW$position:$key:${track.id}"
    }) { position, track ->
        TrackRow(
            ctx.state.current(track),
            ctx.state.playback.track?.id == track.id,
            onPlay = { ctx.vm.play(tracks, position, ctx.source) },
            onMenu = { ctx.onMenu(track) },
            index = if (places) position else null,
            cover = covers
        )
    }
    if (viewAll && module.hasMore(tracks.size)) {
        item(key = "$key:more") { LoadMore(routeKey, module, entry, ctx) }
    }
}

@UnstableApi
@Composable
private fun LoadMore(routeKey: String, module: PageModule, entry: PageUi, ctx: PageContext) {
    val loading = module.id in entry.loadingMore
    TextButton(onClick = {
        ctx.pages.loadMore(routeKey, module, ctx.vm::notify)
    }, enabled = !loading, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        if (loading) {
            Spinner(Modifier.size(18.dp), strokeWidth = 1.5.dp)
        } else {
            Text(stringResource(R.string.action_load_more))
        }
    }
}

@UnstableApi
@Composable
private fun LinksRow(module: LinksModule, ctx: PageContext, names: SectionNames) {
    Column {
        if (module.title.isNotBlank()) SectionTitle(names.of(module.title))
        if (module.cloud) {
            FlowRow(
                Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                module.links.forEach { link ->
                    LinkPill(link.title) { ctx.vm.openPage(PageRoute.path(link.path, link.title)) }
                }
            }
        } else {
            module.links.forEach { link ->
                Row(
                    Modifier.fillMaxWidth().clickable {
                        ctx.vm.openPage(PageRoute.path(link.path, link.title))
                    }.padding(horizontal = 24.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        link.title,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Icon(
                        OpenTuneIcons.ChevronRight,
                        null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
fun LinkPill(label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Text(
            label,
            Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            fontFamily = AppFonts.body,
            fontSize = 12.sp,
            lineHeight = 16.sp
        )
    }
}

/** A release shown as a card. Artists are round and videos are wide. */
@Composable
fun PageCard(
    release: Release,
    modifier: Modifier = Modifier,
    fill: Boolean = false,
    onClick: () -> Unit
) {
    val video = release.type == ReleaseType.VIDEO
    val width = if (fill) Modifier else Modifier.width(if (video) 220.dp else 152.dp)
    Column(modifier.then(width).opens(accessTo(release, onClick)).padding(4.dp)) {
        Box {
            if (release.type == ReleaseType.ARTIST) {
                Artwork(
                    release.artwork,
                    null,
                    Modifier.fillMaxWidth().aspectRatio(1f).clip(CircleShape)
                )
            } else {
                Artwork(
                    release.artwork,
                    null,
                    Modifier.fillMaxWidth().aspectRatio(
                        if (video) {
                            16f / 9f
                        } else {
                            1f
                        }
                    )
                )
            }
            if (video) {
                Icon(
                    OpenTuneIcons.PlayArrow,
                    stringResource(R.string.video_play),
                    Modifier.align(Alignment.Center).size(36.dp).background(
                        androidx.compose.ui.graphics.Color(0x99000000),
                        CircleShape
                    ).padding(6.dp),
                    tint = androidx.compose.ui.graphics.Color.White
                )
            }
        }
        val round = release.type == ReleaseType.ARTIST
        TaggedTitle(
            release.title,
            release.explicit,
            release.ai,
            androidx.compose.material3.LocalTextStyle.current.merge(
                androidx.compose.ui.text.TextStyle(
                    fontFamily = AppFonts.body,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
            ),
            (if (round) Modifier.fillMaxWidth() else Modifier).padding(top = 10.dp),
            maxLines = 2,
            textAlign = if (round) androidx.compose.ui.text.style.TextAlign.Center else null
        )
        val detail = when (release.type) {
            ReleaseType.ARTIST -> ""

            ReleaseType.MIX -> release.subtitle

            ReleaseType.VIDEO -> listOf(
                release.artist,
                release.subtitle
            ).filter(String::isNotBlank).joinToString(" · ")

            else -> release.artist.ifBlank { release.subtitle }
        }
        if (detail.isNotBlank()) {
            Text(
                detail,
                Modifier.padding(top = 3.dp),
                fontFamily = AppFonts.body,
                fontSize = 10.sp,
                lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (release.type == ReleaseType.MIX) {
                    2
                } else {
                    1
                },
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun QualityBadges(tags: List<String>, modifier: Modifier = Modifier) {
    val labels = buildList {
        // Dolby Atmos mixes are not badged: TIDAL sends this client their stereo mix.
        if ("HIRES_LOSSLESS" in tags) {
            add(stringResource(R.string.badge_hires))
        } else if (stringResource(R.string.badge_lossless) in tags) {
            add(stringResource(R.string.badge_lossless))
        }
    }
    if (labels.isEmpty()) return
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        labels.forEach { label ->
            Text(
                label,
                Modifier.border(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant,
                    RoundedCornerShape(3.dp)
                ).padding(horizontal = 6.dp, vertical = 2.dp),
                fontFamily = AppFonts.body,
                fontSize = 9.sp,
                lineHeight = 12.sp,
                letterSpacing = 1.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ExpandableText(text: String, source: String, modifier: Modifier = Modifier) {
    if (text.isBlank()) return
    var expanded by rememberSaveable(text.hashCode()) { mutableStateOf(false) }
    // Whether the text ends early depends on its width and size, so the layout says it.
    var cut by remember(text) { mutableStateOf(false) }
    Column(modifier) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (expanded) Int.MAX_VALUE else 4,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) cut = it.hasVisualOverflow }
        )
        if (cut || expanded) {
            TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(0.dp)) {
                Text(
                    if (expanded) {
                        stringResource(R.string.text_show_less)
                    } else {
                        stringResource(R.string.text_read_more)
                    }
                )
            }
        }
        if (expanded && source.isNotBlank()) {
            Text(
                stringResource(R.string.page_source, source),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun firstTracks(page: PageData): TrackListModule? =
    page.modules.filterIsInstance<TrackListModule>().firstOrNull()

@UnstableApi
private fun playFromPage(ctx: PageContext, routeKey: String, page: PageData, shuffle: Boolean) {
    val module = firstTracks(page) ?: return
    // When not every song came, the ones that did play, and the message says why after that.
    var failed: String? = null
    // The rest of a long list is still asked for when the listener leaves the page.
    ctx.vm.listOnItsWay.whenLoaded({
        ctx.pages.allTracks(routeKey, module) { failed = it }
    }) {
        ctx.vm.playTracks(it, shuffle, ctx.source)
        failed?.let(ctx.vm::notify)
    }
}

/**
 * The songs of the list of [page] for its Download button, with what the library knows of them when
 * they are there. [cutShort] is told why a list ends before its end.
 */
@UnstableApi
private suspend fun PageContext.songsToDownload(
    routeKey: String,
    page: PageData,
    cutShort: (String) -> Unit
): List<Track> {
    val module = firstTracks(page) ?: return emptyList()
    val songs = pages.allTracks(routeKey, module, download = true, failed = cutShort)
    return vm.state.value.current(songs)
}

/**
 * Whether the Download button of [page] has something to do: a song of its list is not on the
 * device, or the page holds only the first songs of the list.
 */
@UnstableApi
@Composable
private fun PageContext.hasSongsToDownload(page: PageData): Boolean =
    remember(page, state.local, state.settings.allowAiContent) {
        val module = firstTracks(page)
        module != null && (
            module.tracks.size < module.total ||
                BulkDownload.pending(state.current(module.tracks), state.settings.allowAiContent)
                    .isNotEmpty()
            )
    }

@UnstableApi
@Composable
private fun ArtistHeaderRow(
    header: ArtistHeader,
    ctx: PageContext,
    routeKey: String,
    page: PageData
) {
    val following = ctx.state.artists.any { it.id == header.artist.id }
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) {
        Artwork(
            header.artist.artwork,
            header.artist.title,
            Modifier.fillMaxWidth().aspectRatio(1.35f)
        )
        Text(header.artist.title, Modifier.padding(top = 18.dp), style = AppFonts.title(42, 48))
        TrackListActions(
            onPlay = { ctx.vm.playArtistTopTracks(header.artist.id) },
            onShuffle = { ctx.vm.playArtistTopTracks(header.artist.id, shuffle = true) },
            modifier = Modifier.padding(top = 16.dp),
            shuffleLabel = stringResource(R.string.artist_shuffle)
        ) {
            TuneOutlinedButton(onClick = {
                ctx.vm.playArtistRadio(header.artist.id)
            }, modifier = Modifier.fillMaxHeight()) {
                Icon(OpenTuneIcons.Radio, stringResource(R.string.artist_radio))
            }
        }
        if (ctx.state.signedIn) {
            // Until the app has the list, it does not know whether the artist is followed.
            TuneOutlinedButton(
                onClick = { ctx.vm.toggleFollow(header.artist) },
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                enabled = LibraryList.Artists in ctx.state.library.known
            ) {
                Icon(
                    if (following) OpenTuneIcons.Check else OpenTuneIcons.Add,
                    null,
                    Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (following) {
                        stringResource(R.string.artist_following)
                    } else {
                        stringResource(R.string.artist_follow)
                    }
                )
            }
        }
        ExpandableText(header.bio, header.bioSource, Modifier.padding(top = 14.dp))
    }
}

@UnstableApi
@Composable
private fun AlbumHeaderRow(
    header: AlbumHeader,
    ctx: PageContext,
    routeKey: String,
    page: PageData
) {
    val saved = ctx.state.albums.any { it.id == header.album.id }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Artwork(header.album.artwork, header.album.title, Modifier.size(248.dp))
        TaggedTitle(
            header.album.title,
            header.album.explicit,
            header.album.ai,
            MaterialTheme.typography.headlineLarge,
            Modifier.padding(top = 20.dp).fillMaxWidth()
        )
        Text(
            header.artistName,
            Modifier.padding(top = 6.dp).fillMaxWidth().then(
                if (header.artistId.isNotBlank()) {
                    Modifier.clickable {
                        ctx.vm.open(
                            Release(
                                header.artistId,
                                header.artistName,
                                "",
                                type = ReleaseType.ARTIST
                            )
                        )
                    }
                } else {
                    Modifier
                }
            ),
            color = MaterialTheme.colorScheme.primary
        )
        val facts = listOfNotNull(
            header.releaseDate.takeWholeSigns(4).takeIf(String::isNotBlank),
            header.trackCount.takeIf {
                it > 0
            }?.let { countString(R.plurals.track_count, it, it) },
            header.durationMs.takeIf { it > 0 }?.let {
                stringResource(R.string.album_minutes, (it / 60_000).coerceAtLeast(1).toInt())
            }
        ).joinToString(" · ")
        if (facts.isNotBlank()) {
            Text(
                facts,
                Modifier.padding(top = 4.dp).fillMaxWidth(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        QualityBadges(header.tags, Modifier.fillMaxWidth().padding(top = 10.dp))
        TrackListActions(onPlay = { playFromPage(ctx, routeKey, page, false) }, onShuffle = {
            playFromPage(ctx, routeKey, page, true)
        }, modifier = Modifier.padding(top = 18.dp)) {
            DownloadAllButton(
                tracks = { ctx.songsToDownload(routeKey, page, it) },
                onDownload = ctx.vm::downloadAll,
                modifier = Modifier.fillMaxHeight(),
                enabled = ctx.hasSongsToDownload(page),
                keeper = ctx.vm.listDownloads,
                list = routeKey,
                name = header.album.title
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            if (ctx.state.signedIn) {
                TextButton(
                    onClick = { ctx.vm.favoriteAlbum(header.album) },
                    enabled = LibraryList.Albums in ctx.state.library.known
                ) {
                    Icon(
                        if (saved) OpenTuneIcons.Favorite else OpenTuneIcons.FavoriteBorder,
                        null,
                        Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (saved) {
                            stringResource(R.string.album_saved)
                        } else {
                            stringResource(R.string.album_save)
                        }
                    )
                }
            }
            TextButton(onClick = {
                ctx.vm.showCredits("album", header.album.id, header.album.title)
            }) {
                Icon(OpenTuneIcons.Info, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.album_credits))
            }
        }
        ExpandableText(
            header.review,
            header.reviewSource,
            Modifier.fillMaxWidth().padding(top = 6.dp)
        )
        if (header.copyright.isNotBlank()) {
            Text(
                header.copyright,
                Modifier.fillMaxWidth().padding(top = 8.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@UnstableApi
@Composable
private fun MixHeaderRow(header: MixHeader, ctx: PageContext, routeKey: String, page: PageData) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Artwork(header.mix.artwork, header.mix.title, Modifier.size(248.dp))
        Text(
            header.mix.title,
            Modifier.padding(top = 20.dp).fillMaxWidth(),
            style = MaterialTheme.typography.headlineLarge
        )
        if (header.subtitle.isNotBlank()) {
            Text(
                header.subtitle,
                Modifier.padding(top = 6.dp).fillMaxWidth(),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        // The buttons are dimmed when there is no song that they could play or download.
        val songs = firstTracks(page) != null
        TrackListActions(onPlay = { playFromPage(ctx, routeKey, page, false) }, onShuffle = {
            playFromPage(ctx, routeKey, page, true)
        }, modifier = Modifier.padding(top = 18.dp), enabled = songs) {
            DownloadAllButton(
                tracks = { ctx.songsToDownload(routeKey, page, it) },
                onDownload = ctx.vm::downloadAll,
                modifier = Modifier.fillMaxHeight(),
                enabled = ctx.hasSongsToDownload(page),
                keeper = ctx.vm.listDownloads,
                list = routeKey,
                name = header.mix.title
            )
        }
    }
}

private const val PREVIEW_TRACKS = 5

/**
 * The resource of the name that the app uses for a section of an artist page, or null when TIDAL's
 * own name stays. TIDAL names the sections of its pages, and two of its names on an artist page are
 * replaced by the names that the app and other music apps use. Other pages keep TIDAL's names,
 * because a featured list of an editorial page is not a list of albums by one artist. [pageTitles]
 * are the names of all sections of the page, so that a page that has a section named Albums already
 * does not get a second one.
 */
fun sectionTitleRes(title: String, routeKey: String, pageTitles: List<String>): Int? {
    if (!routeKey.startsWith("pages/artist")) return null
    return when (title.trim().lowercase()) {
        "featured albums" -> R.string.section_albums.takeIf {
            pageTitles.none { it.trim().equals("albums", ignoreCase = true) }
        }

        "related artists" -> R.string.section_similar_artists

        else -> null
    }
}

/** The names of the sections of one page, as the page shows them. */
class SectionNames(private val routeKey: String, private val pageTitles: List<String>) {
    @Composable fun of(title: String): String =
        sectionTitleRes(title, routeKey, pageTitles)?.let { stringResource(it) } ?: title
}
