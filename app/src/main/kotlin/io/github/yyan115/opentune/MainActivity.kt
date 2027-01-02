package io.github.yyan115.opentune

import android.app.SearchManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.SignInCallback
import io.github.yyan115.opentune.core.TidalLink
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.ui.LocalAiGate
import io.github.yyan115.opentune.ui.LocalMissingFile
import io.github.yyan115.opentune.ui.LocalNetworkEpoch
import io.github.yyan115.opentune.ui.LocalOfflineMode
import io.github.yyan115.opentune.ui.LocalPlaybackPosition
import io.github.yyan115.opentune.ui.LocalQueueTrack
import io.github.yyan115.opentune.ui.MainViewModel
import io.github.yyan115.opentune.ui.OpenTuneRoot
import io.github.yyan115.opentune.ui.OpenTuneTheme
import io.github.yyan115.opentune.ui.enterVideoPip
import io.github.yyan115.opentune.ui.rememberAiGate
import io.github.yyan115.opentune.ui.themeFor

@UnstableApi
class MainActivity : ComponentActivity() {
    private var incomingCallback by mutableStateOf<String?>(null)
    private var incomingSearch by mutableStateOf<String?>(null)
    private var incomingDownloadQueue by mutableStateOf(false)
    private var incomingPlayer by mutableStateOf(false)
    private var incomingLink by mutableStateOf<TidalLink?>(null)

    companion object {
        /** An intent with this extra opens the page of the download queue. */
        const val EXTRA_DOWNLOAD_QUEUE = "download_queue"

        /**
         * A tap on the player notification opens the full player with this action while a song is
         * loaded. It is not the action of the launcher: Android shows a stored picture of the
         * screen that was left until an app that comes back that way has drawn itself.
         */
        const val ACTION_PLAYER = "io.github.yyan115.opentune.action.PLAYER"
        private const val PLAYER_WAIT_MS = 2_000L
        private const val WAITING_LINK = "waiting_link"

        /** The longest that the drawing waits for the player, which a test can make longer. */
        @VisibleForTesting
        internal var playerWaitMs = PLAYER_WAIT_MS
    }

    override fun onStart() {
        super.onStart()
        // A turn of the phone builds the screen again and hands it what the one before it held.
        if (lastNonConfigurationInstance == null) (application as OpenTuneApp).downloads.tryAgain()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        intent.dropUnreadableExtras()
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null ||
            intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        ) {
            forgetUsedRequests(intent)
        }
        takeUp(intent, savedInstanceState)
        // The system bars are transparent and the system draws no veil behind the three buttons, so
        // that the screen shows through them on every version of Android.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            )
        )
        if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        holdDrawingForThePlayer()
        setContent {
            val model: MainViewModel = viewModel()
            val state by model.state.collectAsStateWithLifecycle()
            val networkEpoch by (application as OpenTuneApp).networkEpoch
                .collectAsStateWithLifecycle()
            LaunchedEffect(incomingSearch) {
                incomingSearch?.let {
                    model.playFromSearch(it)
                    incomingSearch = null
                }
            }
            LaunchedEffect(incomingCallback) {
                incomingCallback?.let {
                    model.completeBrowserLogin(it)
                    incomingCallback = null
                }
            }
            val preview by model.previewTheme.collectAsStateWithLifecycle()
            val themeId = preview ?: state.settings.theme
            val appTheme = themeFor(themeId, isSystemInDarkTheme())
            val dark = appTheme.dark
            // What the screen does not cover has the colour of the theme and not a fixed colour, in
            // a light theme as well as in a dark one.
            LaunchedEffect(appTheme.id) {
                window.setBackgroundDrawable(
                    android.graphics.drawable.ColorDrawable(appTheme.scheme.background.toArgb())
                )
            }
            LaunchedEffect(dark) {
                withFrameNanos { }
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            val queueTrack = remember(model) {
                { track: io.github.yyan115.opentune.core.Track, next: Boolean ->
                    model.queue(track, next)
                }
            }
            OpenTuneTheme(themeId) {
                CompositionLocalProvider(
                    LocalOfflineMode provides state.settings.offline,
                    LocalNetworkEpoch provides networkEpoch,
                    LocalPlaybackPosition provides model.position,
                    LocalQueueTrack provides queueTrack,
                    LocalMissingFile provides remember(model) { model::fileIsMissing },
                    LocalAiGate provides rememberAiGate(state.settings.allowAiContent, model)
                ) {
                    OpenTuneRoot(
                        model,
                        state,
                        showDownloadQueue = incomingDownloadQueue,
                        onDownloadQueueShown = { incomingDownloadQueue = false },
                        showPlayer = incomingPlayer,
                        onPlayerShown = { incomingPlayer = false },
                        link = incomingLink,
                        onLinkTaken = { incomingLink = null }
                    )
                }
            }
        }
    }

    /** Takes what the screen still has to do from [intent] and from what it had saved. */
    private fun takeUp(intent: Intent, saved: Bundle?) {
        // An activity that Android builds again was not opened again.
        if (saved == null) logOpening(intent)
        // A link that still waits for the first screens is not in the intent any more.
        incomingLink = saved?.getString(WAITING_LINK)?.let(TidalLink::parse)
        acceptIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        incomingLink?.let {
            outState.putString(
                WAITING_LINK,
                "https://tidal.com/${it.type.name.lowercase()}/${it.id}"
            )
        }
    }

    /** Keeps a music video visible in a small window when the listener leaves the app. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (androidx.lifecycle.ViewModelProvider(
                this
            )[MainViewModel::class.java].state.value.video != null
        ) {
            enterVideoPip()
        }
    }

    /**
     * An activity that Android builds again, or that is opened from the list of recent apps, does
     * not repeat what opened it first.
     */
    private fun forgetUsedRequests(intent: Intent) {
        intent.removeExtra(EXTRA_DOWNLOAD_QUEUE)
        intent.removeExtra(SearchManager.QUERY)
        if (intent.action == ACTION_PLAYER) intent.action = Intent.ACTION_MAIN
        if (intent.action == Intent.ACTION_VIEW &&
            intent.dataString?.let(::takenOnce) == true
        ) {
            intent.data = null
        }
    }

    /** Whether [address] is a TIDAL link or the answer of a sign-in, which are used once. */
    private fun takenOnce(address: String) =
        TidalLink.parse(address) != null || SignInCallback.supported(address)

    override fun onNewIntent(intent: Intent) {
        intent.dropUnreadableExtras()
        super.onNewIntent(intent)
        logOpening(intent)
        acceptIntent(intent)
    }

    /**
     * Writes into the debug log what opened the app. The address of a link and the words of a
     * request are not written.
     */
    private fun logOpening(incoming: Intent) {
        val link = incoming.dataString?.let(TidalLink::parse)
        (application as OpenTuneApp).debugLog.add(
            DebugLog.Category.APP,
            when {
                incoming.action == "android.media.action.MEDIA_PLAY_FROM_SEARCH" ->
                    "opened by voice request"

                link != null -> "opened by TIDAL link: ${link.type.name.lowercase()}"

                incoming.dataString?.let(
                    SignInCallback::supported
                ) == true -> "opened by sign-in answer"

                incoming.getBooleanExtra(
                    EXTRA_DOWNLOAD_QUEUE,
                    false
                ) -> "opened from download notification"

                incoming.action == ACTION_PLAYER -> "opened from player notification"

                incoming.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0 ->
                    "opened from recent apps"

                incoming.hasCategory(Intent.CATEGORY_LAUNCHER) -> "opened from launcher"

                else -> "opened from a notification or another app"
            }
        )
    }

    private fun acceptIntent(incoming: Intent) {
        if (incoming.action == "android.media.action.MEDIA_PLAY_FROM_SEARCH") {
            incomingSearch = incoming.getStringExtra(SearchManager.QUERY)
        }
        if (incoming.action == Intent.ACTION_VIEW) {
            incoming.dataString?.takeIf(SignInCallback::supported)?.let { incomingCallback = it }
            // A link of TIDAL is taken once. The activity keeps the intent that it had, as nothing
            // needs the link again.
            incoming.dataString?.let(TidalLink::parse)?.let {
                incomingLink = it
                incoming.data = null
                return
            }
            // Keep the launch action intact so lifecycle observers can identify this activity.
            // Remove only the callback data so one-time codes do not remain in its intent.
            incoming.data = null
        }
        if (incoming.getBooleanExtra(EXTRA_DOWNLOAD_QUEUE, false)) {
            incomingDownloadQueue = true
            incoming.removeExtra(EXTRA_DOWNLOAD_QUEUE)
        }
        // The tap is taken once. The activity keeps what it was started as.
        if (incoming.action == ACTION_PLAYER) {
            incomingPlayer = true
            drawnAgainBy = android.os.SystemClock.uptimeMillis() + playerWaitMs
            incoming.setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        }
        setIntent(incoming)
    }

    private var drawnAgainBy = 0L

    /**
     * Holds the drawing while a tap on the player notification waits for the player, so that the
     * app opens with the full player and shows no other screen first. The player answers within a
     * few frames. One that does not answer in [playerWaitMs] leaves the app where it was.
     */
    private fun holdDrawingForThePlayer() {
        findViewById<android.view.View>(
            android.R.id.content
        ).viewTreeObserver.addOnPreDrawListener {
            !incomingPlayer || android.os.SystemClock.uptimeMillis() > drawnAgainBy
        }
    }
}
