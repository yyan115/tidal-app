package io.github.yyan115.opentune.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.Settings
import kotlinx.coroutines.launch

/**
 * The preview is drawn at this size and scaled to the room that the sheet has, so that no theme
 * needs scrolling.
 */
private val PreviewWidth = 300.dp
private val PreviewHeight = 500.dp

/**
 * Lets the listener browse the themes. Each card is a small copy of the real interface in that
 * theme, drawn with the real components. A theme applies to the whole app when the listener taps
 * its button, and the page itself changes with it. The back arrow of the top bar leaves the page.
 */
@Composable
fun AppearancePage(
    settings: Settings,
    onChange: (Settings) -> Unit,
    onPreview: (String?) -> Unit = {}
) {
    val ids = listOf(SYSTEM_THEME) + appThemes.map { it.id }
    val systemDark = isSystemInDarkTheme()
    val pager =
        rememberPagerState(initialPage = ids.indexOf(settings.theme).coerceAtLeast(0)) { ids.size }
    val shown = ids[pager.currentPage]
    val inUse = settings.theme == shown
    // The whole app shows the theme that the listener swipes to. It stays only after Use, and
    // closing the picker brings back the saved theme.
    LaunchedEffect(shown, settings.theme) { onPreview(shown.takeIf { it != settings.theme }) }
    DisposableEffect(Unit) { onDispose { onPreview(null) } }
    run {
        val theme = themeFor(shown, systemDark)
        val name = stringResource(
            if (shown == SYSTEM_THEME) {
                R.string.theme_system
            } else {
                theme.nameRes
            }
        )
        Column(Modifier.fillMaxSize()) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val scale = ((maxHeight - 8.dp) / PreviewHeight).coerceIn(.3f, 1f)
                val width = PreviewWidth * scale
                HorizontalPager(
                    pager,
                    Modifier.fillMaxSize().testTag("theme-pager"),
                    contentPadding = PaddingValues(
                        horizontal = ((maxWidth - width) / 2).coerceAtLeast(0.dp)
                    ),
                    pageSpacing = 12.dp,
                    verticalAlignment = Alignment.CenterVertically
                ) { page ->
                    Box(
                        Modifier.size(width, PreviewHeight * scale),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(Modifier.requiredSize(PreviewWidth, PreviewHeight).scale(scale)) {
                            // The preview is a picture of a fixed size. It shows the screen with
                            // text of the usual size, so that nothing of it is cut off.
                            val density = Density(LocalDensity.current.density, fontScale = 1f)
                            CompositionLocalProvider(LocalDensity provides density) {
                                ThemePreview(
                                    ids[page],
                                    systemDark,
                                    selected = settings.theme == ids[page]
                                )
                            }
                        }
                    }
                }
            }
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    name,
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center
                )
            }
            TuneButton(
                onClick = { onChange(settings.copy(theme = shown)) },
                enabled = !inUse,
                modifier = Modifier.fillMaxWidth().padding(
                    horizontal = 24.dp
                ).padding(bottom = 12.dp).heightIn(min = 48.dp).testTag("theme-apply")
            ) {
                if (inUse) {
                    Icon(OpenTuneIcons.Check, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    stringResource(
                        if (inUse) R.string.appearance_in_use else R.string.appearance_use,
                        name
                    )
                )
            }
        }
    }
}

private val SampleTracks = listOf(
    Track("preview:night-walk", "Night Walk", "Harbour Lights", "Late Hours", durationMs = 186_000),
    Track("preview:slow-tide", "Slow Tide", "Maren Vale", "Salt and Glass", durationMs = 175_000)
)

/**
 * A picture of the interface in one theme. It uses the real components and does not react to taps.
 */
@Composable
private fun ThemePreview(id: String, systemDark: Boolean, selected: Boolean) {
    val theme = themeFor(id, systemDark)
    val name = stringResource(if (id == SYSTEM_THEME) R.string.theme_system else theme.nameRes)
    OpenTuneTheme(id) {
        val scheme = MaterialTheme.colorScheme
        Surface(
            Modifier.fillMaxSize().clearAndSetSemantics { contentDescription = name },
            color = scheme.background,
            contentColor = scheme.onBackground,
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(
                if (selected) 2.dp else 1.dp,
                if (selected) scheme.primary else scheme.outlineVariant
            )
        ) {
            // The sample is a picture inside a card and not a screen, so the bars of the system
            // take no room in it. Without this, its navigation bar keeps room for the buttons of
            // the system and its labels are cut off on a phone with three buttons.
            Box(Modifier.consumeWindowInsets(WindowInsets.systemBars)) {
                Column(Modifier.fillMaxSize().padding(top = 18.dp)) {
                    Text(
                        stringResource(R.string.nav_home),
                        Modifier.padding(horizontal = 20.dp),
                        style = AppFonts.title(40, 46)
                    )
                    SectionTitle(
                        stringResource(R.string.home_recently_played),
                        stringResource(R.string.action_view_all),
                        arrow = true
                    )
                    TrackRow(SampleTracks[0], true, {}, {}, swipeToQueue = false)
                    TrackRow(SampleTracks[1], false, {}, {}, swipeToQueue = false)
                    TrackListActions(onPlay = {
                    }, onShuffle = {
                    }, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
                    Spacer(Modifier.weight(1f))
                    MiniPlayer(
                        PlaybackState(
                            queue = SampleTracks,
                            index = 0,
                            playing = true,
                            duration = 186_000,
                            nextIndex = 1
                        ),
                        remember { mutableStateOf(64_000L) },
                        {},
                        {},
                        {}
                    )
                    OpenTuneNavigation(
                        listOf(
                            Destination.Home,
                            Destination.Search,
                            Destination.Library,
                            Destination.Device
                        ),
                        Destination.Home
                    ) {
                    }
                }
                // The preview shows the interface and does not use it, so it takes every tap.
                Box(
                    Modifier.matchParentSize().clickable(
                        indication = null,
                        interactionSource = null
                    ) {
                    }
                )
            }
        }
    }
}
