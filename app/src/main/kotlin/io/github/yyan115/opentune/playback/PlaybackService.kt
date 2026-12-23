package io.github.yyan115.opentune.playback

import android.app.PendingIntent
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioTrack
import android.media.audiofx.Equalizer
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationManagerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import io.github.yyan115.opentune.BuildConfig
import io.github.yyan115.opentune.MainActivity
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.OutputStop
import io.github.yyan115.opentune.core.Normalization
import io.github.yyan115.opentune.core.QueueSnapshot
import io.github.yyan115.opentune.core.RepeatPolicy
import io.github.yyan115.opentune.core.RetryBackoff
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.core.StallDetector
import io.github.yyan115.opentune.core.StallPolicy
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.kilohertz
import io.github.yyan115.opentune.core.label
import io.github.yyan115.opentune.data.AccountHolder
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.DebugLog.Category
import io.github.yyan115.opentune.data.DebugReport
import io.github.yyan115.opentune.data.DownloadRequests
import io.github.yyan115.opentune.data.Fault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Custom commands that the app sends to the playback service, and what a controller may do. */
@UnstableApi
object PlaybackCommands {
    val SleepTimer = SessionCommand("opentune.sleep", Bundle.EMPTY)

    /**
     * Shuffles the tracks after the current one, as when shuffle is turned on. Sent after a new
     * queue was set while shuffle is on.
     */
    val Reshuffle = SessionCommand("opentune.reshuffle", Bundle.EMPTY)

    /**
     * Brings back the saved queue when the player is empty. Sent when the screen connects to the
     * player.
     */
    val Restore = SessionCommand("opentune.restore", Bundle.EMPTY)

    /** The answer to [Restore]: whether the saved queue came back. */
    const val RESULT_RESTORED = "restored"
    const val ARG_MINUTES = "minutes"
    const val ARG_END_OF_TRACK = "endOfTrack"
    const val EXTRA_ENDS_AT = "sleepEndsAt"
    const val EXTRA_AT_TRACK_END = "sleepAtTrackEnd"

    /**
     * The commands of the player that every controller gets, such as the notification, a car, a
     * watch, a Bluetooth device, an assistant and the screen of the app.
     *
     * No controller may change the sound. Another speed or volume of the player alters the samples,
     * also on a bit-perfect connection. Other audio attributes take the sound off that connection,
     * and the selection of the tracks can ask for audio offload or turn the sound off. The app
     * neither shows nor sets any of them, so a listener could neither see nor undo such a change in
     * the app, and it would stay for every later song. That holds with every output, so the
     * commands do not depend on the setting for bit-perfect output.
     *
     * The volume keys, a car and a watch change the volume of the phone through Android and not
     * through the player.
     */
    val ofThePlayer: Player.Commands =
        MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon().removeAll(
            Player.COMMAND_SET_SPEED_AND_PITCH,
            Player.COMMAND_SET_VOLUME,
            Player.COMMAND_SET_AUDIO_ATTRIBUTES,
            Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS
        ).build()
}

@UnstableApi
class PlaybackService : MediaLibraryService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var session: MediaLibrarySession? = null
    private val tree by lazy { BrowseTree(app) }
    private val requests by lazy { SessionRequests(app.debugLog, scope) }
    private lateinit var resumption: QueueResumption
    private lateinit var autoplay: AutoplayListener
    private val notifications by lazy {
        var shown = notificationNumber.current
        DefaultMediaNotificationProvider.Builder(this).setNotificationIdProvider {
            val number = notificationNumber.current
            // A queue that is emptied and filled again in one step gets a new number while the
            // notification before it still shows.
            if (number != shown) {
                getSystemService(android.app.NotificationManager::class.java).cancel(shown)
            }
            number.also { shown = it }
        }.build()
    }
    private val foreground by lazy {
        EarlyForeground(this, notifications) { notificationNumber.current }
    }
    private lateinit var app: OpenTuneApp
    private lateinit var player: ExoPlayer
    private var equalizer: Equalizer? = null
    private var equalizerSession = C.AUDIO_SESSION_ID_UNSET
    private var sleepJob: Job? = null
    private var sleepAtTrackEnd = false

    /** The bit-perfect setting of Android 14 and later, or null on older versions. */
    private val bitPerfect: BitPerfectControl? get() = if (Build.VERSION.SDK_INT >= 34) {
        app.mixerPort?.let(::controlOf) ?: androidBitPerfect
    } else {
        null
    }
    private val androidBitPerfect: BitPerfectControl? by lazy {
        if (Build.VERSION.SDK_INT >= 34) {
            controlOf(AndroidMixerPort(audioManager) { mediaAttributes })
        } else {
            null
        }
    }
    private fun controlOf(port: MixerPort) = BitPerfectControl(port, {
        app.debugLog.add(Category.AUDIO, it, streamSong())
    }, ::bitPerfectOn)
    private val mediaAttributes: android.media.AudioAttributes by lazy {
        android.media.AudioAttributes.Builder().setUsage(
            android.media.AudioAttributes.USAGE_MEDIA
        ).setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build()
    }
    private fun bitPerfectOn() = Build.VERSION.SDK_INT >= 34 && app.settings.state.value.bitPerfect
    private fun waitsForTheVideo() = bitPerfectOn() && app.videoPlays
    private var bitPerfectWas = false
    private val stall = StallDetector()
    private val stallPolicy = StallPolicy()

    /** The renderer of the player, which knows the song that its output plays. */
    @Volatile private var audioRenderer: OpenTuneAudioRenderer? = null

    /** The output that opened last, read when it stands still. */
    @Volatile private var lastOutput: OpenedOutput? = null

    /**
     * A bit-perfect connection that failed for the output that the player asked for, until the
     * player reports the failure.
     */
    @Volatile private var bitPerfectFailure: BitPerfectFailure? = null

    /**
     * [label] is the format of the song, such as "24-bit 96 kHz". [offered] is false when Android
     * has no bit-perfect format for it, and [reducedTo] is the number of bits when the phone
     * returns the song with fewer than it holds. No other try changes either.
     */
    private data class BitPerfectFailure(
        val dac: Dac,
        val label: String,
        val offered: Boolean = true,
        val reducedTo: Int? = null
    )

    /**
     * Frames that Android had played, by second, while the player played: what the log shows when
     * the output stands still.
     */
    private val playedFrames = ArrayDeque<Long>()

    /** The song whose audio reaches the output now, for the lines of the log about the output. */
    private fun streamSong(): DebugLog.Song? =
        (audioRenderer?.song ?: player.currentMediaItem)?.let(::loggedSong)

    private val shuffled by lazy {
        ShuffledQueue(
            player,
            scope,
            { app.settings.state.value.avoidRepeatMinutes },
            app.library::playedSince,
            { app.debugLog.add(Category.QUEUE, it) }
        )
    }
    private val audioManager by lazy { getSystemService(AudioManager::class.java) }
    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) =
            devicesChanged(addedDevices, "connected")
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) =
            devicesChanged(removedDevices, "disconnected")
    }

    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private var retryJob: Job? = null
    private val backoff = RetryBackoff()

    // The tracks in a row that could not play and were skipped. A queue in which nothing plays, for
    // example after the account signed out, does not run through.
    private var skipped = 0
    private val playbackPreferences by lazy { getSharedPreferences("playback", MODE_PRIVATE) }
    private var saveJob: Job? = null
    private var queueHeld = false

    // Each write of the queue has a number, and a write that a later one has overtaken is dropped,
    // so that an older queue never replaces a newer one.
    private val writeLock = Any()
    private var snapshotsTaken = 0L
    private var snapshotsWritten = 0L
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val error = player.playerError ?: return
            if (isTransient(error)) {
                android.util.Log.i("OpenTune", "Network is back, preparing the player again")
                app.debugLog.add(Category.PLAYER, "network back: retrying song")
                backoff.reset()
                player.prepare()
            }
        }
    }

    // Listening time of the current track, for the history and for scrobbling.
    private var listenedTrack: Track? = null
    private var listenStartedAt = 0L
    private var listenedMs = 0L
    private var playingSince = 0L

    /** The songs that were on the device when the last account went, or null before that. */
    private var songsThatStayed: Set<String>? = null

    /** The songs of TIDAL that are not on the device leave the queue with the account. */
    private val accountHolder = AccountHolder { onDevice ->
        songsThatStayed = onDevice
        val removed = player.removeSongsOfAccount(onDevice)
        if (removed > 0) {
            app.debugLog.add(Category.QUEUE, "$removed songs removed: signed out of TIDAL")
        }
        // The queue that the player holds now is saved at once. A saved queue that did not reach
        // the player goes as a whole.
        if (removed > 0) audioRenderer?.forgetSong()
        // The player tells every controller that connects which song was there before the last
        // jump. A jump to where it stands takes the place of the one that left the song.
        if (removed > 0 && !player.playWhenReady) player.seekTo(player.currentPosition)
        val saving = if (player.mediaItemCount > 0) saveQueue(wait = false) else dropSavedQueue()
        autoplay.end()
        val answering = requests.end()
        scope.launch {
            saving?.join()
            answering.join()
        }
    }

    override fun onCreate() {
        super.onCreate()
        app = application as OpenTuneApp
        app.debugLog.add(Category.APP, "playback service started")
        setMediaNotificationProvider(notifications)
        // A phone that failed the check of the 24-bit output stays on 16-bit until its system build
        // or the version of the app changes. The song that failed starts again at once.
        OutputPolicy.state = OutputPolicyState(
            PreferencesStore(getSharedPreferences("output", MODE_PRIVATE)),
            checkedBuild(Build.FINGERPRINT, BuildConfig.VERSION_CODE)
        ).also { policy ->
            policy.restore()
            policy.onBlocked = { reason ->
                Handler(Looper.getMainLooper()).post { restartAfterBlockedOutput(reason) }
            }
        }
        val outputs = PlatformOutputs(
            { bitPerfect },
            ::outputOpened,
            outputEvents,
            { app.audioOutputs(it) },
            waits = ::waitsForTheVideo
        )
        val renderers = OpenTuneRenderers(
            this,
            outputs::build,
            ::streamConfigured,
            refuse = outputs::refusal,
            rendererBuilt = { audioRenderer = it },
            stands = outputs::stands
        )
        player = buildOpenTunePlayer(this, renderers, OpenTuneSourceFactory(app))
        player.addListener(shuffled)
        player.addAnalyticsListener(PlaybackLog(app.debugLog, ::loggedSong))
        autoplay = AutoplayListener(app, player, scope)
        player.addListener(autoplay)
        resumption = QueueResumption(app, player, scope)
        player.addListener(object : Player.Listener {
            // A queue can come from the app, from a car, from a headset or from the last session.
            // Whatever its origin, it holds no track that the listener does not allow.
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                    keepAiOutOfTheQueue()
                    // A song of an account that is gone can arrive late, on whatever way.
                    songsThatStayed?.let(player::removeSongsOfAccount)
                }
                // An empty player has no notification, so the next one is a new one.
                if (timeline.isEmpty) notificationNumber.next()
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                backoff.reset()
                finishListening()
                val track = mediaItem?.let(::trackOf)
                if (track != null) {
                    scope.launch(Dispatchers.IO) {
                        runCatching { app.library.played(track) }.onFailure {
                            app.debugLog.fault(
                                Fault.LIBRARY_WRITE_FAILED,
                                "recently played",
                                it,
                                DebugLog.song(track)
                            )
                        }
                    }
                    startListening(track)
                }
                applyNormalization()
                stallPolicy.songChanged()
                stall.reset(SystemClock.elapsedRealtime())
                updateWidget(reloadArtwork = true)
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    playingSince = SystemClock.elapsedRealtime()
                } else if (playingSince != 0L) {
                    listenedMs += SystemClock.elapsedRealtime() - playingSince
                    playingSince = 0
                }
                updateWidget()
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) finishListening()
                if (playbackState == Player.STATE_READY) {
                    retryJob?.cancel()
                    backoff.reset()
                    skipped = 0
                }
            }
            override fun onEvents(player: Player, events: Player.Events) {
                // An empty queue is written once, when the listener empties a queue, so that the
                // next start does not bring it back. A service that starts with an empty queue
                // leaves the saved one for [QueueResumption] to bring back.
                if (player.mediaItemCount > 0) {
                    queueHeld = true
                    saveQueueSoon()
                } else if (queueHeld) {
                    queueHeld = false
                    saveJob?.cancel()
                    saveQueue(wait = false)
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                val song = player.currentMediaItem?.let(::loggedSong)
                val failure = reducedOf(error) ?: bitPerfectFailure ?: bitPerfectOutputFailed(error)
                if (failure != null) {
                    bitPerfectFailure = null
                    bitPerfectFailed(failure, error, song)
                    return
                }
                val transient = isTransient(error)
                android.util.Log.w(
                    "OpenTune",
                    "Playback error ${error.errorCodeName}, transient=$transient, " +
                        "chain=${generateSequence<Throwable>(error) { it.cause }
                            .joinToString(" > ") { it.javaClass.simpleName }}"
                )
                app.debugLog.fault(
                    Fault.PLAYBACK_ERROR,
                    "${error.errorCodeName}, ${if (transient) "retrying" else "skipping"}",
                    error,
                    song
                )
                if (transient) scheduleRetry() else skipUnplayable()
            }
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                // Effects of the phone and of other apps attach to the session, so its number shows
                // which of them reach this audio.
                app.debugLog.add(Category.AUDIO, "audio session $audioSessionId")
                applyEqualizer()
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady &&
                    reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM &&
                    sleepAtTrackEnd
                ) {
                    clearSleepTimer()
                }
                // The listener asked to play, so a failure after this starts with the shortest
                // wait.
                if (playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
                    backoff.reset()
                }
            }
        })
        app.sources.onGains = { id ->
            Handler(Looper.getMainLooper()).post {
                if (player.currentMediaItem?.mediaId == id) {
                    applyNormalization()
                }
            }
        }
        // Android keeps the setting of an earlier run of the app, which is removed before anything
        // plays.
        bitPerfect?.release()
        bitPerfectWas = bitPerfectOn()
        scope.launch {
            app.settings.state.collect {
                AudioSpectrum.enabled = it.visualizer
                applyNormalization()
                applyEqualizer()
                applyBitPerfectChange()
                keepAiOutOfTheQueue()
            }
        }
        scope.launch {
            while (true) {
                delay(1_000)
                checkStalledOutput()
            }
        }
        scope.launch { app.scrobbler.flush() }
        app.account.add(accountHolder)
        // A car keeps the lists that it has read, so it is told to read them again.
        scope.launch {
            app.account.forgotten.drop(1).collect {
                BrowseTree.LISTS.forEach { list ->
                    session?.notifyChildrenChanged(list, Int.MAX_VALUE, null)
                }
            }
        }
        // The position moves without an event, so it is written about every ten seconds while the
        // player plays.
        scope.launch {
            while (true) {
                delay(10_000)
                if (player.isPlaying) saveQueue(wait = false)
            }
        }
        audioManager.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
        runCatching {
            connectivity.registerDefaultNetworkCallback(
                networkCallback,
                Handler(Looper.getMainLooper())
            )
        }
            .onFailure {
                app.debugLog.add(
                    Category.NET,
                    "network not watched by the player: ${DebugLog.describe(it)}"
                )
            }

        // The player notification, the lock screen and the media controls of Android open the full
        // player of the song.
        val activity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_PLAYER),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        // A session id is unique in the app, so the session of a service that Android dropped
        // without ending it would stop this one from starting.
        openSession?.let { leftover ->
            app.debugLog.add(Category.APP, "session of an earlier player service released")
            leftover.player.release()
            leftover.release()
        }
        val controlled = SessionPlayer(
            player,
            scope,
            restoreQueue = { resumption.restore() },
            beforePlaying = { item ->
                session?.let { foreground.enter(it, item.mediaMetadata) }
            },
            nothingToPlay = { foreground.endWithoutPlaying() }
        )
        session = MediaLibrarySession.Builder(
            this,
            controlled,
            object : MediaLibrarySession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo
                ): MediaSession.ConnectionResult {
                    if (controller.packageName != packageName && !controller.isTrusted &&
                        !hasNotificationAccess(controller)
                    ) {
                        app.debugLog.add(
                            Category.CTRL,
                            "controller refused: ${who(
                                session,
                                controller
                            )}, not trusted by Android"
                        )
                        return MediaSession.ConnectionResult.reject()
                    }
                    app.debugLog.add(
                        Category.CTRL,
                        "controller connected: ${who(session, controller)}"
                    )
                    val commands =
                        MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
                            .buildUpon().add(
                                PlaybackCommands.SleepTimer
                            ).add(PlaybackCommands.Reshuffle).add(PlaybackCommands.Restore).build()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder()
                        .setAvailableSessionCommands(commands)
                        .setAvailablePlayerCommands(PlaybackCommands.ofThePlayer).build()
                }

                override fun onDisconnected(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo
                ) {
                    app.debugLog.add(
                        Category.CTRL,
                        "controller disconnected: ${who(session, controller)}"
                    )
                }

                @Deprecated(
                    "Media3 asks here before a command runs, which is where it is written down"
                )
                override fun onPlayerCommandRequest(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    playerCommand: Int
                ): Int {
                    PlaybackLog.command(playerCommand)?.let {
                        app.debugLog.add(Category.CTRL, "$it from ${who(session, controller)}")
                    }
                    // The limit of songs that fail in a row stops a queue that cannot play. A song
                    // that the listener then chooses starts the count again, so that its queue
                    // skips a song that cannot play, as any queue does.
                    if (PlaybackLog.choosesWhatPlays(playerCommand)) skipped = 0
                    return SessionResult.RESULT_SUCCESS
                }

                override fun onMediaButtonEvent(
                    session: MediaSession,
                    controllerInfo: MediaSession.ControllerInfo,
                    intent: Intent
                ): Boolean {
                    val key = androidx.core.content.IntentCompat.getParcelableExtra(
                        intent,
                        Intent.EXTRA_KEY_EVENT,
                        android.view.KeyEvent::class.java
                    )
                    if (key != null && key.action == android.view.KeyEvent.ACTION_DOWN &&
                        key.repeatCount == 0
                    ) {
                        app.debugLog.add(
                            Category.CTRL,
                            "button ${android.view.KeyEvent.keyCodeToString(
                                key.keyCode
                            ).removePrefix("KEYCODE_")} from ${who(session, controllerInfo)}"
                        )
                    }
                    if (key != null && key.action == android.view.KeyEvent.ACTION_DOWN &&
                        key.keyCode in PLAY_PAUSE_BUTTONS
                    ) {
                        controlled.beforePlayPauseButton()
                    }
                    if (intent.getBooleanExtra(
                            MediaNotification.NOTIFICATION_DISMISSED_EVENT_KEY,
                            false
                        )
                    ) {
                        notificationNumber.next()
                    }
                    return false
                }

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle
                ): ListenableFuture<SessionResult> {
                    when (customCommand.customAction) {
                        PlaybackCommands.SleepTimer.customAction -> setSleepTimer(
                            args.getInt(PlaybackCommands.ARG_MINUTES, 0),
                            args.getBoolean(PlaybackCommands.ARG_END_OF_TRACK, false)
                        )

                        PlaybackCommands.Reshuffle.customAction -> shuffled.shuffleUpcoming()

                        PlaybackCommands.Restore.customAction -> return resumption.restoreIfEmpty()

                        else -> return Futures.immediateFuture(
                            SessionResult(androidx.media3.session.SessionError.ERROR_NOT_SUPPORTED)
                        )
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                override fun onPlaybackResumption(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    isForPlayback: Boolean
                ) = resumption.resume(isForPlayback)

                override fun onGetLibraryRoot(
                    session: MediaLibrarySession,
                    browser: MediaSession.ControllerInfo,
                    params: LibraryParams?
                ): ListenableFuture<LibraryResult<MediaItem>> =
                    Futures.immediateFuture(LibraryResult.ofItem(tree.root(), params))

                override fun onGetItem(
                    session: MediaLibrarySession,
                    browser: MediaSession.ControllerInfo,
                    mediaId: String
                ): ListenableFuture<LibraryResult<MediaItem>> =
                    requests.later("item for ${who(session, browser)}") {
                        withContext(Dispatchers.IO) { tree.item(mediaId) }
                            ?.let { LibraryResult.ofItem(it, null) }
                            ?: LibraryResult.ofError(
                                androidx.media3.session.SessionError.ERROR_BAD_VALUE
                            )
                    }

                override fun onGetChildren(
                    session: MediaLibrarySession,
                    browser: MediaSession.ControllerInfo,
                    parentId: String,
                    page: Int,
                    pageSize: Int,
                    params: LibraryParams?
                ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
                    requests.later("list for ${who(session, browser)}") {
                        val items = carList("list ${parentId.substringBefore(':')}") {
                            tree.children(parentId)
                        }
                        val from = (page * pageSize).coerceAtMost(items.size)
                        LibraryResult.ofItemList(
                            ImmutableList.copyOf(
                                items.subList(from, (from + pageSize).coerceAtMost(items.size))
                            ),
                            params
                        )
                    }

                override fun onSearch(
                    session: MediaLibrarySession,
                    browser: MediaSession.ControllerInfo,
                    query: String,
                    params: LibraryParams?
                ): ListenableFuture<LibraryResult<Void>> {
                    requests.later("search for ${who(session, browser)}") {
                        session.notifySearchResultChanged(
                            browser,
                            query,
                            carList("search") { tree.search(query) }.size,
                            params
                        )
                    }
                    return Futures.immediateFuture(LibraryResult.ofVoid())
                }

                override fun onGetSearchResult(
                    session: MediaLibrarySession,
                    browser: MediaSession.ControllerInfo,
                    query: String,
                    page: Int,
                    pageSize: Int,
                    params: LibraryParams?
                ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
                    requests.later("search results for ${who(session, browser)}") {
                        val items = carList("search results") { tree.search(query) }
                        val from = (page * pageSize).coerceAtMost(items.size)
                        LibraryResult.ofItemList(
                            ImmutableList.copyOf(
                                items.subList(from, (from + pageSize).coerceAtMost(items.size))
                            ),
                            params
                        )
                    }

                /**
                 * A car or another controller that picks one song of a list plays the whole list
                 * from that song, as the phone does. Any other request, such as a spoken one, goes
                 * through [onAddMediaItems].
                 */
                override fun onSetMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                    startIndex: Int,
                    startPositionMs: Long
                ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    val picked = mediaItems.singleOrNull()?.mediaId?.let(BrowseTree::entry)
                        ?: return super.onSetMediaItems(
                            mediaSession,
                            controller,
                            mediaItems,
                            startIndex,
                            startPositionMs
                        )
                    return requests.later("song picked by ${who(mediaSession, controller)}") {
                        val list =
                            withContext(Dispatchers.IO) { tree.queue(picked.first, picked.second) }
                        if (list == null) {
                            app.debugLog.add(
                                Category.CTRL,
                                "song picked by ${who(
                                    mediaSession,
                                    controller
                                )}: not in its list any more, playing it alone"
                            )
                            val alone =
                                withContext(Dispatchers.IO) { tree.resolve(mediaItems.single()) }
                            MediaSession.MediaItemsWithStartPosition(
                                listOf(alone),
                                0,
                                startPositionMs
                            )
                        } else {
                            app.debugLog.add(
                                Category.CTRL,
                                "song picked by ${who(
                                    mediaSession,
                                    controller
                                )}: playing its list of ${list.first.size} from #${list.second + 1}"
                            )
                            MediaSession.MediaItemsWithStartPosition(
                                list.first,
                                list.second,
                                startPositionMs
                            )
                        }
                    }
                }

                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>
                ): ListenableFuture<MutableList<MediaItem>> =
                    requests.later("music requested by ${who(mediaSession, controller)}") {
                        val expanded = withContext(Dispatchers.IO) {
                            mediaItems.flatMap { item ->
                                val query = item.requestMetadata.searchQuery
                                // A spoken request such as "play Nujabes" arrives as a search
                                // query.
                                if ((query != null && item.mediaId.isBlank()) || (
                                        query != null && item.localConfiguration == null &&
                                            tree.item(item.mediaId) == null
                                        )
                                ) {
                                    runCatching { tree.search(query) }.getOrElse {
                                        if (it is kotlinx.coroutines.CancellationException) throw it
                                        app.debugLog.fault(
                                            Fault.SEARCH_FAILED,
                                            "voice request from ${who(mediaSession, controller)}",
                                            it
                                        )
                                        emptyList()
                                    }
                                } else {
                                    listOf(tree.resolve(item))
                                }
                            }
                        }
                        if (controller.packageName != packageName) {
                            app.debugLog.add(
                                Category.CTRL,
                                "music requested by ${who(
                                    mediaSession,
                                    controller
                                )}: ${expanded.size} songs"
                            )
                        }
                        expanded.toMutableList()
                    }
            }
        ).setSessionActivity(activity).build().also { openSession = it }
    }

    private var widgetCover: Job? = null
    private val widgetLock = Any()

    /** Writes what the home screen widget shows. A new cover is fetched in the background. */
    private fun updateWidget(reloadArtwork: Boolean = false) {
        val track = player.currentMediaItem?.let(::trackOf)
        WidgetState.write(
            this,
            track?.let { WidgetState.Snapshot(it.title, it.artist, player.isPlaying) }
        )
        NowPlayingWidget.refresh(this)
        if (!reloadArtwork) return
        val artwork = track?.artwork
        widgetCover?.cancel()
        widgetCover = scope.launch(Dispatchers.IO) {
            val bytes = artwork?.takeIf {
                it.startsWith("https://") || it.startsWith("file:")
            }?.let { address ->
                runCatching {
                    if (address.startsWith("file:")) {
                        java.io.File(android.net.Uri.parse(address).path.orEmpty()).readBytes()
                    } else {
                        app.http.newCall(
                            okhttp3.Request.Builder().url(address).build()
                        ).execute().use { response ->
                            if (response.isSuccessful) {
                                response.body.bytes()
                            } else {
                                app.debugLog.fault(
                                    Fault.WIDGET_FAILED,
                                    "cover not fetched: HTTP ${response.code}"
                                )
                                null
                            }
                        }
                    }
                }.onFailure {
                    app.debugLog.fault(Fault.WIDGET_FAILED, "cover not fetched", it)
                }.getOrNull()
            }
            // The cover of an earlier song can arrive after the one of this song.
            runCatching {
                synchronized(widgetLock) {
                    if (isActive) WidgetState.saveArtwork(this@PlaybackService, bytes)
                }
            }.onFailure { app.debugLog.fault(Fault.WIDGET_FAILED, "cover not saved", it) }
            withContext(Dispatchers.Main) { NowPlayingWidget.refresh(this@PlaybackService) }
        }
    }

    private var removingAiItems = false

    /**
     * While the listener does not allow AI content, takes the tracks that TIDAL marks as
     * AI-generated out of the queue. The player tells its listeners of every removal at once, and
     * this is one of them, so a call that arrives while the removal runs does nothing: the removal
     * that runs takes them all.
     */
    private fun keepAiOutOfTheQueue() {
        if (removingAiItems || app.settings.state.value.allowAiContent) return
        removingAiItems = true
        val before = player.mediaItemCount
        try {
            player.removeAiItems()
        } finally {
            removingAiItems = false
        }
        val removed = before - player.mediaItemCount
        if (removed > 0) {
            app.debugLog.add(Category.QUEUE, "$removed AI songs removed: AI content off")
        }
    }

    private fun loggedSong(item: MediaItem): DebugLog.Song =
        trackOf(item)?.let(DebugLog::song) ?: DebugLog.Song(item.mediaId, "(no details)")

    /**
     * Whether a controller that the media library calls untrusted is a hidden app with notification
     * access, such as the app of a watch.
     */
    private fun hasNotificationAccess(controller: MediaSession.ControllerInfo): Boolean =
        isHiddenAppWithNotificationAccess(
            name = controller.packageName,
            withNotificationAccess = NotificationManagerCompat.getEnabledListenerPackages(this),
            visibleAppsOfCaller = packageManager.getPackagesForUid(
                controller.uid
            )?.toList().orEmpty()
        )

    private fun who(session: MediaSession, controller: MediaSession.ControllerInfo) = when {
        session.isMediaNotificationController(controller) -> "the notification"
        controller.packageName == packageName -> "the app"
        else -> controller.packageName
    }

    private fun trackOf(item: MediaItem): Track? = item.readTrack(app.debugLog)

    /**
     * The output stopped a stream that the decoder would have played as noise. Nothing was played.
     * The song starts again where it was, and this time the decoder is not asked for float samples.
     */
    private fun restartAfterBlockedOutput(reason: String) {
        android.util.Log.w("OpenTune", "24-bit output stopped: $reason")
        app.debugLog.fault(
            Fault.OUTPUT_FLOAT_REJECTED,
            "$reason, restarting with 16-bit decoding",
            song = streamSong()
        )
        restartOutput()
    }

    private fun restartOutput() = player.reopenOutput()

    /**
     * A bit-perfect connection failed: the phone returns the song with fewer bits than it holds,
     * Android has no format for the song, refused the format, the output did not open in it, or it
     * opened and then stopped taking the audio. The output opens again once for a song, unless the
     * phone or Android has no way to carry it whole. When that fails as well, playback pauses and
     * the app says so. The song never plays through the mixer of Android in place of the
     * connection.
     */
    private fun bitPerfectFailed(
        failure: BitPerfectFailure,
        error: PlaybackException,
        song: DebugLog.Song?
    ) {
        val label = failure.label
        if (failure.reducedTo != null) {
            app.debugLog.fault(
                Fault.BIT_PERFECT_REDUCED,
                "this phone returns $label with ${failure.reducedTo} bits, " +
                    "${failure.dac.name} plays",
                song = song
            )
            stopFor(OutputStop.BitPerfectReduced(label))
            return
        }
        if (!failure.offered) {
            app.debugLog.fault(
                Fault.BIT_PERFECT_UNAVAILABLE,
                "no $label format on ${failure.dac.name}",
                song = song
            )
            stopFor(OutputStop.BitPerfectUnavailable(label))
            return
        }
        when (stallPolicy.stalled(player.currentMediaItem?.mediaId.orEmpty())) {
            StallPolicy.Action.RESTART -> {
                app.debugLog.add(
                    Category.AUDIO,
                    "bit-perfect output reopens once: ${error.errorCodeName}",
                    song
                )
                restartOutput()
            }

            StallPolicy.Action.GIVE_UP -> {
                app.debugLog.fault(
                    Fault.BIT_PERFECT_FAILED,
                    "$label on ${failure.dac.name}, ${error.errorCodeName}",
                    song = song
                )
                stopFor(OutputStop.BitPerfect(label))
            }
        }
    }

    /** The failure that [error] reports when a song was turned down as reduced, or null. */
    private fun reducedOf(error: PlaybackException): BitPerfectFailure? =
        generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<BitPerfectReducedException>()
            .firstOrNull()
            ?.let { BitPerfectFailure(it.dac, it.label, reducedTo = it.bits) }

    /**
     * Pauses and says why. The device is left as it was before the app asked for anything, so that
     * other apps can use it.
     */
    private fun stopFor(stop: OutputStop) {
        bitPerfect?.release()
        player.pause()
        app.outputStopped.value = stop
    }

    /**
     * A bit-perfect output that Android opened and that then fails to take the audio, as an output
     * does when the USB DAC stops responding. Such a failure is one of the bit-perfect connection
     * and not of the song, so the song is not skipped as one that cannot play. Null for any other
     * error.
     */
    private fun bitPerfectOutputFailed(error: PlaybackException): BitPerfectFailure? {
        if (error.errorCode != PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED &&
            error.errorCode != PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED
        ) {
            return null
        }
        val format = lastOutput?.bitPerfect ?: return null
        val dac = connectedDac() ?: return null
        return BitPerfectFailure(Dac(dac.id, dac.productName.toString()), format.label())
    }

    /**
     * What the provider of the outputs reports beside the outputs: the wait for earlier outputs and
     * a bit-perfect connection that failed.
     */
    private val outputEvents = object : BitPerfectOutputProvider.Events {
        override fun releasesAwaited(ms: Long, released: Boolean) = app.debugLog.add(
            Category.AUDIO,
            if (released) {
                "earlier output released after $ms ms"
            } else {
                "earlier output still releasing after $ms ms"
            },
            streamSong()
        )

        override fun bitPerfectFailed(
            dac: Dac,
            format: io.github.yyan115.opentune.core.DacFormat,
            reason: String,
            cause: Throwable?
        ) {
            bitPerfectFailure = BitPerfectFailure(dac, format.label())
            app.debugLog.fault(
                Fault.BIT_PERFECT_REFUSED,
                "${format.label()} on ${dac.name}: $reason",
                cause,
                streamSong()
            )
        }

        override fun bitPerfectUnavailable(dac: Dac, songBits: Int, sampleRate: Int) {
            bitPerfectFailure = BitPerfectFailure(
                dac,
                io.github.yyan115.opentune.core.formatLabel(songBits, sampleRate),
                offered = false
            )
        }
    }

    /** A USB DAC that is connected, or null. Bit-perfect output only concerns such a device. */
    private fun connectedDac(): AudioDeviceInfo? =
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { PlaybackPath.kind(it.type) == OutputDevice.USB }

    private fun applyBitPerfectChange() {
        val on = bitPerfectOn()
        if (on == bitPerfectWas) return
        bitPerfectWas = on
        if (!on) bitPerfect?.release()
        // The setting changes only what goes to a USB DAC. Without one the output stays open, so
        // the music does not stop.
        val dac = connectedDac()
        app.debugLog.add(
            Category.AUDIO,
            "bit-perfect setting ${if (on) "on" else "off"}: " + if (dac != null) {
                "output reopens for ${dac.productName}"
            } else {
                "no USB DAC, output kept"
            }
        )
        if (dac != null) restartOutput()
    }

    private fun devicesChanged(devices: Array<out AudioDeviceInfo>, change: String) {
        devices.filter { it.isSink }.forEach { device ->
            val name = DebugReport.device(device.type, device.productName) ?: return@forEach
            val formats = if (change == "connected" &&
                PlaybackPath.kind(device.type) == OutputDevice.USB
            ) {
                DebugReport.formatsOf(audioManager, device.id)
            } else {
                null
            }
            app.debugLog.add(Category.AUDIO, "$name $change" + formats?.let { ": $it" }.orEmpty())
        }
        val kinds = devices.filter { it.isSink }.map { PlaybackPath.kind(it.type) }.filter {
            it != OutputDevice.OTHER
        }.distinct()
        if (PlaybackPath.state.value != null) describeDevice()
        // A bit-perfect connection is set up when an output opens, so a USB device that comes or
        // goes needs a new output.
        if (OutputDevice.USB in kinds && bitPerfectOn()) {
            app.debugLog.add(Category.AUDIO, "output reopens for the USB device")
            restartOutput()
        }
    }

    private fun describeDevice() {
        val device = PlaybackPath.device(audioManager, mediaAttributes) {
            app.debugLog.add(Category.AUDIO, "output device unreadable: ${DebugLog.describe(it)}")
        }
        val kind = device?.let { PlaybackPath.kind(it.type) }
        val formats = if (Build.VERSION.SDK_INT >= 34 && device != null &&
            kind == OutputDevice.USB
        ) {
            AndroidMixerPort(audioManager) { mediaAttributes }.offered(Dac(device.id, ""))
        } else {
            emptyList()
        }
        PlaybackPath.change {
            it.copy(
                device = kind,
                deviceName = device?.productName?.toString().orEmpty(),
                formats = formats
            )
        }
    }

    /** What the decoder returns for the stream that begins. Called on the thread of the player. */
    private fun streamConfigured(sourceBits: Int?, decoderEncoding: Int) {
        val decoder = BitPerfectOutputProvider.bitsOf(decoderEncoding)
        PlaybackPath.change { it.copy(sourceBits = sourceBits ?: decoder, decoderBits = decoder) }
    }

    /** An output opened. Called on the thread of the player. */
    private fun outputOpened(opened: OpenedOutput) {
        lastOutput = opened
        bitPerfectFailure = null
        synchronized(playedFrames) { playedFrames.clear() }
        PlaybackPath.change {
            it.copy(
                outputBits = BitPerfectOutputProvider.bitsOf(opened.encoding),
                outputRate = opened.sampleRate,
                bitPerfect = opened.bitPerfect != null
            )
        }
        val item = audioRenderer?.song ?: player.currentMediaItem
        val routed = opened.output.audioTrack()?.let(OutputReads::device)
        Handler(Looper.getMainLooper()).post {
            describeDevice()
            val path = PlaybackPath.state.value ?: return@post
            val track = item?.let(::trackOf)
            // Where the song comes from is read in the library, off the main thread.
            scope.launch(Dispatchers.IO) {
                val origin = when {
                    track == null -> null
                    track.isFile -> "local file"
                    app.library.get(track.id)?.onDevice == true -> "download"
                    else -> "TIDAL"
                }
                val codec = track?.let {
                    app.sources.quality(it.id) ?: it.quality
                }?.substringBefore('·')?.trim()?.ifBlank { null }
                val source = listOfNotNull(
                    codec,
                    path.sourceBits?.let { "$it-bit" },
                    "${kilohertz(opened.sampleRate)} kHz"
                ).joinToString(" ") + origin?.let { " from $it" }.orEmpty()
                app.debugLog.add(
                    Category.AUDIO,
                    "output opened in ${opened.tookMs} ms: " + listOfNotNull(
                        source,
                        "sent as ${path.outputBits}-bit",
                        if (path.bitPerfect) "bit-perfect" else "mixer",
                        routed ?: path.device?.name?.lowercase()?.let { "$it (expected)" }
                    ).joinToString(", "),
                    item?.let(::loggedSong)
                )
            }
        }
    }

    /** The track of Android under an output of the player, when it has one. */
    private fun AudioOutput.audioTrack(): AudioTrack? = when (this) {
        is androidx.media3.exoplayer.audio.AudioTrackAudioOutput -> audioTrack
        is ConvertingOutput -> device.audioTrack()
        else -> null
    }

    /**
     * What Android says about the output that opened last: the frames it played in the last
     * seconds, its dry runs and its device.
     */
    private fun outputReport(): String {
        val track = lastOutput?.output?.audioTrack() ?: return "no output details"
        val frames = synchronized(playedFrames) {
            if (playedFrames.size >= 2) {
                playedFrames.last() - playedFrames.first()
            } else {
                null
            }
        }
        return listOfNotNull(
            frames?.let { "$it frames played in ${playedFrames.size - 1} s" },
            OutputReads.report(track)
        ).joinToString(", ")
    }

    /**
     * An output that stands still while the player plays is opened again once for a song. If it
     * stops again, playback pauses and the app says so.
     */
    private fun checkStalledOutput() {
        val playing = player.playWhenReady && player.playbackState == Player.STATE_READY &&
            player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
        val now = SystemClock.elapsedRealtime()
        // The position of the player, and not the one that the output reports, which wanders while
        // the output stands still.
        stall.moved(player.currentPosition * 1_000, now)
        if (playing) {
            lastOutput?.output?.audioTrack()?.let(OutputReads::playedFrames)?.let { frames ->
                synchronized(playedFrames) {
                    playedFrames.addLast(frames)
                    while (playedFrames.size > 6) {
                        playedFrames.removeFirst()
                    }
                }
            }
        }
        if (!stall.stalled(playing, now)) return
        stall.reset(now)
        val song = streamSong()
        val where = "at ${PlaybackLog.time(player.currentPosition)}: ${outputReport()}"
        val bitPerfect = lastOutput?.bitPerfect
        when (stallPolicy.stalled(player.currentMediaItem?.mediaId.orEmpty())) {
            StallPolicy.Action.RESTART -> {
                app.debugLog.fault(Fault.OUTPUT_STALLED, "5 s $where, reopening", song = song)
                restartOutput()
            }

            StallPolicy.Action.GIVE_UP -> {
                if (bitPerfect != null) {
                    app.debugLog.fault(
                        Fault.BIT_PERFECT_FAILED,
                        "${bitPerfect.label()} output stalled 5 s again $where",
                        song = song
                    )
                    this.bitPerfect?.release()
                } else {
                    app.debugLog.fault(Fault.OUTPUT_STALLED_AGAIN, "5 s $where", song = song)
                }
                player.pause()
                app.outputStopped.value = if (bitPerfect != null) {
                    OutputStop.BitPerfect(bitPerfect.label())
                } else {
                    OutputStop.Unresponsive
                }
            }
        }
    }

    /** Turns loud tracks down by their ReplayGain value when the listener asked for it. */
    private fun applyNormalization() {
        val mode = app.settings.state.value.normalization
        val track = player.currentMediaItem?.let(::trackOf)
        if (mode == Normalization.OFF || track == null || bitPerfectOn()) {
            setVolume(1f, "off")
            return
        }
        val gains = app.sources.gains(track.id)
        setVolume(Normalization.volume(mode, gains?.track ?: track.replayGain, gains?.album), mode)
    }

    private fun setVolume(volume: Float, mode: String) {
        if (volume != player.volume) {
            app.debugLog.add(
                Category.AUDIO,
                "volume ${"%.2f".format(java.util.Locale.ROOT, volume)}, normalization $mode"
            )
        }
        player.volume = volume
    }

    private fun releaseEqualizer() {
        runCatching { equalizer?.release() }.onFailure {
            app.debugLog.add(Category.AUDIO, "equalizer not released: ${DebugLog.describe(it)}")
        }
    }

    /**
     * The items of a list for a car or a watch. A list that cannot be read is written down and
     * shown empty.
     */
    private suspend fun carList(
        what: String,
        read: suspend () -> List<MediaItem>
    ): List<MediaItem> = try {
        withContext(Dispatchers.IO) { read() }
    } catch (error: Exception) {
        if (error is kotlinx.coroutines.CancellationException) throw error
        app.debugLog.fault(Fault.CAR_BROWSE_FAILED, what, error)
        emptyList()
    }

    private fun applyEqualizer() {
        val settings = app.settings.state.value
        val sessionId = player.audioSessionId
        if (!settings.equalizer || bitPerfectOn() || sessionId == C.AUDIO_SESSION_ID_UNSET) {
            if (equalizer != null) app.debugLog.add(Category.AUDIO, "equalizer off")
            releaseEqualizer()
            equalizer = null
            equalizerSession = C.AUDIO_SESSION_ID_UNSET
            return
        }
        runCatching {
            if (equalizer == null || equalizerSession != sessionId) {
                equalizer?.release()
                equalizer = Equalizer(0, sessionId)
                equalizerSession = sessionId
                app.debugLog.add(Category.AUDIO, "equalizer on")
            }
            val effect = requireNotNull(equalizer)
            val range = effect.bandLevelRange
            for (band in 0 until effect.numberOfBands) {
                val level = settings.equalizerLevels.getOrNull(band) ?: 0
                effect.setBandLevel(
                    band.toShort(),
                    level.coerceIn(range[0].toInt(), range[1].toInt()).toShort()
                )
            }
            effect.enabled = true
        }.onFailure {
            app.debugLog.fault(Fault.EQUALIZER_FAILED, "session $sessionId", it)
            equalizer = null
        }
    }

    private fun setSleepTimer(minutes: Int, endOfTrack: Boolean) {
        clearSleepTimer()
        val extras = Bundle()
        when {
            minutes > 0 -> {
                val endsAt = System.currentTimeMillis() + minutes * 60_000L
                extras.putLong(PlaybackCommands.EXTRA_ENDS_AT, endsAt)
                app.debugLog.add(Category.APP, "sleep timer set to $minutes min")
                sleepJob = scope.launch {
                    delay(minutes * 60_000L)
                    app.debugLog.add(Category.APP, "sleep timer ended: paused")
                    player.pause()
                    clearSleepTimer()
                }
            }

            endOfTrack -> {
                sleepAtTrackEnd = true
                player.pauseAtEndOfMediaItems = true
                app.debugLog.add(Category.APP, "sleep timer set to end of song")
                extras.putBoolean(PlaybackCommands.EXTRA_AT_TRACK_END, true)
            }
        }
        session?.setSessionExtras(extras)
    }

    private fun clearSleepTimer() {
        sleepJob?.cancel()
        sleepJob = null
        if (sleepAtTrackEnd) {
            sleepAtTrackEnd = false
            player.pauseAtEndOfMediaItems = false
        }
        session?.setSessionExtras(Bundle.EMPTY)
    }

    private fun startListening(track: Track) {
        listenedTrack = track
        listenStartedAt = System.currentTimeMillis()
        listenedMs = 0
        playingSince = if (player.isPlaying) SystemClock.elapsedRealtime() else 0
        scope.launch { app.scrobbler.playingNow(track) }
    }

    /**
     * Stores the finished listen once it is long enough to count: 30 seconds, and half the track or
     * four minutes.
     */
    private fun finishListening() {
        val track = listenedTrack ?: return
        if (playingSince != 0L) {
            listenedMs += SystemClock.elapsedRealtime() - playingSince
            playingSince = 0
        }
        val listened = listenedMs
        val startedAt = listenStartedAt
        listenedTrack = null
        listenedMs = 0
        val needed = if (track.durationMs > 0) {
            minOf(track.durationMs / 2, 240_000L).coerceAtLeast(30_000L)
        } else {
            30_000L
        }
        if (listened < needed) return
        app.debugLog.add(
            Category.PLAYER,
            "counted as played after ${listened / 1000} s",
            DebugLog.song(track)
        )
        // The service ends its own scope a moment after the last listen was finished, so the play
        // is recorded in the scope of the app, which is never cancelled.
        app.background.launch {
            runCatching { app.library.recordPlay(track, listened, startedAt) }.onFailure {
                app.debugLog.fault(
                    Fault.LIBRARY_WRITE_FAILED,
                    "play count",
                    it,
                    DebugLog.song(track)
                )
            }
            runCatching { DownloadRequests.afterPlay(app, track) }.onFailure {
                app.debugLog.fault(
                    Fault.DOWNLOAD_FAILED,
                    "not queued after play",
                    it,
                    DebugLog.song(track)
                )
            }
        }
        app.background.launch { app.scrobbler.listened(track, startedAt) }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        session
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (player.mediaItemCount > 0) saveQueue(wait = true)
        val current = session?.player
        val stops = current == null || !current.playWhenReady || current.mediaItemCount == 0
        app.debugLog.add(
            Category.APP,
            "removed from recent apps: playback ${if (stops) "stops" else "continues"}"
        )
        if (stops) stopSelf()
    }
    override fun onDestroy() {
        app.debugLog.add(Category.APP, "playback service stopped")
        app.account.remove(accountHolder)
        if (player.mediaItemCount > 0) saveQueue(wait = true)
        finishListening()
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
            .onFailure {
                app.debugLog.add(
                    Category.NET,
                    "network watch of the player not ended: ${DebugLog.describe(it)}"
                )
            }
        app.sources.onGains = null
        WidgetState.write(this, null)
        NowPlayingWidget.refresh(this)
        releaseEqualizer()
        bitPerfect?.release()
        scope.cancel()
        session?.player?.release()
        session?.release()
        if (openSession === session) openSession = null
        session = null
        super.onDestroy()
    }

    /**
     * A lost connection or an overloaded server passes by, and an expired stream address is
     * replaced when the player prepares again. Other failures, such as a track that no longer
     * exists, do not pass.
     */
    private fun isTransient(error: PlaybackException): Boolean {
        val chain = generateSequence<Throwable>(error) { it.cause }.toList()
        // A file that is gone stays gone, so another try cannot help.
        if (chain.any { it is java.io.FileNotFoundException }) return false
        chain.filterIsInstance<ServiceException>().firstOrNull()?.let {
            return it.status == 429 || it.status in 500..599
        }
        chain.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.let {
            return it.responseCode == 403 || it.responseCode == 429 || it.responseCode in 500..599
        }
        return error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            chain.any { it is java.io.IOException }
    }

    companion object {
        private const val MAX_SKIPPED = 5
        private val PLAY_PAUSE_BUTTONS = setOf(
            android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            android.view.KeyEvent.KEYCODE_HEADSETHOOK
        )

        /**
         * Kept while the process lives, so that a service that starts again does not give out the
         * number of the notification before it.
         */
        private val notificationNumber = NotificationNumber()

        /**
         * The session of the service that runs. Android can drop the service without ending it,
         * such as when its component is turned off, and its session then stays registered in the
         * app.
         */
        @Volatile internal var openSession: MediaLibrarySession? = null
            private set

        /**
         * How often the service prepared the player again after a failure, for tests and reports.
         */
        @Volatile var retries = 0
            private set
    }

    /**
     * The queue and the place in it are written here and not by the screen, so that they are kept
     * when the app is swiped away, and also when the service plays without the app, as in a car. A
     * change is written a moment after it, so that a burst of changes is one write.
     */
    private fun saveQueueSoon() {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(1_000)
            saveQueue(wait = false)
        }
    }

    private fun saveQueue(wait: Boolean): Job? {
        val snapshot = player.queueSnapshot()
        val number = ++snapshotsTaken
        fun write() {
            synchronized(writeLock) {
                if (number <= snapshotsWritten) return
                snapshotsWritten = number
                val editor = playbackPreferences.edit().putQueue(snapshot)
                if (wait) editor.commit() else editor.apply()
            }
        }
        // The texts of the tracks are written as they are, off the main thread, so that a queue of
        // thousands of tracks does not stall the player. An empty queue is written at once, because
        // the service may stop a moment after the queue was emptied.
        if (wait ||
            snapshot.tracks.isEmpty()
        ) {
            write()
            return null
        }
        return scope.launch(Dispatchers.Default) { write() }
    }

    /** Removes the saved queue. A write of it that is still on its way comes too late. */
    private fun dropSavedQueue(): Job? {
        val number = ++snapshotsTaken
        synchronized(writeLock) {
            snapshotsWritten = number
            playbackPreferences.edit().remove("queue").apply()
        }
        return null
    }

    /**
     * A track that cannot play, such as one that was removed, is skipped, so that the queue goes on
     * with the next track.
     */
    private fun skipUnplayable() {
        if (!player.hasNextMediaItem() || skipped >= MAX_SKIPPED) {
            app.debugLog.add(
                Category.PLAYER,
                if (skipped >= MAX_SKIPPED) {
                    "playback stopped: $skipped songs in a row failed"
                } else {
                    "playback stopped: no next song"
                }
            )
            return
        }
        skipped++
        app.debugLog.add(Category.PLAYER, "skipping to next song: $skipped skipped in a row")
        android.util.Log.i("OpenTune", "Skipping a track that cannot play ($skipped in a row)")
        player.seekToNextMediaItem()
        player.prepare()
    }

    /**
     * Prepares the player again after a wait. Each failure in a row waits longer, and after the
     * last wait the service stops trying. The waits start again when playback resumes, the track
     * changes, the connection returns or the listener presses play.
     */
    private fun scheduleRetry() {
        retryJob?.cancel()
        val wait = backoff.next() ?: run {
            android.util.Log.i("OpenTune", "Retry stopped: every try is used")
            app.debugLog.add(Category.PLAYER, "retries used up")
            return
        }
        app.debugLog.add(Category.PLAYER, "retry in ${wait / 1000} s")
        retryJob = scope.launch {
            delay(wait)
            if (player.playerError == null || !player.playWhenReady) {
                android.util.Log.i(
                    "OpenTune",
                    "Retry stopped: error=${player.playerError != null} playWhenReady=${player.playWhenReady}"
                )
                app.debugLog.add(
                    Category.PLAYER,
                    "retry dropped: ${if (player.playerError == null) "song playing again" else "paused"}"
                )
                return@launch
            }
            android.util.Log.i("OpenTune", "Retrying playback after ${wait / 1000} s")
            retries++
            player.prepare()
        }
    }
}
