package io.github.yyan115.opentune.playback

import android.app.PendingIntent
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.audiofx.Equalizer
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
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
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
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
import com.google.common.util.concurrent.MoreExecutors
import io.github.yyan115.opentune.BuildConfig
import io.github.yyan115.opentune.MainActivity
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.OutputStop
import io.github.yyan115.opentune.core.Normalization
import io.github.yyan115.opentune.core.StallDetector
import io.github.yyan115.opentune.core.StallPolicy
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.causes
import io.github.yyan115.opentune.core.kilohertz
import io.github.yyan115.opentune.core.label
import io.github.yyan115.opentune.data.AccountHolder
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.DebugLog.Category
import io.github.yyan115.opentune.data.DebugReport
import io.github.yyan115.opentune.data.DownloadRequests
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.data.libraryGuard
import io.github.yyan115.opentune.dropUnreadableExtras
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Custom commands that the app sends to the playback service, and what a controller may do. */
@UnstableApi
object PlaybackCommands {
    val SleepTimer = SessionCommand("opentune.sleep", Bundle.EMPTY)

    /** Told to the screen of the app when a control outside it chose what plays. */
    val ChosenOutside = SessionCommand("opentune.chosen-outside", Bundle.EMPTY)
    private const val SCREEN = "screen"

    /** What the controller of the screen says about itself when it connects. */
    fun ofTheScreen() = Bundle().apply { putBoolean(SCREEN, true) }

    fun isTheScreen(hints: Bundle) = hints.getBoolean(SCREEN)

    /**
     * Answered when the queue has the order for shuffle as [ARG_SHUFFLE] names it. The screen
     * sends it after its button, see [switchShuffle].
     */
    val ShuffleSwitched = SessionCommand("opentune.shuffle_switched", Bundle.EMPTY)
    const val ARG_SHUFFLE = "shuffle"

    /**
     * Brings back the saved queue when the player is empty. Sent when the screen connects to the
     * player.
     */
    val Restore = SessionCommand("opentune.restore", Bundle.EMPTY)

    /** Takes every place of the songs [ARG_SONGS] out of the queue. */
    val RemoveSongs = SessionCommand("opentune.remove-songs", Bundle.EMPTY)

    /** The answer to [Restore]: whether the saved queue came back. */
    const val RESULT_RESTORED = "restored"
    const val ARG_MINUTES = "minutes"
    const val ARG_END_OF_TRACK = "endOfTrack"
    const val ARG_SONGS = "songs"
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
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + libraryGuard({ app.debugLog })
    )
    private var session: MediaLibrarySession? = null
    private val tree by lazy { BrowseTree(app) }
    private val requests by lazy { SessionRequests(app.debugLog, scope) }
    private val covers by lazy { SessionCovers(app) { app.settings.state.value.offline } }
    private lateinit var resumption: QueueResumption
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

    /** The end of a timed sleep timer on the clock of the time since the start, or 0. */
    private var sleepEndsAt = 0L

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
    }, app.reportedDacs, ::bitPerfectOn)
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
    private val recovery by lazy {
        PlaybackRecovery(
            player,
            scope,
            ProcessorLock(this, "next-try"),
            { app.debugLog.add(Category.PLAYER, it) },
            { app.videoPlays },
            // A download of an early version is in the cache under the address of its stream.
            {
                SongDataSource.isFile(it) ||
                    trackOf(it)?.localUri?.startsWith("opentune-offline:") == true
            },
            app.sources.waits,
            othersPlay = { otherSounds.came() },
            othersSpeak = { otherSounds.speaks() }
        )
    }

    private val otherSounds by lazy { OtherSounds(audioManager) }

    /** A player that stopped on an error holds no audio focus, so it watches what else plays. */
    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
            if (player.isPlaying) otherSounds.heard()
            recovery.otherSoundChanged()
        }
    }
    private val autoplay by lazy {
        AutoplayListener(app, player, scope, ProcessorLock(this, "autoplay"))
    }
    private val queueSaver by lazy {
        QueueSaver(player, scope, SavedQueueFiles(this), lasting = app.background) {
            shuffled.orderToComeBackTo
        }
    }
    private var queueHeld = false
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = recovery.connected()
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
            followQuality()
    }

    // Listening time of the current track, for the history and for scrobbling.
    private var listenedTrack: Track? = null
    private var listenStartedAt = 0L
    private var listenedMs = 0L
    private var playingSince = 0L
    private val playingNow = PlayingNow { scope.launch { app.scrobbler.playingNow(it) } }

    /**
     * Takes the songs of the account out of the queue and saves the rest. It is there while a song
     * without a name still stands in the queue after a sign-out, and null at all other times.
     */
    private var leaving: (() -> Job?)? = null

    /** The songs of TIDAL that are not on the device leave the queue with the account. */
    private val accountHolder = AccountHolder { onDevice ->
        // What is still asked for the account would put its songs back into the queue.
        autoplay.end()
        val asking = requests.end()
        val leave = {
            leaving = null
            // A player without a queue may not have read the saved one, whose songs are then in
            // the files only.
            val unread = player.mediaItemCount == 0
            saveTheRest(onDevice, unread, removed = player.removeSongsOfAccount(onDevice))
        }
        leaving = leave
        val left = if (player.loseTheNameBeforeLeaving(onDevice)) null else leave()
        scope.launch {
            if (leaving != null) {
                // Android reads the notification beside the app, and the nameless one comes first.
                delay(NAMELESS_SHOWS_MS)
                leaving?.invoke()?.join()
            }
            left?.join()
            asking.join()
        }
    }

    /** Writes what stays of the queue after [removed] songs of the account, and gives the write. */
    private fun saveTheRest(onDevice: Set<String>, unread: Boolean, removed: Int): Job? {
        if (removed > 0) {
            app.debugLog.add(Category.QUEUE, "$removed songs removed: signed out of TIDAL")
        }
        return if (unread) {
            // The widget stays as AccountData left it, because the player holds no song.
            scope.launch(Dispatchers.Default) {
                try {
                    SavedQueueFiles(this@PlaybackService).keepOnly(app.debugLog) {
                        staysWithoutAccount(it.id, onDevice)
                    }
                } catch (error: Exception) {
                    // The sign-out writes the preferences after this and finds the refusal.
                    app.debugLog.fault(Fault.LIBRARY_WRITE_FAILED, "saved queue", error)
                }
            }
        } else {
            // The widget was cleared with the account. It shows the song that the player keeps.
            updateWidget(reloadArtwork = true)
            // The queue that the player holds now is saved, and an empty one at once.
            queueSaver.save()
        }
    }

    /**
     * A phone that failed the check of the 24-bit output stays on 16-bit until its system build or
     * the version of the app changes. The song that failed starts again at once.
     */
    private fun restoreOutputPolicy() {
        OutputPolicy.state = OutputPolicyState(
            PreferencesStore(getSharedPreferences("output", MODE_PRIVATE)),
            checkedBuild(Build.FINGERPRINT, BuildConfig.VERSION_CODE)
        ).also { policy ->
            policy.restore()
            policy.onBlocked = { reason ->
                Handler(Looper.getMainLooper()).post { restartAfterBlockedOutput(reason) }
            }
        }
    }

    /**
     * An empty queue is written once, when the listener empties a queue, so that the next start
     * does not bring it back. A service that starts with an empty queue leaves the saved one for
     * [QueueResumption] to bring back.
     */
    private fun saveQueue() {
        if (player.mediaItemCount > 0) {
            queueHeld = true
            queueSaver.saveSoon()
        } else if (queueHeld) {
            queueHeld = false
            queueSaver.save()
        }
    }

    /** What follows every change of the player or of its queue. */
    private fun followChanges(events: Player.Events) {
        if (events.contains(Player.EVENT_IS_PLAYING_CHANGED) &&
            player.isPlaying
        ) {
            otherSounds.heard()
        }
        keepWifiForStreams(events)
        app.songPlays = player.playWhenReady &&
            player.playbackState in setOf(Player.STATE_BUFFERING, Player.STATE_READY)
        updateWidgetSign(events)
        saveQueue()
    }

    override fun onCreate() {
        super.onCreate()
        app = application as OpenTuneApp
        app.debugLog.add(Category.APP, "playback service started")
        setMediaNotificationProvider(notifications)
        restoreOutputPolicy()
        val outputs = PlatformOutputs(
            { bitPerfect },
            ::outputOpened,
            outputEvents,
            { app.audioOutputs(it) },
            waits = ::waitsForTheVideo,
            routed = { app.routedDac(it) }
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
        player.addAnalyticsListener(recovery)
        player.addAnalyticsListener(playingNow)
        player.addListener(autoplay)
        resumption = QueueResumption(app, player, scope, shuffled)
        player.addListener(object : Player.Listener {
            // A queue can come from the app, from a car, from a headset or from the last session.
            // Whatever its origin, it holds no track that the listener does not allow.
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) keepAiOutOfTheQueue()
                // An empty player has no notification, so the next one is a new one.
                if (timeline.isEmpty) notificationNumber.next()
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                finishListening()
                val track = mediaItem?.let(::trackOf)
                if (track != null) {
                    putIntoRecentlyPlayed(track)
                    startListening(track, reason)
                }
                applyNormalization()
                stallPolicy.songChanged()
                stall.reset(SystemClock.elapsedRealtime())
                updateWidget(reloadArtwork = true)
                // The song before this one can still hold an address of another quality. The
                // queue is not changed from inside a listener.
                Handler(Looper.getMainLooper()).post { followQuality() }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    // A song that plays again after the queue ended is a new listen, and the player
                    // reports no new song for it.
                    if (listenedTrack == null) {
                        player.currentMediaItem?.let(::trackOf)?.let(::startListening)
                    }
                    playingSince = SystemClock.elapsedRealtime()
                } else if (playingSince != 0L) {
                    listenedMs += SystemClock.elapsedRealtime() - playingSince
                    playingSince = 0
                }
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) finishListening()
            }
            override fun onEvents(player: Player, events: Player.Events) = followChanges(events)
            override fun onPlayerError(error: PlaybackException) {
                app.triesSongAgain = false
                val song = player.currentMediaItem?.let(::loggedSong)
                val failure = reducedOf(error) ?: bitPerfectFailure ?: bitPerfectOutputFailed(error)
                if (failure != null) {
                    bitPerfectFailure = null
                    bitPerfectFailed(failure, error.errorCodeName, song)
                    return
                }
                recovery.failed(error) { again ->
                    android.util.Log.w(
                        "OpenTune",
                        "Playback error ${error.errorCodeName}, again=$again, " +
                            "chain=${error.causes.joinToString(" > ") { it.javaClass.simpleName }}"
                    )
                    app.debugLog.fault(
                        Fault.PLAYBACK_ERROR,
                        "${error.errorCodeName}, ${if (again) "retrying" else "skipping"}",
                        error,
                        song
                    )
                }
                app.triesSongAgain = recovery.triesSongAgain
            }
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                // Effects of the phone and of other apps attach to the session, so its number shows
                // which of them reach this audio.
                app.debugLog.add(Category.AUDIO, "audio session $audioSessionId")
                applyEqualizer()
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) =
                endSleepTimerWhenOver(playWhenReady, reason)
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
        followSettings()
        NowPlayingWidget.onPlaced = ::showOnNewWidget
        watchForAStall()
        scope.launch { app.scrobbler.flush() }
        app.account.addPlayer(accountHolder)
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
                if (player.isPlaying) queueSaver.save()
            }
        }
        audioManager.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
        audioManager.registerAudioPlaybackCallback(
            playbackCallback,
            Handler(Looper.getMainLooper())
        )
        watchTheNetwork()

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
        val controlled = sessionPlayer()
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
                            ).add(PlaybackCommands.Restore).add(PlaybackCommands.ShuffleSwitched)
                            .add(PlaybackCommands.RemoveSongs).build()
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
                    if (PlaybackLog.choosesWhatPlays(playerCommand)) recovery.chosen()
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
                ) = carryOut(customCommand, args)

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
                    val _ = requests.later("search for ${who(session, browser)}") {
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
                 * from that song, as the phone does. Any other request, such as a spoken one, is
                 * answered by [requested]. A request without a song leaves the queue as it is, see
                 * [playableSongs].
                 */
                override fun onSetMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                    startIndex: Int,
                    startPositionMs: Long
                ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    // A controller that sets an empty list asks for an empty queue.
                    if (mediaItems.isEmpty()) {
                        return super.onSetMediaItems(
                            mediaSession,
                            controller,
                            mediaItems,
                            startIndex,
                            startPositionMs
                        )
                    }
                    val picked = mediaItems.singleOrNull()?.mediaId?.let(BrowseTree::entry)
                    val asked = if (picked == null) {
                        Futures.transform(
                            requested(mediaSession, controller, mediaItems),
                            {
                                MediaSession.MediaItemsWithStartPosition(
                                    it,
                                    startIndex,
                                    startPositionMs
                                )
                            },
                            MoreExecutors.directExecutor()
                        )
                    } else {
                        pickedInAList(
                            mediaSession,
                            controller,
                            picked,
                            mediaItems.single(),
                            startPositionMs
                        )
                    }
                    return inTheOrderOfPlay(asked, mediaItems)
                }

                /** The songs that a controller adds to the queue. */
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>
                ): ListenableFuture<MutableList<MediaItem>> = if (mediaItems.isEmpty()) {
                    Futures.immediateFuture(mediaItems)
                } else {
                    Futures.transform(
                        requested(mediaSession, controller, mediaItems),
                        { playableSongs(it).toMutableList() },
                        MoreExecutors.directExecutor()
                    )
                }
            }
        ).shownAsTheApp(activity, covers).build().also { openSession = it }
    }

    /**
     * The session offers pause while another app speaks, as the button of the app and of the
     * widget do, because a press stops the song then.
     */
    private fun MediaLibrarySession.Builder.shownAsTheApp(
        activity: PendingIntent,
        covers: BitmapLoader
    ) = setSessionActivity(activity).setBitmapLoader(covers)
        .setShowPlayButtonIfPlaybackIsSuppressed(false)

    /**
     * The songs of [asked] as the player gets them. While shuffle is on, the chosen song of a new
     * queue plays first and the others follow in random order, whoever asked for the list. The
     * screen of the app has [sent] its list in that order already.
     */
    private fun inTheOrderOfPlay(
        asked: ListenableFuture<MediaSession.MediaItemsWithStartPosition>,
        sent: List<MediaItem>
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = Futures.transformAsync(
        Futures.transform(asked, ::playableSongs, MoreExecutors.directExecutor()),
        { inTheOrder(it, sent) },
        MoreExecutors.directExecutor()
    )

    private fun inTheOrder(
        asked: MediaSession.MediaItemsWithStartPosition,
        sent: List<MediaItem>
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val places = sent.mapNotNull { it.placeInList }
        if (places.size == asked.mediaItems.size) {
            return Futures.immediateFuture(shuffled.ordered(asked, places))
        }
        if (!player.shuffleModeEnabled) return Futures.immediateFuture(asked)
        val start = if (asked.startIndex == C.INDEX_UNSET) 0 else asked.startIndex
        return requests.later("shuffled queue") {
            MediaSession.MediaItemsWithStartPosition(
                shuffled.newOrder(asked.mediaItems, start),
                0,
                asked.startPositionMs
            )
        }
    }

    /**
     * The songs for a request of [controller]. A spoken request, such as "play Nujabes", arrives as
     * a search query. A song that the app does not know stays as it arrived, without an address.
     */
    private fun requested(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>
    ): ListenableFuture<List<MediaItem>> =
        requests.later("music requested by ${who(session, controller)}") {
            val expanded = withContext(Dispatchers.IO) {
                mediaItems.flatMap { item ->
                    val query = item.requestMetadata.searchQuery
                    if ((query != null && item.mediaId.isBlank()) || (
                            query != null && item.localConfiguration == null &&
                                tree.item(item.mediaId) == null
                            )
                    ) {
                        runCatching { tree.search(query) }.getOrElse {
                            if (it is kotlinx.coroutines.CancellationException) throw it
                            app.debugLog.fault(
                                Fault.SEARCH_FAILED,
                                "voice request from ${who(session, controller)}",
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
                    "music requested by ${who(session, controller)}: ${expanded.size} songs"
                )
            }
            expanded
        }

    /**
     * The list of the song that `controller` picked, to play from that song. [picked] names the
     * list and the song, and [item] is the request as it arrived.
     */
    private fun pickedInAList(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        picked: Pair<String, String>,
        item: MediaItem,
        startPositionMs: Long
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
        requests.later("song picked by ${who(session, controller)}") {
            val list = withContext(Dispatchers.IO) { tree.queue(picked.first, picked.second) }
            if (list == null) {
                app.debugLog.add(
                    Category.CTRL,
                    "song picked by ${who(
                        session,
                        controller
                    )}: not in its list any more, playing it alone"
                )
                val alone = withContext(Dispatchers.IO) { tree.resolve(item) }
                MediaSession.MediaItemsWithStartPosition(listOf(alone), 0, startPositionMs)
            } else {
                app.debugLog.add(
                    Category.CTRL,
                    "song picked by ${who(
                        session,
                        controller
                    )}: playing its list of ${list.first.size} from #${list.second + 1}"
                )
                MediaSession.MediaItemsWithStartPosition(list.first, list.second, startPositionMs)
            }
        }

    /**
     * The widget shows play or pause, which can change while nothing is heard, such as with a
     * press while a song loads.
     */
    private fun updateWidgetSign(events: Player.Events) {
        if (events.containsAny(
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED
            )
        ) {
            updateWidget()
        }
    }

    /** A widget that was just put on the home screen gets the cover of the current song. */
    private fun showOnNewWidget() {
        if (player.currentMediaItem != null) updateWidget(reloadArtwork = true)
    }

    /** Writes what the home screen widget shows. A new cover is fetched in the background. */
    private fun updateWidget(reloadArtwork: Boolean = false) {
        // A song that lost its name at a sign-out still has its record, and the widget is empty.
        val track = player.currentMediaItem?.takeIf { leaving == null }?.let(::trackOf)
        val shown = track?.let {
            WidgetState.Snapshot(it.title, it.artist, player.pausesAtThePress)
        }
        if (reloadArtwork || shown != WidgetState.read(this)) {
            WidgetState.write(this, shown)
            NowPlayingWidget.refresh(this)
        }
        if (!reloadArtwork) return
        // A cover is loaded only while a widget shows it, because it can cost mobile data.
        widgetCover.show(track?.artwork?.takeIf { NowPlayingWidget.isPlaced(this) })
    }

    private val widgetCover by lazy {
        WidgetCover(scope, app::widgetPicture) { bytes ->
            runCatching { WidgetState.saveArtwork(this, bytes) }
                .onFailure { app.debugLog.fault(Fault.WIDGET_FAILED, "cover not saved", it) }
            scope.launch { NowPlayingWidget.refresh(this@PlaybackService) }
        }
    }

    /** The player as the session gives it to everything that controls it. */
    private fun sessionPlayer() = SessionPlayer(
        player,
        scope,
        restoreQueue = { val _ = resumption.restore() },
        beforePlaying = { item ->
            session?.let { foreground.enter(it, item.mediaMetadata) }
        },
        nothingToPlay = { foreground.endWithoutPlaying() },
        stopped = recovery::stopped,
        shuffleModeSet = { shuffled.finishSwitch() },
        queueSet = { shuffled.queueSet(it) },
        chosen = { session?.tellTheScreenOfAChoice() }
    )

    /** Carries out a command of the app, see [PlaybackCommands]. */
    private fun carryOut(command: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
        when (command.customAction) {
            PlaybackCommands.SleepTimer.customAction -> setSleepTimer(
                args.getInt(PlaybackCommands.ARG_MINUTES, 0),
                args.getBoolean(PlaybackCommands.ARG_END_OF_TRACK, false)
            )

            PlaybackCommands.Restore.customAction -> return resumption.restoreIfEmpty()

            PlaybackCommands.ShuffleSwitched.customAction ->
                return shuffled.whenSwitched(args.getBoolean(PlaybackCommands.ARG_SHUFFLE))

            PlaybackCommands.RemoveSongs.customAction -> player.removeSongs(
                args.getStringArray(PlaybackCommands.ARG_SONGS).orEmpty().toHashSet()
            )

            else -> return Futures.immediateFuture(
                SessionResult(androidx.media3.session.SessionError.ERROR_NOT_SUPPORTED)
            )
        }
        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }

    private var removingAiItems = false

    /**
     * While the listener does not allow AI content, takes the tracks that TIDAL marks as
     * AI-generated out of the queue. The player tells its listeners of every removal at once, and
     * this is one of them, so a call that arrives while the removal runs does nothing: the removal
     * that runs takes them all. [inListener] says that a listener of the player calls, so that the
     * tracks before the one that plays wait until its call has ended.
     */
    private fun keepAiOutOfTheQueue(inListener: Boolean = true) {
        if (removingAiItems || app.settings.state.value.allowAiContent) return
        removingAiItems = true
        val before = player.mediaItemCount
        try {
            if (!inListener) {
                player.removeAiItems()
            } else if (player.removeAiItemsInListener()) {
                // Nothing else of the main thread runs before the rest leaves.
                Handler(player.applicationLooper).postAtFrontOfQueue {
                    keepAiOutOfTheQueue(inListener = false)
                }
            }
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

    private fun watchTheNetwork() {
        runCatching {
            connectivity.registerDefaultNetworkCallback(
                networkCallback,
                Handler(Looper.getMainLooper())
            )
        }.onFailure {
            app.debugLog.add(
                Category.NET,
                "network not watched by the player: ${DebugLog.describe(it)}"
            )
        }
    }

    private fun watchForAStall() {
        // A move to a place close by is no step of the output, so several of them would read as
        // an output that stands still.
        player.addListener(object : Player.Listener {
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    stall.reset(SystemClock.elapsedRealtime())
                }
            }
        })
        scope.launch {
            var looked = SystemClock.elapsedRealtime()
            while (true) {
                delay(1_000)
                val now = SystemClock.elapsedRealtime()
                // A look that comes late means that the phone stood still, and its output with it.
                if (now - looked > LATE_LOOK_MS) stall.reset(now)
                looked = now
                checkStalledOutput()
            }
        }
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
     * Android has no format for the song, refused the format, or sends the sound to the device
     * through its mixer, or the output did not open in the format, or opened and then stopped
     * taking the audio. The output opens again once for a song, unless the phone or Android has no
     * way to carry it whole. When that fails as well, playback pauses and the app says so. The song
     * never plays through the mixer of Android in place of the connection. [cause] names the
     * failure in the log.
     */
    private fun bitPerfectFailed(failure: BitPerfectFailure, cause: String, song: DebugLog.Song?) {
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
                    "bit-perfect output reopens once: $cause",
                    song
                )
                restartOutput()
            }

            StallPolicy.Action.GIVE_UP -> {
                app.debugLog.fault(
                    Fault.BIT_PERFECT_FAILED,
                    "$label on ${failure.dac.name}, $cause",
                    song = song
                )
                stopFor(OutputStop.BitPerfect(label))
            }
        }
    }

    /**
     * Android sends the sound of [output] to [dac] through its mixer, for example because the
     * listener moved it there from a Bluetooth device during the song. The output opens again and
     * asks for a connection. When none can be asked for, because Android names another device than
     * the one that the sound goes to, or when the output had a connection and lost it, that counts
     * as a connection that failed.
     */
    private fun playsThroughMixer(dac: Dac, output: OpenedOutput) {
        // A paused player, and one that a video paused, asks for its connection when it starts.
        if (output !== lastOutput || !player.playWhenReady || waitsForTheVideo()) return
        val label = io.github.yyan115.opentune.core.formatLabel(
            BitPerfectOutputProvider.bitsOf(output.encoding) ?: 16,
            output.sampleRate
        )
        app.debugLog.add(
            Category.AUDIO,
            "bit-perfect output missing: ${dac.name} gets $label through the mixer",
            streamSong()
        )
        if (output.bitPerfect == null && bitPerfect?.wanted() == true) {
            restartOutput()
        } else {
            bitPerfectFailed(BitPerfectFailure(dac, label), "sent through the mixer", streamSong())
        }
    }

    /** The failure that [error] reports when a song was turned down as reduced, or null. */
    private fun reducedOf(error: PlaybackException): BitPerfectFailure? =
        error.causes.filterIsInstance<BitPerfectReducedException>().firstOrNull()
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
        val dac = bitPerfect?.connected() ?: return null
        return BitPerfectFailure(dac, format.label())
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

        override fun soundGoes(output: OpenedOutput, bitPerfect: Boolean) {
            Handler(Looper.getMainLooper()).post {
                if (output !== lastOutput) return@post
                PlaybackPath.change { it.copy(bitPerfect = bitPerfect) }
                describeDevice()
            }
        }

        override fun playsThroughMixer(dac: Dac, output: OpenedOutput) {
            Handler(Looper.getMainLooper()).post {
                this@PlaybackService.playsThroughMixer(dac, output)
            }
        }
    }

    /**
     * A song keeps the address of the quality that it was asked in. When the network or the
     * setting asks for another one now, the songs that do not play get a new address.
     */
    private fun followQuality() {
        // Without a network no song can get another address, and each keeps the one that it has.
        if (app.settings.state.value.offline || connectivity.activeNetwork == null) return
        val wanted = app.sources.streamingQuality()
        val stale = app.sources.askedOtherThan(wanted)
        if (stale.isNotEmpty()) {
            player.openAnew(stale) { app.sources.takeAddresses(stale, it, wanted) }
        }
    }

    private fun followSettings() {
        scope.launch {
            app.settings.state.collect {
                applyNormalization()
                applyEqualizer()
                applyBitPerfectChange()
                keepAiOutOfTheQueue(inListener = false)
                followQuality()
                keepWifiForStreams()
            }
        }
    }

    /** [keepWifiForStreams] after a change of the queue or of the song that comes next. */
    private fun keepWifiForStreams(events: Player.Events) {
        // Whether a download is streamed is known once its song loads.
        if (events.containsAny(
                Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_REPEAT_MODE_CHANGED,
                Player.EVENT_IS_LOADING_CHANGED,
                Player.EVENT_PLAYBACK_STATE_CHANGED
            )
        ) {
            keepWifiForStreams()
        }
    }

    /**
     * The player holds full Wi-Fi power while it plays only when it reads from the network. It
     * costs battery, and songs on the phone need none of it.
     */
    private fun keepWifiForStreams() {
        val streams = !app.settings.state.value.offline &&
            player.streamsSoon(::trackOf, app.sources::streamsInPlaceOfItsFile)
        player.setWakeMode(if (streams) C.WAKE_MODE_NETWORK else C.WAKE_MODE_LOCAL)
    }

    private fun applyBitPerfectChange() {
        val on = bitPerfectOn()
        if (on == bitPerfectWas) return
        bitPerfectWas = on
        if (!on) bitPerfect?.release()
        // The setting changes only what goes to a USB DAC. Without one the output stays open, so
        // the music does not stop.
        val dac = bitPerfect?.connected()
        app.debugLog.add(
            Category.AUDIO,
            "bit-perfect setting ${if (on) "on" else "off"}: " + if (dac != null) {
                "output reopens for ${dac.name}"
            } else {
                "no USB DAC, output kept"
            }
        )
        if (dac != null) restartOutput()
    }

    private fun devicesChanged(devices: Array<out AudioDeviceInfo>, change: String) {
        devices.filter { it.isSink && PlaybackPath.kind(it.type) == OutputDevice.USB }.map {
            Dac(it.id, it.productName.toString())
        }.forEach {
            if (change == "connected") app.reportedDacs.came(it) else app.reportedDacs.went(it)
        }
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
        // goes needs a new output. A player that stopped on an error gets one at its next try or at
        // the press of play, and a device alone does not start it.
        if (OutputDevice.USB in kinds && bitPerfectOn() && player.playerError == null) {
            app.debugLog.add(Category.AUDIO, "output reopens for the USB device")
            restartOutput()
        }
    }

    private fun describeDevice() {
        val device = PlaybackPath.device(audioManager, mediaAttributes) {
            app.debugLog.add(Category.AUDIO, "output device unreadable: ${DebugLog.describe(it)}")
        }
        val kind = device?.let { PlaybackPath.kind(it.type) }
        val formats = if (device != null && kind == OutputDevice.USB) {
            bitPerfect?.formats(Dac(device.id, device.productName.toString())).orEmpty()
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
        val routed = OutputReads.track(opened.output)?.let(OutputReads::device)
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

    /** The track of Android under the output that opened last, when it has one. */
    private fun openTrack() = lastOutput?.output?.let(OutputReads::track)

    /**
     * What Android says about the output that opened last: the frames it played in the last
     * seconds, its dry runs and its device.
     */
    private fun outputReport(): String {
        val track = openTrack() ?: return "no output details"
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
            openTrack()?.let(OutputReads::playedFrames)?.let { frames ->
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

    private fun endSleepTimerWhenOver(playWhenReady: Boolean, reason: Int) {
        // A timer that ran out while the phone slept is over, and stops no new start.
        val ranOut = playWhenReady && sleepEndsAt in 1..SystemClock.elapsedRealtime()
        val songEnded = !playWhenReady && sleepAtTrackEnd &&
            reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
        if (ranOut || songEnded) clearSleepTimer()
    }

    private fun setSleepTimer(minutes: Int, endOfTrack: Boolean) {
        clearSleepTimer()
        val extras = Bundle()
        when {
            minutes > 0 -> {
                // The time since the start of the phone, which also counts while the phone
                // sleeps and does not change with its clock.
                val endsAt = SystemClock.elapsedRealtime() + minutes * 60_000L
                sleepEndsAt = endsAt
                extras.putLong(PlaybackCommands.EXTRA_ENDS_AT, endsAt)
                app.debugLog.add(Category.APP, "sleep timer set to $minutes min")
                sleepJob = scope.launch {
                    // A wait stands still while the phone sleeps, so the time is read in steps.
                    while (SystemClock.elapsedRealtime() < endsAt) {
                        val left = endsAt - SystemClock.elapsedRealtime()
                        delay(left.coerceIn(1, SLEEP_LOOK_MS))
                    }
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
        sleepEndsAt = 0
        if (sleepAtTrackEnd) {
            sleepAtTrackEnd = false
            player.pauseAtEndOfMediaItems = false
        }
        session?.setSessionExtras(Bundle.EMPTY)
    }

    private fun putIntoRecentlyPlayed(track: Track) {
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
    }

    private fun startListening(
        track: Track,
        reason: Int = Player.MEDIA_ITEM_TRANSITION_REASON_SEEK
    ) {
        listenedTrack = track
        playingNow.listenStarts(track)
        // A song that follows on its own goes on in the sound of the one before it, and the output
        // does not say again that it plays.
        val follows = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
            reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
        if (follows && player.isPlaying) playingNow.heard(track.id)
        listenStartedAt = System.currentTimeMillis()
        listenedMs = 0
        playingSince = if (player.isPlaying) SystemClock.elapsedRealtime() else 0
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
        playingNow.listenStarts(null)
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

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Another app can start the player, and Media3 reads the extras of a media button at once.
        intent?.dropUnreadableExtras()
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val _ = leaving?.invoke()
        if (player.mediaItemCount > 0) queueSaver.saveNow()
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
        app.songPlays = false
        app.account.remove(accountHolder)
        // The service can end in the second after a sign-out, and no song of the account is saved.
        val _ = leaving?.invoke()
        if (player.mediaItemCount > 0) queueSaver.saveNow()
        finishListening()
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        audioManager.unregisterAudioPlaybackCallback(playbackCallback)
        runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
            .onFailure {
                app.debugLog.add(
                    Category.NET,
                    "network watch of the player not ended: ${DebugLog.describe(it)}"
                )
            }
        app.sources.onGains = null
        // The policy of the output lives as long as the app, so it must not keep the service.
        OutputPolicy.state.onBlocked = null
        NowPlayingWidget.onPlaced = null
        widgetCover.end()
        WidgetState.clear(this)
        NowPlayingWidget.refresh(this)
        releaseEqualizer()
        bitPerfect?.release()
        recovery.end()
        autoplay.end()
        scope.cancel()
        session?.player?.release()
        session?.release()
        if (openSession === session) openSession = null
        session = null
        super.onDestroy()
    }

    companion object {
        /** How often a timed sleep timer reads the clock. */
        private const val SLEEP_LOOK_MS = 1_000L

        /** A look at the output that comes this long after the one before comes after a stop. */
        private const val LATE_LOOK_MS = 2_000L

        /** How long Android has to read the notification without a name before it goes. */
        private const val NAMELESS_SHOWS_MS = 1_000L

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
    }
}
