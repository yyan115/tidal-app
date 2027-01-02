package io.github.yyan115.opentune.ui

import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.formatDuration
import kotlinx.coroutines.delay

/** How long the controls of a video stay after the last touch, for a listener who can see them. */
private const val CONTROLS_MS = 3_500L

/** The size of the button in the middle of a video. */
private val BUTTON = 72.dp

/** The height of the title over a video, which its buttons give it. */
private val TITLE = 48.dp

/** What the page of a music video shows at one moment. */
data class VideoLook(
    val title: String,
    /** Whether the button in the middle pauses the video. Otherwise it starts it. */
    val playing: Boolean = false,
    /** Whether the video loads and nothing of it was shown yet. */
    val loading: Boolean = false,
    /** Why the video does not play, or null. */
    val error: String? = null,
    val position: Long = 0,
    val duration: Long = 0
)

/** What the listener can do on the page of a video. An action that is null has no button. */
class VideoActions(
    val onClose: () -> Unit = {},
    val onSmallWindow: (() -> Unit)? = null,
    val onPlayPause: () -> Unit = {},
    val onSeek: (Long) -> Unit = {}
)

/** Whether the controls of a video show, and the tap on the video that shows and hides them. */
class VideoControls(val shown: Boolean, private val onTap: (() -> Unit)?) {
    /**
     * The tap on the whole video. While the controls are hidden, the [title] is its name. Without a
     * tap the video is a group for a screen reader, which then leaves out the page that it covers.
     */
    fun tap(title: String): Modifier = if (onTap == null) {
        Modifier.semantics { isTraversalGroup = true }
    } else {
        Modifier.semantics { if (!shown) contentDescription = title }
            .clickable(interactionSource = null, indication = null, onClick = onTap)
    }
}

/**
 * The controls of the video [of] hide a moment after the last tap while it [plays]. A listener who
 * asked Android for more time gets it. A screen reader moves from one control to the next, so they
 * stay while one is on.
 */
@Composable
fun rememberVideoControls(of: Any, plays: Boolean): VideoControls {
    var shown by remember(of) { mutableStateOf(true) }
    val screenReader = screenReaderIsOn()
    val time = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
        CONTROLS_MS,
        containsIcons = true,
        containsText = true,
        containsControls = true
    ) ?: CONTROLS_MS
    LaunchedEffect(shown, plays, screenReader) {
        if (shown && plays && !screenReader) {
            delay(time)
            shown = false
        }
    }
    return VideoControls(shown || screenReader, { shown = !shown }.takeUnless { screenReader })
}

/** Whether a screen reader is on that reads what the listener touches, such as TalkBack. */
@Composable
private fun screenReaderIsOn(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var on by remember(manager) { mutableStateOf(manager.isTouchExplorationEnabled) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { on = it }
        manager.addTouchExplorationStateChangeListener(listener)
        onDispose { manager.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
}

/** The page of a music video over its [picture]. */
@Composable
fun VideoPage(
    look: VideoLook,
    actions: VideoActions,
    controls: Boolean,
    modifier: Modifier = Modifier,
    picture: @Composable () -> Unit
) {
    // The colours of the theme are not made for a picture, so everything over it is white. The page
    // of the app is still there below the video, and a part that takes no touch would let one
    // through to it. So the video takes every touch, as a surface does.
    CompositionLocalProvider(LocalContentColor provides Color.White) {
        Box(modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {}) {
            picture()
            if (look.loading) LoadingArea(color = LocalContentColor.current)
            if (controls) {
                Box(Modifier.fillMaxSize().background(Color(0x66000000)).safeDrawingPadding()) {
                    VideoTitle(look.title, actions)
                    // The sign of the loading has the place of the button, which does nothing then.
                    if (!look.loading) PlayPauseButton(look.playing, actions.onPlayPause)
                    VideoPosition(look, actions.onSeek)
                }
            }
            look.error?.let { VideoError(it, below = if (controls) TITLE else 0.dp) }
        }
    }
}

@Composable
private fun BoxScope.VideoTitle(title: String, actions: VideoActions) {
    Row(
        Modifier.fillMaxWidth().align(Alignment.TopCenter).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = actions.onClose) {
            Icon(OpenTuneIcons.Close, stringResource(R.string.video_close))
        }
        Text(
            title,
            Modifier.weight(1f),
            fontFamily = AppFonts.body,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        actions.onSmallWindow?.let {
            IconButton(onClick = it) {
                Icon(OpenTuneIcons.PictureInPicture, stringResource(R.string.video_pip))
            }
        }
    }
}

/**
 * Why the video does not play, right above the button that tries it again. It starts [below] the
 * top of the page, and scrolls where a low screen has no room for all of it.
 */
@Composable
private fun VideoError(text: String, below: Dp) {
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        Text(
            text,
            Modifier.fillMaxHeight(0.5f).padding(top = below, bottom = BUTTON / 2 + 8.dp)
                .wrapContentHeight(Alignment.Bottom).verticalScroll(rememberScrollState())
                .fillMaxWidth().padding(horizontal = 32.dp),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

@Composable
private fun BoxScope.PlayPauseButton(playing: Boolean, onClick: () -> Unit) {
    val label = stringResource(if (playing) R.string.video_pause else R.string.video_play)
    IconButton(
        onClick,
        Modifier.align(Alignment.Center).size(BUTTON).semantics { contentDescription = label }
    ) {
        Icon(
            if (playing) OpenTuneIcons.Pause else OpenTuneIcons.PlayArrow,
            null,
            Modifier.size(44.dp)
        )
    }
}

@Composable
private fun BoxScope.VideoPosition(look: VideoLook, onSeek: (Long) -> Unit) {
    Column(
        Modifier.fillMaxWidth().align(Alignment.BottomCenter)
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        VideoSeekBar(
            look.position,
            look.duration,
            onSeek,
            Modifier.semantics { contentDescription = look.title }
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatDuration(look.position), fontSize = 11.sp)
            Text(formatDuration(look.duration), fontSize = 11.sp)
        }
    }
}
