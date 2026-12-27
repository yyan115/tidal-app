package io.github.yyan115.opentune.ui

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.ContextWrapper
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.util.Consumer
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.state.rememberPlayPauseButtonState
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.formatDuration
import io.github.yyan115.opentune.data.logLine
import kotlinx.coroutines.delay

private tailrec fun Context.findActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Whether this activity can show a picture-in-picture window. */
fun Activity.enterVideoPip() {
    runCatching {
        enterPictureInPictureMode(
            PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()
        )
    }
        .onFailure {
            logLine(
                io.github.yyan115.opentune.data.DebugLog.Category.PLAYER,
                "picture-in-picture refused: ${io.github.yyan115.opentune.data.DebugLog.describe(
                    it
                )}"
            )
        }
}

/**
 * The music video that is open, or nothing. The page of a video goes away with the screen while
 * Android builds it again, so it does not end the video. The video ends here when it is closed,
 * also in that moment, and [VideoViewModel] ends it when another one opens or the activity ends.
 */
@UnstableApi
@Composable
fun MusicVideo(video: Release?, offline: Boolean, onClose: () -> Unit) {
    val app = LocalContext.current.applicationContext as OpenTuneApp
    val videos = viewModel { VideoViewModel(app) }
    if (video != null) {
        VideoPlayerOverlay(video, offline, videos, onClose)
    } else {
        LaunchedEffect(videos) { videos.close() }
    }
}

/**
 * Where a video is, out of its length, both in milliseconds. A finger moves it, and [onSeek] takes
 * each place that it asks for. A video of unknown length cannot be sought.
 */
@Composable
internal fun VideoSeekBar(
    position: Long,
    duration: Long,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val end = duration.coerceAtLeast(1).toFloat()
    Slider(
        rememberSliderStateOf(position.toFloat().coerceIn(0f, end), 0f..end),
        { onSeek(it.toLong()) },
        modifier,
        enabled = duration > 0
    )
}

/**
 * A music video over the whole screen. It is drawn inside the activity, not in a dialog,
 * so that it also fills the picture-in-picture window. Music pauses through Android's audio focus.
 */
@UnstableApi
@Composable
private fun VideoPlayerOverlay(
    release: Release,
    offline: Boolean,
    videos: VideoViewModel,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val video = remember(release.id) { videos.open(release, offline) }
    val player = video.player
    val error = video.error?.invoke(context)
    var playing by remember(player) { mutableStateOf(player.isPlaying) }
    var position by remember(player) { mutableLongStateOf(player.currentPosition) }
    var duration by remember(player) { mutableLongStateOf(0) }
    var controls by remember(player) { mutableStateOf(true) }
    var inPip by remember { mutableStateOf(activity?.isInPictureInPictureMode == true) }
    val pauseLabel = stringResource(R.string.video_pause)
    val playLabel = stringResource(R.string.video_play)
    DisposableEffect(video) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }
        }
        player.addListener(listener)
        playing = player.isPlaying
        onDispose { player.removeListener(listener) }
    }
    // The activity stays visible as a small window. It stops when the listener closes that window
    // or turns the screen off.
    LifecycleStartEffect(video) {
        video.shown()
        onStopOrDispose { video.hidden(rebuilt = activity?.isChangingConfigurations == true) }
    }
    // A phone that nobody touches turns its screen off after a while, and that pauses the video. So
    // the screen stays on while the video loads or plays, and not while it is paused, over or
    // failed.
    val stopped = rememberPlayPauseButtonState(player).showPlay
    val screenOn = video.loading || (error == null && !stopped)
    DisposableEffect(activity) {
        val listener = Consumer<androidx.core.app.PictureInPictureModeChangedInfo> {
            inPip = it.isInPictureInPictureMode
        }
        activity?.addOnPictureInPictureModeChangedListener(listener)
        onDispose { activity?.removeOnPictureInPictureModeChangedListener(listener) }
    }
    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition.coerceAtLeast(0)
            duration = player.duration.takeIf { it > 0 } ?: 0
            delay(500)
        }
    }
    LaunchedEffect(controls, playing, inPip) {
        if (controls && playing && !inPip) {
            delay(3_500)
            controls = false
        }
    }
    BackHandler(onBack = onClose)

    Box(
        Modifier.fillMaxSize().then(if (screenOn) Modifier.keepScreenOn() else Modifier)
            .background(Color.Black).testTag("video-player").semantics {
                videoState = VideoState(position, playing)
            }.clickable(
                indication = null,
                interactionSource = remember {
                    androidx.compose.foundation.interaction.MutableInteractionSource()
                }
            ) { controls = !controls }
    ) {
        ContentFrame(player, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        // A video that waits for the listener at its start does not load.
        if (video.loading || (screenOn && !playing && position == 0L)) {
            LoadingArea(color = Color.White)
        }
        error?.let {
            Text(
                it,
                Modifier.align(Alignment.Center).padding(32.dp),
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium
            )
        }
        if (controls && !inPip) {
            Box(Modifier.fillMaxSize().background(Color(0x66000000)).safeDrawingPadding()) {
                Row(
                    Modifier.fillMaxWidth().align(Alignment.TopCenter).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onClose) {
                        Icon(
                            OpenTuneIcons.Close,
                            stringResource(R.string.video_close),
                            tint = Color.White
                        )
                    }
                    Text(
                        listOf(
                            release.title,
                            release.artist
                        ).filter(String::isNotBlank).joinToString(" · "),
                        Modifier.weight(1f),
                        color = Color.White,
                        fontFamily = AppFonts.body,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                    )
                    if (activity != null) {
                        IconButton(onClick = { activity.enterVideoPip() }) {
                            Icon(
                                OpenTuneIcons.PictureInPicture,
                                stringResource(R.string.video_pip),
                                tint = Color.White
                            )
                        }
                    }
                }
                IconButton(
                    onClick = { if (playing) player.pause() else player.play() },
                    modifier = Modifier.align(Alignment.Center).size(72.dp)
                        .semantics { contentDescription = if (playing) pauseLabel else playLabel }
                ) {
                    Icon(
                        if (playing) OpenTuneIcons.Pause else OpenTuneIcons.PlayArrow,
                        null,
                        Modifier.size(44.dp),
                        tint = Color.White
                    )
                }
                Column(
                    Modifier.fillMaxWidth().align(
                        Alignment.BottomCenter
                    ).padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    VideoSeekBar(position, duration, {
                        player.seekTo(it)
                        position = it
                    })
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(formatDuration(position), color = Color.White, fontSize = 11.sp)
                        Text(formatDuration(duration), color = Color.White, fontSize = 11.sp)
                    }
                }
            }
        }
    }
}
