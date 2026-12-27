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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.util.Consumer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.state.rememberPlayPauseButtonState
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.R
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.formatDuration
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.logFault
import io.github.yyan115.opentune.data.logLine
import io.github.yyan115.opentune.playback.VideoPlayback
import io.github.yyan115.opentune.problemText
import kotlinx.coroutines.CancellationException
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
 * Pauses [player] when the activity stops being visible. The activity stays visible in
 * picture-in-picture, and it stops when the listener closes that window or turns the screen off, so
 * that no sound plays without its picture.
 */
@Composable
fun PauseWhileStopped(player: Player) {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, player) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                player.pause()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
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
fun VideoPlayerOverlay(release: Release, offline: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val app = context.applicationContext as OpenTuneApp
    val activity = remember(context) { context.findActivity() }
    var error by remember(release.id) { mutableStateOf<String?>(null) }
    var playing by remember(release.id) { mutableStateOf(false) }
    var position by remember(release.id) { mutableLongStateOf(0) }
    var duration by remember(release.id) { mutableLongStateOf(0) }
    var controls by remember(release.id) { mutableStateOf(true) }
    var loaded by remember(release.id) { mutableStateOf(false) }
    var inPip by remember { mutableStateOf(activity?.isInPictureInPictureMode == true) }
    val pauseLabel = stringResource(R.string.video_pause)
    val playLabel = stringResource(R.string.video_play)
    val playback = remember(release.id) {
        VideoPlayback(app, DebugLog.Song(release.id, "\"${release.title}\" by ${release.artist}")) {
            error = resources.getString(R.string.video_error_play)
        }
    }
    val player = playback.player
    DisposableEffect(playback) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            playback.release()
        }
    }
    PauseWhileStopped(player)
    // A phone that nobody touches turns its screen off after a while, and that pauses the video. So
    // the screen stays on while the video loads or plays, and not while it is paused, over or
    // failed.
    val stopped = rememberPlayPauseButtonState(player).showPlay
    val screenOn = error == null && (!loaded || !stopped)
    DisposableEffect(activity) {
        val listener = Consumer<androidx.core.app.PictureInPictureModeChangedInfo> {
            inPip = it.isInPictureInPictureMode
        }
        activity?.addOnPictureInPictureModeChangedListener(listener)
        onDispose { activity?.removeOnPictureInPictureModeChangedListener(listener) }
    }
    LaunchedEffect(release.id) {
        if (offline) {
            error = resources.getString(R.string.video_error_offline)
            return@LaunchedEffect
        }
        try {
            val url = app.tidal.videoUrl(release.id)
            // The player must be used on the main thread, whichever thread the network call resumed
            // on.
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                player.setMediaItem(MediaItem.fromUri(url))
                player.prepare()
                player.playWhenReady = true
                loaded = true
            }
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            context.logFault(
                io.github.yyan115.opentune.data.Fault.LOAD_FAILED,
                "music video",
                failure
            )
            error = if (failure is io.github.yyan115.opentune.core.ServiceException) {
                context.problemText(failure)
            } else {
                resources.getString(R.string.video_error_load)
            }
        }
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
        if (!playing && error == null && position == 0L) {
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
