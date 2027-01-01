package io.github.yyan115.opentune.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.countString
import io.github.yyan115.opentune.data.RepeatWindow
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow

/** The pages that open from the Settings list. Each one has its own title in the top bar. */
enum class SettingsPage(@StringRes val title: Int) {
    Repeats(R.string.settings_repeats),
    Statistics(R.string.stats_title),
    Appearance(R.string.settings_theme),
    Licenses(R.string.settings_licenses),
    Permissions(R.string.setup_title),
    DebugLog(R.string.debug_log),
    Apache(R.string.licenses_apache),
    Mozilla(R.string.licenses_mozilla),
    Inter(R.string.licenses_inter),
    Serif(R.string.licenses_serif),
    Space(R.string.licenses_space),
    Mono(R.string.licenses_mono);

    /** The page that the back button returns to, or null for the Settings list. */
    val parent: SettingsPage? get() = if (this in LicenceDocuments) Licenses else null
}

/** A window as text: the days, the hours and the minutes that it has, such as 1 day 12 hours. */
@Composable
fun repeatWindowText(minutes: Int): String {
    val parts = RepeatWindow.parts(minutes)
    return listOfNotNull(
        parts.days.takeIf { it > 0 }?.let { countString(R.plurals.window_days, it, it) },
        parts.hours.takeIf { it > 0 }?.let { countString(R.plurals.window_hours, it, it) },
        parts.minutes.takeIf {
            it > 0
        }?.let { countString(R.plurals.window_minutes, it, it) }
    ).joinToString(" ")
}

/** A span of time as days and hours, hours and minutes, or minutes. */
@Composable
fun durationText(milliseconds: Long): String {
    val minutes = (milliseconds.coerceAtLeast(0) / 60_000).toInt().coerceAtLeast(1)
    return when {
        minutes >= 24 * 60 -> stringResource(
            R.string.duration_days_hours,
            minutes / (24 * 60),
            minutes / 60 % 24
        )

        minutes >= 60 -> stringResource(R.string.stats_duration, minutes / 60, minutes % 60)

        else -> stringResource(R.string.duration_minutes, minutes)
    }
}

private const val SCROLL_TRIES = 30

/** Scrolls until the entry is in view. False when another scroll took over before that. */
@OptIn(ExperimentalFoundationApi::class)
private suspend fun BringIntoViewRequester.broughtIntoView(): Boolean = try {
    bringIntoView()
    true
} catch (cancelled: CancellationException) {
    //noinspection SilentCatch: a scroll that another one replaced is no failure, and the caller starts it again
    currentCoroutineContext().ensureActive()
    false
}

/**
 * Keeps an entry of a list in view as a whole. A list by itself keeps only the field with the focus
 * in view when the keyboard takes room from it, and not the line below the fields.
 *
 * Each layout that can move the entry out of view is recorded here, and the record stays until the
 * page has looked at where the entry is. The height of the keyboard would not do. The keyboard goes
 * and comes back when the next field takes the focus, and the list moves its entries down in
 * between. A page that looks after that finds the height that it knows already.
 */
@OptIn(ExperimentalFoundationApi::class)
private class EntryInView {
    private val requester = BringIntoViewRequester()
    private val layouts = Channel<Unit>(Channel.CONFLATED)
    private var room = 0

    /**
     * For the entry. It scrolls into view when it appears, because on a small screen it starts
     * below the options, and when its size changes, as it does for the line of an error.
     */
    val modifier =
        Modifier.bringIntoViewRequester(requester).onSizeChanged { layouts.trySend(Unit) }

    /**
     * For each new [height] of the list. A list that gets more room keeps what is in view, and
     * without a keyboard the list stays where the listener left it.
     */
    fun listResized(height: Int, keyboardOpen: Boolean) {
        if (keyboardOpen && height < room) layouts.trySend(Unit)
        room = height
    }

    /**
     * Looks at the entry after the recorded layouts. The keyboard can move for several frames, so
     * the scroll waits for two frames without a new record. A scroll that another one cancelled
     * starts again.
     */
    suspend fun keep() = layouts.receiveAsFlow().collectLatest {
        repeat(SCROLL_TRIES) {
            withFrameNanos { }
            withFrameNanos { }
            if (requester.broughtIntoView()) return@collectLatest
        }
    }
}

/**
 * The fields of a custom time window: days, hours and minutes. A valid time applies at once, and an
 * invalid one leaves the window as it was. The fields stand side by side, and one under the other
 * when the text is large.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CustomWindow(minutes: Int, onChange: (Int) -> Unit, modifier: Modifier = Modifier) {
    val start = RepeatWindow.parts(minutes)
    var days by rememberSaveable { mutableStateOf(start.days.toString()) }
    var hours by rememberSaveable { mutableStateOf(start.hours.toString()) }
    var mins by rememberSaveable { mutableStateOf(start.minutes.toString()) }
    fun total() = RepeatWindow.minutes(
        days.toIntOrNull() ?: 0,
        hours.toIntOrNull() ?: 0,
        mins.toIntOrNull() ?: 0
    )
    // Each wrong time says why. Letters cannot be typed, so these are the only ways to be wrong.
    val error = when {
        days.isBlank() && hours.isBlank() && mins.isBlank() -> R.string.repeats_error_empty

        total() != null -> null

        (days.toLongOrNull() ?: 0) * 1440 + (hours.toLongOrNull() ?: 0) * 60 +
            (mins.toLongOrNull() ?: 0) <= 0L -> R.string.repeats_error_zero

        else -> R.string.repeats_error_large
    }
    val valid = error == null

    @Composable fun Field(
        value: String,
        onValue: (String) -> Unit,
        @StringRes label: Int,
        tag: String,
        modifier: Modifier
    ) {
        OutlinedTextField(
            value,
            typing { input ->
                onValue(input.filter(Char::isDigit).take(5))
                total()?.let(onChange)
            },
            modifier.testTag(tag),
            label = { Text(stringResource(label), maxLines = 1) },
            singleLine = true,
            isError = !valid,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
        )
    }
    Column(
        modifier.fillMaxWidth().padding(start = 64.dp, end = 24.dp, top = 4.dp, bottom = 8.dp)
    ) {
        if (LocalDensity.current.fontScale > 1.3f) {
            Field(days, {
                days = it
            }, R.string.repeats_days, "repeats-days", Modifier.fillMaxWidth())
            Field(hours, {
                hours = it
            }, R.string.repeats_hours, "repeats-hours", Modifier.fillMaxWidth().padding(top = 8.dp))
            Field(
                mins,
                { mins = it },
                R.string.repeats_minutes,
                "repeats-minutes",
                Modifier.fillMaxWidth().padding(top = 8.dp)
            )
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(days, {
                    days = it
                }, R.string.repeats_days, "repeats-days", Modifier.weight(1f))
                Field(hours, {
                    hours = it
                }, R.string.repeats_hours, "repeats-hours", Modifier.weight(1f))
                Field(mins, {
                    mins = it
                }, R.string.repeats_minutes, "repeats-minutes", Modifier.weight(1f))
            }
        }
        if (error != null) {
            Text(
                stringResource(error),
                Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

/** The time window of the avoid-repeats setting, with the tracks that the library has for it. */
@UnstableApi
@Composable
fun AvoidRepeatsPage(state: AppState, vm: MainViewModel) {
    val minutes = state.settings.avoidRepeatMinutes
    val revision by vm.app.library.changes.collectAsStateWithLifecycle()
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000)
            value = System.currentTimeMillis()
        }
    }
    val excluded by produceState<List<MainViewModel.ExcludedTrack>?>(null, minutes, revision, now) {
        value = vm.excludedTracks(minutes)
    }
    AvoidRepeatsContent(
        state,
        excluded,
        now,
        onWindow = { window -> vm.settings { it.copy(avoidRepeatMinutes = window) } },
        onInclude = { vm.allowAgain(it) }
    )
}

/**
 * The time window of the avoid-repeats setting and the tracks that the window excludes at the time
 * [now]. Each of the [excluded] tracks shows when it played and how long it stays excluded, and can
 * be included at once. The list is null while it loads.
 */
@OptIn(ExperimentalMaterial3Api::class)
@UnstableApi
@Composable
fun AvoidRepeatsContent(
    state: AppState,
    excluded: List<MainViewModel.ExcludedTrack>?,
    now: Long,
    onWindow: (Int) -> Unit,
    onInclude: (Track) -> Unit
) {
    val minutes = state.settings.avoidRepeatMinutes
    // A window that is not one of the presets opens in the custom entry, and a preset opens as
    // itself.
    var custom by rememberSaveable {
        mutableStateOf(minutes > 0 && minutes !in RepeatWindow.presets)
    }
    val dateFormat =
        remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    val customEntry = remember { EntryInView() }
    val density = LocalDensity.current
    val keyboard = WindowInsets.ime
    // The list ends above the keyboard. The page already stands above the navigation bar, which the
    // height of the keyboard includes.
    androidx.compose.foundation.lazy.LazyColumn(
        Modifier.fillMaxSize().consumeWindowInsets(
            WindowInsets.navigationBars
        ).imePadding().onSizeChanged {
            customEntry.listResized(it.height, keyboard.getBottom(density) > 0)
        }.testTag("repeats-list"),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        item {
            Text(
                stringResource(
                    if (state.signedIn) {
                        R.string.settings_repeats_text_tidal
                    } else {
                        R.string.settings_repeats_text
                    }
                ),
                Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        item {
            UpperLabel(
                stringResource(R.string.repeats_window),
                Modifier.padding(horizontal = 24.dp, vertical = 12.dp)
            )
        }
        items(RepeatWindow.presets.size) { index ->
            val window = RepeatWindow.presets[index]
            Row(
                Modifier.fillMaxWidth().heightIn(
                    min = 48.dp
                ).selectable(!custom && minutes == window, role = Role.RadioButton) {
                    custom = false
                    onWindow(window)
                }
                    .padding(horizontal = 24.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(!custom && minutes == window, onClick = null)
                Text(
                    if (window == 0) {
                        stringResource(R.string.settings_off)
                    } else {
                        repeatWindowText(window)
                    },
                    Modifier.padding(start = 16.dp),
                    style = MaterialTheme.typography.bodyLarge
                )
            }
        }
        item {
            Row(
                Modifier.fillMaxWidth().heightIn(
                    min = 48.dp
                ).selectable(custom, role = Role.RadioButton) {
                    if (!custom) {
                        custom = true
                        if (minutes == 0) onWindow(2 * 1440)
                    }
                }.padding(horizontal = 24.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(custom, onClick = null)
                Text(
                    stringResource(R.string.repeats_custom),
                    Modifier.padding(start = 16.dp),
                    style = MaterialTheme.typography.bodyLarge
                )
            }
        }
        if (custom) {
            item {
                LaunchedEffect(Unit) { customEntry.keep() }
                CustomWindow(
                    if (minutes > 0) {
                        minutes
                    } else {
                        2 * 1440
                    },
                    onWindow,
                    customEntry.modifier
                )
            }
        }
        if (minutes > 0) {
            item {
                UpperLabel(
                    stringResource(R.string.repeats_excluded),
                    Modifier.padding(start = 24.dp, end = 24.dp, top = 28.dp, bottom = 8.dp)
                )
            }
            when {
                excluded == null -> loadingItem()

                excluded.isEmpty() -> item {
                    Text(
                        stringResource(R.string.repeats_none),
                        Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                else -> items(excluded.size, key = { excluded[it].track.id }) { index ->
                    val entry = excluded[index]
                    val left = entry.playedAt + minutes * 60_000L - now
                    Row(
                        Modifier.fillMaxWidth().padding(
                            start = 24.dp,
                            end = 8.dp,
                            top = 8.dp,
                            bottom = 8.dp
                        ),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TrackArtwork(entry.track, null, Modifier.size(44.dp))
                        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                            TaggedTitle(
                                entry.track.title,
                                entry.track.explicit,
                                entry.track.ai,
                                MaterialTheme.typography.bodyMedium,
                                maxLines = 1
                            )
                            Text(
                                entry.track.artist,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                stringResource(
                                    R.string.repeats_played,
                                    dateFormat.format(Date(entry.playedAt))
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                stringResource(R.string.repeats_available, durationText(left)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        TextButton(onClick = {
                            onInclude(entry.track)
                        }) { Text(stringResource(R.string.repeats_include)) }
                    }
                }
            }
        }
    }
}

/** The plays, hours and most played tracks and artists of a period, read from the library. */
@UnstableApi
@Composable
fun StatisticsPage(vm: MainViewModel) {
    var days by rememberSaveable { mutableIntStateOf(30) }
    var stats by remember { mutableStateOf<ListeningStats?>(null) }
    // The numbers of the earlier period stay on the screen while the next period loads, so a change
    // of period does not flash.
    LaunchedEffect(days) { stats = vm.listeningStats(days) }
    StatisticsContent(stats, days) { days = it }
}

/** The choice of the period of [days] and its numbers. The numbers are null while they load. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatisticsContent(stats: ListeningStats?, days: Int, onDays: (Int) -> Unit) {
    val ranges = listOf(
        7 to countString(R.plurals.stats_days, 7, 7),
        30 to countString(R.plurals.stats_days, 30, 30),
        365 to stringResource(R.string.stats_year),
        0 to stringResource(R.string.stats_all)
    )
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
        PeriodButtons(ranges, days, onDays)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                stats == null -> LoadingArea()

                stats.plays == 0 -> Text(
                    stringResource(R.string.stats_empty),
                    Modifier.align(Alignment.Center),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                else -> StatisticsLists(stats)
            }
        }
    }
}

/**
 * The periods as one segmented button, a single choice of several, which fills the selected
 * segment. Where a word of a label does not fit its segment, as with large text on a narrow phone,
 * every label gets smaller alike, so that nothing is cut. Where a label then takes two lines, every
 * segment is as high as that one.
 */
@Composable
private fun PeriodButtons(ranges: List<Pair<Int, String>>, days: Int, onDays: (Int) -> Unit) {
    val style = MaterialTheme.typography.labelLarge
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        // The room of a label is a segment without its padding and its edges.
        val edges = with(LocalDensity.current) { 12.dp.roundToPx() }
        val room = constraints.maxWidth / ranges.size - edges
        val labels = ranges.map { measurer.measure(it.second, style).multiParagraph }
        val fit = minOf(1f, room / labels.maxOf { it.minIntrinsicWidth })
        val wraps = labels.any { it.maxIntrinsicWidth * fit > room }
        val row = if (wraps) Modifier.height(IntrinsicSize.Min) else Modifier
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().then(row).testTag("stats-range")) {
            ranges.forEachIndexed { index, (value, label) ->
                SegmentedButton(
                    days == value,
                    { onDays(value) },
                    SegmentedButtonDefaults.itemShape(index, ranges.size),
                    if (wraps) Modifier.fillMaxHeight() else Modifier,
                    icon = {},
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = MaterialTheme.colorScheme.primary,
                        activeContentColor = MaterialTheme.colorScheme.onPrimary,
                        activeBorderColor = MaterialTheme.colorScheme.primary
                    ),
                    contentPadding = PaddingValues(horizontal = 4.dp)
                ) {
                    // A label wraps to a second line before it is cut, because "30 …" does not
                    // say which period it is.
                    Text(
                        label,
                        fontSize = style.fontSize * fit,
                        lineHeight = style.lineHeight * fit,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                }
            }
        }
    }
}

/**
 * The summary of a period, and a list of every track or of every artist, as the listener picks.
 * Only the rows that show are drawn, so a long list stays smooth.
 */
@Composable
fun StatisticsLists(stats: ListeningStats) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf(stringResource(R.string.stats_tracks), stringResource(R.string.stats_artists))
    Column(Modifier.fillMaxSize()) {
        Text(
            stringResource(
                R.string.stats_summary,
                countString(R.plurals.stats_listens, stats.plays, stats.plays),
                stringResource(R.string.stats_duration, stats.hours.toInt(), stats.minutes.toInt())
            ),
            style = MaterialTheme.typography.titleMedium
        )
        SingleChoiceSegmentedButtonRow(
            Modifier.fillMaxWidth().padding(vertical = 12.dp).testTag("stats-tabs")
        ) {
            tabs.forEachIndexed { index, label ->
                SegmentedButton(
                    tab == index,
                    { tab = index },
                    SegmentedButtonDefaults.itemShape(index, tabs.size),
                    icon = {},
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = MaterialTheme.colorScheme.primary,
                        activeContentColor = MaterialTheme.colorScheme.onPrimary,
                        activeBorderColor = MaterialTheme.colorScheme.primary
                    )
                ) { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
        androidx.compose.foundation.lazy.LazyColumn(
            Modifier.weight(1f).fillMaxWidth().testTag("stats-list"),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            if (tab == 0) {
                itemsIndexed(stats.tracks, key = { _, entry -> entry.track.id }) { index, entry ->
                    StatisticsRow(
                        index + 1,
                        entry.track.title,
                        entry.track.artist,
                        entry.plays,
                        entry.track.explicit,
                        entry.track.ai
                    )
                }
            } else {
                itemsIndexed(stats.artists, key = { _, entry ->
                    entry.first
                }) { index, (name, plays) -> StatisticsRow(index + 1, name, null, plays) }
            }
        }
    }
}

/**
 * A row of the statistics: the place, the name with its artist, and the number of plays in a column
 * of its own, so that a long name is cut before it.
 */
@Composable
private fun StatisticsRow(
    place: Int,
    name: String,
    artist: String?,
    plays: Int,
    explicit: Boolean = false,
    ai: Boolean = false
) {
    Column {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                place.toString(),
                Modifier.widthIn(min = 32.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Column(Modifier.weight(1f)) {
                TaggedTitle(name, explicit, ai, MaterialTheme.typography.bodyMedium, maxLines = 1)
                if (artist != null) {
                    Text(
                        artist,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Text(
                stringResource(R.string.stats_times, plays),
                Modifier.padding(start = 16.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}
