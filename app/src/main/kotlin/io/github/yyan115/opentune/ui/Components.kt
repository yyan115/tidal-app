package io.github.yyan115.opentune.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.AiContent
import io.github.yyan115.opentune.core.ArtworkSize
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.takeLastWholeSigns
import io.github.yyan115.opentune.countString
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.logLine
import io.github.yyan115.opentune.playback.asOfflineMode
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

val LocalOfflineMode = staticCompositionLocalOf { false }

/**
 * Changes whenever the device regains a network, so that pictures that failed to load are requested
 * again.
 */
val LocalNetworkEpoch = staticCompositionLocalOf { 0 }

private val ArtworkRetryDelays = listOf(2_000L, 5_000L, 12_000L)

/**
 * The widest that a page of one column, such as the first screens or the top of a playlist, grows
 * on a wide screen. A phone is narrower.
 */
val MAX_CONTENT_WIDTH = 600.dp

/**
 * A size of the layout in whole dp, as Android gives the size of a screen. A size in pixels turned
 * into dp can fall a fraction short, such as 599.99 dp on a screen 600 dp wide, and a breakpoint at
 * 600 dp would then take the screen for a narrower one.
 */
fun Dp.wholeDp(): Dp = value.roundToInt().dp

/**
 * A cover picture. A load that fails is requested again after two, five and twelve seconds. When
 * the device regains a network, the schedule starts again at once, because a request made while it
 * was away fails. A [large] picture asks for the larger copy of a TIDAL cover. If that copy cannot
 * be loaded, the standard copy takes its place at once and the larger copy is not requested again
 * for that cover.
 */
@Composable
fun Artwork(
    uri: String?,
    description: String?,
    modifier: Modifier = Modifier,
    placeholderSeed: String? = null,
    large: Boolean = false,
    logAs: DebugLog.Song? = null
) {
    val context = LocalContext.current
    val requested = remember(uri) { android.os.SystemClock.elapsedRealtime() }
    val offline = LocalOfflineMode.current
    val epoch = LocalNetworkEpoch.current
    var attempt by remember(uri) { mutableIntStateOf(0) }
    var failures by remember(uri) { mutableIntStateOf(0) }
    var largeFailed by remember(uri) { mutableStateOf(false) }
    val address = if (large && !offline && !largeFailed) ArtworkSize.large(uri) else uri
    // The picture that is in memory for the address stands in while a load runs, so a cover drawn
    // again at another size, as after a fold or a turn of the phone, keeps its picture and never
    // shows the empty tile.
    val request = remember(address, offline, context, attempt) {
        ImageRequest.Builder(
            context
        ).data(address).memoryCacheKey(address).placeholderMemoryCacheKey(address)
            .crossfade(
                true
            ).asOfflineMode(offline)
            .listener(onError = { r, result ->
                // A cover may have no larger copy. The standard copy is then requested at once, and
                // the failure does not start the retry schedule.
                if (address != uri && r.data == address) {
                    largeFailed = true
                    attempt++
                } else {
                    failures++
                }
                android.util.Log.w(
                    "OpenTune",
                    "Cover ${r.data.toString().takeLastWholeSigns(
                        36
                    )} failed: ${result.throwable.javaClass.simpleName}"
                )
                // A list may hold many covers, so only the cover of the player goes into the log.
                logAs?.let { song ->
                    context.logLine(
                        DebugLog.Category.PLAYER,
                        "player cover failed after ${android.os.SystemClock.elapsedRealtime() - requested} ms: ${result.throwable.javaClass.simpleName}",
                        song
                    )
                }
            }, onSuccess = { _, result ->
                failures = 0
                // The cover of the player says where its picture came from and how long it took, so
                // that a cover that showed the empty tile names why.
                logAs?.let { song ->
                    context.logLine(
                        DebugLog.Category.PLAYER,
                        "player cover from ${result.dataSource.name.lowercase().replace(
                            '_',
                            ' '
                        )} after ${android.os.SystemClock.elapsedRealtime() - requested} ms",
                        song
                    )
                }
            }).build()
    }
    LaunchedEffect(epoch) {
        if (failures > 0) {
            failures = 0
            attempt++
        }
    }
    LaunchedEffect(failures) {
        val failed = failures
        if (failed in 1..ArtworkRetryDelays.size && !offline) {
            delay(ArtworkRetryDelays[failed - 1])
            attempt++
        }
    }
    // The cover has its description whether or not a picture was loaded, so that a control that is
    // made of a cover has a name.
    Box(
        modifier.clip(
            MaterialTheme.shapes.small
        ).background(placeholderBrush(placeholderSeed)).then(
            if (description != null) {
                Modifier.semantics { contentDescription = description }
            } else {
                Modifier
            }
        ),
        contentAlignment = Alignment.Center
    ) {
        if (placeholderSeed != null) {
            Icon(
                OpenTuneIcons.MusicNote,
                null,
                Modifier.fillMaxSize(.34f),
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = .55f)
            )
        } else {
            Icon(
                OpenTuneIcons.Album,
                null,
                Modifier.fillMaxSize(.32f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .45f)
            )
        }
        // A new key makes a new image painter, which loads again. A changed request alone does not
        // always restart a load.
        if (uri != null) {
            key(attempt) {
                AsyncImage(request, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
    }
}

/**
 * A plain tile, or a tile whose colours follow [seed], so that the files of one album share a
 * colour when they carry no picture.
 */
@Composable
private fun placeholderBrush(seed: String?): Brush {
    val base = MaterialTheme.colorScheme.surfaceVariant
    if (seed == null) return androidx.compose.ui.graphics.SolidColor(base)
    val dark = MaterialTheme.colorScheme.background.luminance() < .5f
    val hue = ((seed.lowercase().hashCode() % 360) + 360) % 360
    val value = if (dark) .34f else .88f
    return Brush.linearGradient(
        listOf(
            Color.hsv(hue.toFloat(), if (dark) .38f else .22f, value),
            Color.hsv(
                ((hue + 48) % 360).toFloat(),
                if (dark) .5f else .3f,
                if (dark) .22f else .78f
            )
        )
    )
}

/**
 * The cover of a track. A file without a picture gets a coloured tile with a note, which tells it
 * from a TIDAL track whose cover is still loading.
 */
@Composable
fun TrackArtwork(
    track: Track,
    description: String?,
    modifier: Modifier = Modifier,
    large: Boolean = false,
    logged: Boolean = false
) = Artwork(
    track.artwork,
    description,
    modifier,
    if (track.isFile && track.artwork == null) {
        track.album.ifBlank { track.artist.ifBlank { track.title } }
    } else {
        null
    },
    large,
    if (logged) DebugLog.song(track) else null
)

private val TagPadding = 4.dp
private val TagGap = 5.dp

/** A small outlined tag, such as the mark of a local file before its artist. */
@Composable
private fun Tag(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.border(
            1.dp,
            MaterialTheme.colorScheme.outline,
            RoundedCornerShape(3.dp)
        ).padding(horizontal = TagPadding, vertical = 1.dp),
        fontFamily = AppFonts.body,
        fontSize = 9.sp,
        lineHeight = 12.sp,
        letterSpacing = 1.sp,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/**
 * Marks a file that the listener added from the device. A TIDAL track carries no mark, because
 * TIDAL is what the app is for.
 */
@Composable
fun LocalBadge(modifier: Modifier = Modifier) =
    Tag(stringResource(R.string.label_local).uppercase(), modifier)

/**
 * Marks a track or an album that TIDAL marks as AI-generated. The tag shows whether or not the
 * listener allows AI content.
 */
@Composable
fun AiBadge(modifier: Modifier = Modifier) =
    Tag(stringResource(R.string.label_ai), modifier.testTag("ai-tag"))

/**
 * Marks a track or an album that TIDAL marks as explicit. A screen reader says the word in full.
 */
@Composable
fun ExplicitBadge(modifier: Modifier = Modifier) {
    val spoken = stringResource(R.string.label_explicit)
    Tag(
        stringResource(R.string.label_explicit_mark),
        modifier.testTag("explicit-tag").semantics { contentDescription = spoken }
    )
}

/**
 * The title of a track or a release, with the tags of TIDAL before its first word: E for explicit
 * and AI for AI-generated. A title of several lines starts after the tags and continues under them.
 * A title without a tag is a plain text, laid out as any title.
 */
@Composable
fun TaggedTitle(
    text: String,
    explicit: Boolean,
    ai: Boolean,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
    maxLines: Int = Int.MAX_VALUE,
    textAlign: TextAlign? = null
) {
    if (!explicit && !ai) {
        Text(
            text,
            modifier,
            color = color,
            fontWeight = fontWeight,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            textAlign = textAlign,
            style = style
        )
        return
    }
    // The lines of the title are measured here as well, so the tags are placed by them in the same
    // pass and nothing moves afterwards.
    val measurer = rememberTextMeasurer()
    val measured = style.copy(fontWeight = fontWeight ?: style.fontWeight)
    SubcomposeLayout(modifier) { constraints ->
        val marks = subcompose("marks") {
            Row(horizontalArrangement = Arrangement.spacedBy(TagGap)) {
                if (explicit) ExplicitBadge()
                if (ai) AiBadge()
            }
        }.single().measure(Constraints())
        val room = marks.width + TagGap.roundToPx()
        val limit = constraints.maxWidth
        val firstWord = measurer.measure(text.trim().substringBefore(' '), measured).size.width
        // A first word that has no room beside the tags would be broken in two, so the tags then
        // take a line of their own.
        val above = maxLines > 1 && constraints.hasBoundedWidth && room + firstWord > limit &&
            firstWord <= limit
        // One line stands beside the tags. More lines indent only the first one. In a layout from
        // the right to the left, Android does not keep the indent on the side of the tags for words
        // of the other direction, so the whole title stands beside them there.
        val beside = !above && (maxLines == 1 || layoutDirection == LayoutDirection.Rtl)
        val indented = !beside && !above
        val shown = if (indented) {
            style.copy(textIndent = TextIndent(firstLine = room.toSp()))
        } else {
            style
        }
        val lines = if (above) maxLines - 1 else maxLines
        val titleConstraints = when {
            beside -> Constraints(
                maxWidth = if (constraints.hasBoundedWidth) {
                    (limit - room).coerceAtLeast(0)
                } else {
                    Constraints.Infinity
                }
            )

            constraints.hasBoundedWidth -> Constraints(minWidth = limit, maxWidth = limit)

            else -> Constraints()
        }
        val title = subcompose("title") {
            Text(
                text,
                color = color,
                fontWeight = fontWeight,
                maxLines = lines,
                overflow = TextOverflow.Ellipsis,
                textAlign = textAlign,
                style = shown
            )
        }.single().measure(titleConstraints)
        val layout = measurer.measure(
            text,
            shown.copy(fontWeight = fontWeight ?: style.fontWeight),
            overflow = TextOverflow.Ellipsis,
            maxLines = lines,
            constraints = titleConstraints
        )
        // In text that is read from the right to the left, the tags stand at its right end, which
        // is where it starts.
        val leftward = layout.getParagraphDirection(0) == ResolvedTextDirection.Rtl
        val block = if (beside) room + title.width else maxOf(title.width, marks.width)
        val width = maxOf(constraints.minWidth, block)
        val titleTop = if (above) marks.height + TagGap.roundToPx() / 2 else 0
        val markTop = if (above) {
            0
        } else {
            (
                (layout.getLineTop(0) + layout.getLineBottom(0)) / 2f - marks.height / 2f
                ).roundToInt().coerceAtLeast(0)
        }
        layout(width, maxOf(titleTop + title.height, markTop + marks.height)) {
            val start = if (layoutDirection == LayoutDirection.Rtl) width - block else 0
            title.place(start + if (beside && !leftward) room else 0, titleTop)
            marks.place(
                start + if (!leftward) {
                    0
                } else if (beside) {
                    title.width + TagGap.roundToPx()
                } else {
                    block - marks.width
                },
                markTop
            )
        }
    }
}

/**
 * Whether the listener allows AI content, and what tells them why a marked track does not play. The
 * app provides it once, so every list of tracks and of releases follows the same rule.
 */
class AiGate(val allowed: Boolean = true, val onBlocked: () -> Unit = {})

val LocalAiGate = compositionLocalOf { AiGate() }

/** The gate for the screens of [model], while AI content is [allowed] or not. */
@UnstableApi
@Composable
fun rememberAiGate(allowed: Boolean, model: MainViewModel): AiGate =
    remember(allowed, model) { AiGate(allowed, model::aiContentIsOff) }

/** What tells the listener that the file of a song is not there. The app provides it once. */
val LocalMissingFile = compositionLocalOf<() -> Unit> { {} }

/**
 * The opacity of a track or a release that may not play. Material gives this value to the content
 * of a disabled control.
 */
const val BLOCKED_ALPHA = 0.38f

/**
 * Marks a track or a release that may not play as not available, for a screen reader and for the
 * tests, and gives the reason as its state. What is not available is drawn dimmed on purpose, as a
 * disabled control is. [tag] names the reason for the tests.
 */
fun Modifier.notAvailableIf(
    blocked: Boolean,
    reason: String,
    tag: String = "ai-blocked"
): Modifier = if (blocked) {
    testTag(tag).semantics {
        disabled()
        stateDescription = reason
    }
} else {
    this
}

/**
 * One option of a choice among several, as a screen reader gets it: a radio button that says
 * whether it is selected. A tap on the option picks it.
 */
fun Modifier.choiceOption(selected: Boolean, onClick: () -> Unit): Modifier =
    selectable(selected, role = Role.RadioButton, onClick = onClick)

/**
 * The same for an option that has a click of its own, such as the entry of a menu or a chip. The
 * role and the state are added to it.
 */
fun Modifier.choiceSemantics(selected: Boolean): Modifier = semantics {
    role = Role.RadioButton
    this.selected = selected
}

/** What a tap on a release does, and whether the release is not available, with the reason. */
class ReleaseAccess(val onClick: () -> Unit, val blocked: Boolean, val reason: String)

/**
 * The access to [release]: a tap opens it with [onClick]. While the listener does not allow AI
 * content, a release that TIDAL marks as AI-generated does not open, and a tap tells why, as it
 * does for a track.
 */
@Composable
fun accessTo(release: Release, onClick: () -> Unit): ReleaseAccess {
    val gate = LocalAiGate.current
    val blocked = AiContent.blocked(release, gate.allowed)
    return ReleaseAccess(
        if (blocked) gate.onBlocked else onClick,
        blocked,
        stringResource(R.string.notify_ai_off)
    )
}

/**
 * Makes a card or a row of a release respond to a tap, and greys it out when it is not available.
 */
fun Modifier.opens(access: ReleaseAccess): Modifier = clickable(
    onClick = access.onClick
).notAvailableIf(
    access.blocked,
    access.reason
).then(if (access.blocked) Modifier.alpha(BLOCKED_ALPHA) else Modifier)

/**
 * The title of a section, with an action on its right. [arrow] is true when the action opens a
 * page, and false when it does something where it stands.
 */
@Composable
fun SectionTitle(
    title: String,
    action: String? = null,
    arrow: Boolean = false,
    onAction: () -> Unit = {}
) {
    // The action goes below a title whose longest word does not fit beside it, as with large text.
    // The word is measured apart from the title: a text that is asked for its own width first
    // loses its alignment in a mirrored screen.
    val style = AppFonts.title(27, 32)
    val measurer = rememberTextMeasurer()
    val longestWord = remember(measurer, title, style) {
        ceil(measurer.measure(title, style).multiParagraph.minIntrinsicWidth).toInt()
    }
    TitleRow(
        longestWord,
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 20.dp, bottom = 8.dp),
        title = { Text(title, style = style) },
        action = {
            if (action != null) {
                TextButton(onClick = onAction) {
                    Text(action, style = MaterialTheme.typography.labelMedium)
                    if (arrow) {
                        Spacer(Modifier.width(7.dp))
                        Icon(
                            OpenTuneIcons.ArrowForward,
                            null,
                            Modifier.size(16.dp).testTag("section-arrow")
                        )
                    }
                }
            }
        }
    )
}

/**
 * Puts [content] in the middle of the free space of a list. The space is at least [fraction] of the
 * height of the list and grows when the content is taller. A box of exactly that height would
 * squeeze the content on a small screen or with large text.
 */
@Composable
fun LazyItemScope.CenteredInFreeSpace(fraction: Float, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Spacer(Modifier.fillParentMaxHeight(fraction))
        content()
    }
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    description: String,
    action: String? = null,
    onAction: () -> Unit = {}
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Icon(
                icon,
                null,
                Modifier.padding(24.dp).size(34.dp),
                tint = MaterialTheme.colorScheme.primary
            )
        }
        Text(
            title,
            Modifier.padding(top = 24.dp),
            style = MaterialTheme.typography.headlineSmall,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
        Text(
            description,
            Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
        if (action != null) {
            TuneTonalButton(onClick = onAction, modifier = Modifier.padding(top = 24.dp)) {
                Text(action)
            }
        }
    }
}

/** The inner margin of a text button whose word stands below a line of text. */
internal val FromTheStart = PaddingValues(start = 0.dp, top = 8.dp, end = 12.dp, bottom = 8.dp)

@Composable
fun ErrorCard(message: String, onRetry: (() -> Unit)? = null, inset: Dp = 24.dp) {
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = inset, vertical = 12.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                message,
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = MaterialTheme.typography.bodyMedium
            )
            if (onRetry != null) {
                // The word starts on the line of the message above it.
                TextButton(onRetry, Modifier.widthIn(min = 1.dp), contentPadding = FromTheStart) {
                    Text(
                        stringResource(R.string.action_retry),
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }
    }
}

/**
 * A track in a list. [index] gives the row its place in the list as a number, and [cover] shows the
 * cover of the song: a row of an album has the number, a row of a playlist or a mix has the number
 * and the cover, and any other row has the cover. Swiping the row to the right queues the track,
 * unless [swipeToQueue] is false or the app gives no queue action.
 */
@Composable
fun TrackRow(
    track: Track,
    playing: Boolean = false,
    onPlay: () -> Unit,
    onMenu: () -> Unit,
    index: Int? = null,
    cover: Boolean = index == null,
    swipeToQueue: Boolean = true
) {
    // A track that may not play is greyed out. A tap tells why, and a swipe does not queue it. Its
    // menu stays, because saving, sharing and leaving a playlist still work.
    val gate = LocalAiGate.current
    val why = when {
        AiContent.blocked(track, gate.allowed) ->
            NotAvailable(R.string.notify_ai_off, "ai-blocked", gate.onBlocked)

        track.isMissingFile ->
            NotAvailable(R.string.error_file_unreadable, "file-missing", LocalMissingFile.current)

        else -> null
    }
    if (why != null) {
        TrackRowContent(track, false, why.onPlay, onMenu, index, cover, why)
        return
    }
    val queue = LocalQueueTrack.current
    if (!swipeToQueue || queue == null) {
        TrackRowContent(track, playing, onPlay, onMenu, index, cover)
        return
    }
    SwipeToQueueBox(onPlayNext = { queue(track, true) }, onAddToQueue = {
        queue(track, false)
    }) { guard -> TrackRowContent(track, playing, guard(onPlay), onMenu, index, cover) }
}

/** Why a row does not play: what a screen reader says, and what a tap says. */
private class NotAvailable(val reason: Int, val tag: String, val onPlay: () -> Unit)

@Composable
private fun TrackRowContent(
    track: Track,
    playing: Boolean,
    onPlay: () -> Unit,
    onMenu: () -> Unit,
    index: Int?,
    cover: Boolean,
    unavailable: NotAvailable? = null
) {
    // The menu button keeps its full strength, because it still works.
    val grey = if (unavailable != null) Modifier.alpha(BLOCKED_ALPHA) else Modifier
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onPlay).then(
            if (unavailable == null) {
                Modifier
            } else {
                Modifier.notAvailableIf(
                    true,
                    stringResource(unavailable.reason),
                    unavailable.tag
                )
            }
        ).padding(start = 24.dp, end = 8.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (index != null) {
            Text(
                "%02d".format(index + 1),
                grey.widthIn(min = 32.dp),
                fontFamily = AppFonts.mono,
                fontSize = 10.sp,
                color = if (playing) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
        if (cover) TrackArtwork(track, null, grey.size(48.dp).testTag("track-artwork"))
        Column(grey.weight(1f).padding(horizontal = 14.dp)) {
            TaggedTitle(
                track.title,
                track.explicit,
                track.ai,
                MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                fontWeight = if (playing) FontWeight.SemiBold else FontWeight.Normal,
                color = if (playing) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
            )
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (track.isFile) {
                    LocalBadge(Modifier.padding(end = 6.dp))
                } else if (track.onDevice) {
                    Icon(
                        OpenTuneIcons.DownloadDone,
                        stringResource(R.string.track_available_offline),
                        Modifier.padding(end = 4.dp).size(13.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    track.artist,
                    fontFamily = AppFonts.body,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        IconButton(onClick = onMenu) {
            Icon(
                OpenTuneIcons.MoreVert,
                stringResource(R.string.track_options, track.title),
                Modifier.size(20.dp)
            )
        }
    }
}

/**
 * The actions above a list of tracks: Play, Shuffle and what [trailing] adds, such as Download.
 * Every list of tracks has this one row, so an action has the same place and the same look on an
 * album, a playlist, a mix, an artist, the saved tracks and the tracks of the device.
 */
@Composable
fun TrackListActions(
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shuffleLabel: String = stringResource(R.string.album_shuffle),
    trailing: @Composable RowScope.() -> Unit = {}
) {
    // Every button of the row is as high as the tallest one, which is Play with large text.
    Row(
        modifier.fillMaxWidth().height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TuneButton(
            onClick = onPlay,
            modifier = Modifier.weight(1f).fillMaxHeight().testTag("play-all"),
            enabled = enabled
        ) {
            Icon(OpenTuneIcons.PlayArrow, null)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.action_play))
        }
        TuneTonalButton(
            onClick = onShuffle,
            modifier = Modifier.fillMaxHeight().testTag("shuffle-all"),
            enabled = enabled
        ) { Icon(OpenTuneIcons.Shuffle, shuffleLabel) }
        trailing()
    }
}

/**
 * The title of a list of tracks inside a tab, such as the saved tracks: how many tracks it holds,
 * with its actions as small icons on the right. The last icon stands above the menu buttons of the
 * rows. The actions are on the title from the first frame, and one that has nothing to do is
 * dimmed, so nothing appears or moves when the list arrives. While the app does not know the list,
 * [count] is null and the title has its word without a number.
 */
@Composable
fun TrackListTitle(
    count: Int?,
    onShuffle: () -> Unit,
    trailing: @Composable RowScope.() -> Unit = {}
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            if (count == null) {
                stringResource(R.string.label_tracks)
            } else {
                countString(R.plurals.track_count, count, count)
            },
            Modifier.weight(1f).testTag("track-count"),
            style = AppFonts.title(27, 32)
        )
        TitleAction(
            OpenTuneIcons.Shuffle,
            stringResource(R.string.album_shuffle),
            onShuffle,
            Modifier.testTag("shuffle-all"),
            enabled = count != null && count > 1
        )
        trailing()
    }
}

/**
 * An action on the title of a list, as an icon of the size of the menu button of a row and in the
 * colour of an action.
 */
@Composable
fun TitleAction(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    IconButton(onClick = onClick, modifier = modifier, enabled = enabled) {
        Icon(
            icon,
            description,
            Modifier.size(20.dp),
            tint = if (enabled) MaterialTheme.colorScheme.primary else LocalContentColor.current
        )
    }
}

@Composable
fun ReleaseCard(release: Release, onClick: () -> Unit) {
    Column(Modifier.width(152.dp).opens(accessTo(release, onClick)).padding(4.dp)) {
        Artwork(release.artwork, null, Modifier.fillMaxWidth().aspectRatio(1f))
        TaggedTitle(
            release.title,
            release.explicit,
            release.ai,
            LocalTextStyle.current.merge(
                TextStyle(fontFamily = AppFonts.body, fontSize = 12.sp, lineHeight = 17.sp)
            ),
            Modifier.padding(top = 10.dp),
            maxLines = 2
        )
        Text(
            release.artist.ifBlank { release.subtitle },
            Modifier.padding(top = 3.dp),
            fontFamily = AppFonts.body,
            fontSize = 10.sp,
            lineHeight = 15.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * A row of Settings. When [unavailable] says why a setting cannot be used, the row is greyed and
 * shows that reason at full strength under the title. A tap still reaches [onClick], which offers
 * what would make the setting usable.
 */
@Composable
fun SettingRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    unavailable: String? = null
) {
    val grey = if (unavailable != null) Modifier.alpha(BLOCKED_ALPHA) else Modifier
    Row(
        Modifier.fillMaxWidth().then(
            if (onClick != null) {
                Modifier.clickable(onClick = onClick)
            } else {
                Modifier
            }
        )
            .then(
                if (unavailable != null) {
                    Modifier.semantics {
                        disabled()
                        stateDescription = unavailable
                    }
                } else {
                    Modifier
                }
            )
            .padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            icon,
            null,
            grey.size(22.dp),
            tint = MaterialTheme.colorScheme.primary.copy(alpha = .8f)
        )
        Column(Modifier.weight(1f).padding(horizontal = 18.dp)) {
            Text(title, grey, style = MaterialTheme.typography.bodyMedium)
            val line = unavailable ?: subtitle
            if (line != null) {
                Text(
                    line,
                    Modifier.padding(top = 3.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        trailing?.invoke()
    }
}

/** A setting that is switched on or off. The whole row responds to a tap, not only the switch. */
@Composable
fun SwitchRow(
    icon: ImageVector,
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    subtitle: String? = null
) {
    Row(
        Modifier.fillMaxWidth().toggleable(
            checked,
            role = Role.Switch,
            onValueChange = onChange
        ).padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            icon,
            null,
            Modifier.size(22.dp),
            tint = MaterialTheme.colorScheme.primary.copy(alpha = .8f)
        )
        Column(Modifier.weight(1f).padding(horizontal = 18.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (subtitle != null) {
                Text(
                    subtitle,
                    Modifier.padding(top = 3.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(checked, null)
    }
}

@Composable
fun UpperLabel(
    text: String,
    modifier: Modifier = Modifier,
    size: androidx.compose.ui.unit.TextUnit = 10.sp
) {
    Text(
        text.uppercase(),
        modifier,
        fontFamily = AppFonts.body,
        fontSize = size,
        lineHeight = size * 1.6f,
        letterSpacing = 1.5.sp,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
fun TuneButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    androidx.compose.material3.Button(
        onClick,
        modifier,
        enabled,
        shape = RoundedCornerShape(6.dp),
        contentPadding = PaddingValues(horizontal = 22.dp, vertical = 13.dp),
        content = content
    )
}

@Composable
fun TuneTonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    FilledTonalButton(
        onClick,
        modifier,
        enabled,
        // A button that does nothing is fainter than one that works. The grey of Material is
        // brighter than the tones of a theme on pure black.
        colors = ButtonDefaults.filledTonalButtonColors(
            disabledContainerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = .5f)
        ),
        shape = RoundedCornerShape(6.dp),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 13.dp),
        content = content
    )
}

@Composable
fun TuneOutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 18.dp, vertical = 13.dp),
    content: @Composable RowScope.() -> Unit
) {
    OutlinedButton(
        onClick,
        modifier,
        enabled,
        shape = RoundedCornerShape(6.dp),
        contentPadding = contentPadding,
        content = content
    )
}

// A spinner in the centre of the screen that covers it while the sign-in finishes.

/**
 * The one spinner of the app. It has a name for a screen reader, so a button that shows only a
 * spinner while it works still has one.
 */
@Composable
fun Spinner(
    modifier: Modifier = Modifier,
    color: Color = ProgressIndicatorDefaults.circularColor,
    strokeWidth: Dp = ProgressIndicatorDefaults.CircularStrokeWidth
) {
    val name = stringResource(R.string.loading)
    CircularProgressIndicator(modifier.semantics { contentDescription = name }, color, strokeWidth)
}

/**
 * The one search field of the app. The Search tab, the Library, the On device page and the sheet
 * for adding songs show it with their own [placeholder]. The button that clears the text shows
 * while there is any text, and the search key of the keyboard closes the keyboard and then calls
 * [onSearch]. The placeholder stays on one line, so the field has one height on every screen: on a
 * screen 320 dp wide the longest placeholder took two lines and made the field higher.
 */
@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    onSearch: () -> Unit = {}
) {
    val keyboard = LocalSoftwareKeyboardController.current
    OutlinedTextField(
        value,
        typing(onValueChange),
        modifier,
        placeholder = {
            // Between its two icons the field of a narrow phone is narrower than the hint.
            Text(
                placeholder,
                maxLines = 1,
                autoSize = downToFit(MaterialTheme.typography.bodyLarge.fontSize, 12.sp)
            )
        },
        leadingIcon = { Icon(OpenTuneIcons.Search, null) },
        trailingIcon = {
            if (value.isNotEmpty()) {
                IconButton(onClick = { onValueChange("") }) {
                    Icon(OpenTuneIcons.Close, stringResource(R.string.search_clear))
                }
            }
        },
        singleLine = true,
        shape = MaterialTheme.shapes.large,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = {
            keyboard?.hide()
            onSearch()
        })
    )
}

@Composable
fun SigningIn() {
    // The surface gives the text the colour of the theme. Without it the text takes the default
    // colour, which is black.
    Surface(
        Modifier.fillMaxSize().testTag("signing-in")
            // The cover takes every touch, so nothing below it changes while the sign-in runs.
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
        color = MaterialTheme.colorScheme.surface.copy(alpha = .92f),
        contentColor = MaterialTheme.colorScheme.onSurface
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Spinner()
                Text(
                    stringResource(R.string.login_progress),
                    Modifier.padding(top = 16.dp),
                    style = MaterialTheme.typography.bodyLarge
                )
            }
        }
    }
}
