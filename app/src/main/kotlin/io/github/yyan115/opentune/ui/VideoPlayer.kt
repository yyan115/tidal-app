package io.github.yyan115.opentune.ui

import android.app.Activity
import android.app.ActivityManager
import android.app.PictureInPictureParams
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.util.Rational
import android.window.TrustedPresentationThresholds
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.core.util.Consumer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.state.rememberPlayPauseButtonState
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.data.logLine
import io.github.yyan115.opentune.playback.pausesAtThePress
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

/** The versions of Android on which this move draws an app that kept the shape of the window. */
private val SMALL_WINDOW_FAULT =
    Build.VERSION_CODES.UPSIDE_DOWN_CAKE..Build.VERSION_CODES.VANILLA_ICE_CREAM

/**
 * Android 14 and 15 can leave the shape of the small window on an app that is opened again while it
 * goes into that window. The app then stays black, or small in a black screen, until the listener
 * goes home and back. Moving its task to the front draws it in its place, and changes nothing where
 * the screen is drawn well. A screen that shares the display with another app is left as it is.
 */
private fun Activity.drawInItsPlace() {
    if (Build.VERSION.SDK_INT !in SMALL_WINDOW_FAULT) return
    // A small window that Android reports for a screen at full size also counts as a shared one.
    if (isInMultiWindowMode && !isInPictureInPictureMode) return
    getSystemService(ActivityManager::class.java).appTasks
        .firstOrNull { it.taskInfo?.taskId == taskId }?.moveToFront()
}

/**
 * The waits before the app asks again. Android can still be moving the app when the screen comes
 * back, and Android 14 tells of no end of that movement.
 */
private val WAITS_FOR_ANDROID_MILLIS = listOf(1_000L, 2_000L)

/** Draws the app in its place again while it stays in front of the listener. */
private suspend fun Activity.drawInItsPlaceLater() {
    WAITS_FOR_ANDROID_MILLIS.forEach {
        delay(it)
        if (hasWindowFocus()) drawInItsPlace()
    }
}

/**
 * Whether Android reports that the display shows the window of [activity] whole. Of the versions
 * with the fault Android 14 does not tell this, and there the answer is always no.
 */
@Composable
private fun rememberShownWhole(activity: Activity?): Boolean {
    var whole by remember { mutableStateOf(false) }
    val view = LocalView.current
    DisposableEffect(activity, view) {
        val window = view.windowToken
        if (Build.VERSION.SDK_INT != Build.VERSION_CODES.VANILLA_ICE_CREAM ||
            activity == null || window == null
        ) {
            return@DisposableEffect onDispose {}
        }
        val report = java.util.function.Consumer<Boolean> { whole = it }
        // Half of the window, and a tenth of a second without a change.
        val enough = TrustedPresentationThresholds(0.9f, 0.5f, 100)
        activity.windowManager
            .registerTrustedPresentationListener(window, enough, activity.mainExecutor, report)
        onDispose { activity.windowManager.unregisterTrustedPresentationListener(report) }
    }
    return whole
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
    var playing by remember(player) { mutableStateOf(player.isPlaying) }
    var pauses by remember(player) { mutableStateOf(player.pausesAtThePress) }
    var position by remember(player) { mutableLongStateOf(player.currentPosition) }
    var duration by remember(player) { mutableLongStateOf(0) }
    var inPip by remember { mutableStateOf(activity?.isInPictureInPictureMode == true) }
    // Android can go on reporting the small window at full size, after a start that met the video
    // on its way into it while the screen turned. A resumed activity is not the small window.
    var stale by remember { mutableStateOf(false) }
    LifecycleResumeEffect(activity) {
        activity?.drawInItsPlace()
        stale = activity?.isInPictureInPictureMode == true
        inPip = false
        onPauseOrDispose {}
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val shownWhole = rememberShownWhole(activity)
    // Nothing more is asked once the display shows the window whole, and it is asked again when a
    // report says later that it does not. A listener who leaves the app is not brought back.
    LaunchedEffect(activity, shownWhole) {
        if (shownWhole) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { activity?.drawInItsPlaceLater() }
    }
    DisposableEffect(video) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onEvents(player: Player, events: Player.Events) {
                pauses = player.pausesAtThePress
            }
        }
        player.addListener(listener)
        playing = player.isPlaying
        pauses = player.pausesAtThePress
        onDispose { player.removeListener(listener) }
    }
    // The activity stays visible as a small window. It stops when the listener closes that window
    // or turns the screen off.
    LifecycleStartEffect(video) {
        video.shown()
        onStopOrDispose {
            // Android 17 can stop the activity for a moment on its way into the small window. It
            // tells that the window is there only after such a stop, and before any other one.
            val shrinks = activity?.isInPictureInPictureMode == true && !inPip && !stale
            video.hidden(forAMoment = shrinks || activity?.isChangingConfigurations == true)
        }
    }
    val error = video.error?.invoke(context)
    // A phone that nobody touches turns its screen off after a while, and that pauses the video. So
    // the screen stays on while the video loads or plays, and not while it is paused, over or
    // failed.
    val stopped = rememberPlayPauseButtonState(player).showPlay
    val screenOn = video.loading || (error == null && !stopped)
    DisposableEffect(activity) {
        val listener = Consumer<androidx.core.app.PictureInPictureModeChangedInfo> {
            inPip = it.isInPictureInPictureMode
            stale = false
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
    val controls = rememberVideoControls(player, playing && !inPip)
    BackHandler(onBack = onClose)

    val look = VideoLook(
        listOf(release.title, release.artist).filter(String::isNotBlank).joinToString(" · "),
        playing = pauses,
        // A video that waits for the listener at its start does not load.
        loading = video.loading || (screenOn && !playing && position == 0L),
        error = error,
        position = position,
        duration = duration
    )
    val actions = VideoActions(
        onClose = onClose,
        onSmallWindow = activity?.let { { it.enterVideoPip() } },
        onPlayPause = video::playOrPause,
        onSeek = {
            player.seekTo(it)
            position = it
        }
    )
    VideoPage(
        look,
        actions,
        controls.shown && !inPip,
        Modifier.then(if (screenOn) Modifier.keepScreenOn() else Modifier)
            .testTag("video-player").semantics { videoState = VideoState(position, playing) }
            .then(controls.tap(look.title))
    ) { ContentFrame(player, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
}
