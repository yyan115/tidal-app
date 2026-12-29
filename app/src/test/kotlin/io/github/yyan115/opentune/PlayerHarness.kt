package io.github.yyan115.opentune

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioManager
import android.net.Uri
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.test.utils.FakeClock
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.QueueOrder
import io.github.yyan115.opentune.core.SavedQueue
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.ServerWaits
import io.github.yyan115.opentune.playback.AwakeLock
import io.github.yyan115.opentune.playback.HeldQueue
import io.github.yyan115.opentune.playback.OpenTuneRenderers
import io.github.yyan115.opentune.playback.PlaybackRecovery
import io.github.yyan115.opentune.playback.ShuffledQueue
import io.github.yyan115.opentune.playback.SongDataSource
import io.github.yyan115.opentune.playback.SongExtractors
import io.github.yyan115.opentune.playback.SongLoadPolicy
import io.github.yyan115.opentune.playback.buildOpenTunePlayer
import io.github.yyan115.opentune.playback.manualMarks
import io.github.yyan115.opentune.playback.putQueue
import io.github.yyan115.opentune.playback.restore
import io.github.yyan115.opentune.playback.unresolvedItem
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.robolectric.Shadows.shadowOf

/** Songs of tones in WAV files, of 16 bits and of 24 bits, for the tests of the player. */
class Songs(private val folder: File, count: Int = 6, val seconds: Int = SECONDS_OF_A_SONG) {
    /** The depth of the song with this id, in bits. */
    val depths = HashMap<String, Int>()
    private val files = HashMap<String, File>()
    val tracks: List<Track> = (0 until count).map { number ->
        val bits = if (number % 2 == 0) 16 else 24
        val id = "song-$number"
        depths[id] = bits
        files[id] = File(folder, "$id.wav").also { wav(it, bits, 440.0 + 110 * number) }
        Track(
            id,
            "Song $number",
            "Artist",
            "Album",
            durationMs = seconds * 1_000L,
            quality = "$bits-bit"
        )
    }

    /** A file that no decoder reads, for the song that cannot play. */
    val damaged: Track = Track(
        "song-damaged",
        "Song damaged",
        "Artist",
        "Album",
        durationMs = seconds * 1_000L,
        quality = "16-bit"
    ).also { track ->
        files[track.id] = File(folder, "damaged.wav").also { file ->
            file.writeBytes(ByteArray(DAMAGED_BYTES) { (it * 31).toByte() })
        }
    }

    fun file(id: String): File = files.getValue(id)

    /** A song whose file has these [bytes]. */
    fun add(id: String, extension: String, bytes: ByteArray): Track {
        files[id] = File(folder, "$id.$extension").also { it.writeBytes(bytes) }
        return Track(id, "Song $id", "Artist", "Album", durationMs = seconds * 1_000L)
    }

    private fun wav(file: File, bits: Int, hertz: Double) {
        val bytes = bits / 8
        val frames = RATE * seconds
        val size = frames * CHANNELS * bytes
        val buffer = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray()).putInt(36 + size).put("WAVE".toByteArray())
        buffer.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(CHANNELS.toShort())
            .putInt(RATE).putInt(RATE * CHANNELS * bytes)
            .putShort((CHANNELS * bytes).toShort()).putShort(bits.toShort())
        buffer.put("data".toByteArray()).putInt(size)
        for (frame in 0 until frames) {
            val value = (sin(2 * PI * hertz * frame / RATE) * 0.5 * (1 shl (bits - 1))).toInt()
            repeat(CHANNELS) {
                when (bits) {
                    16 -> buffer.putShort(value.toShort())

                    else -> {
                        buffer.put(value.toByte()).put((value shr 8).toByte())
                            .put((value shr 16).toByte())
                    }
                }
            }
        }
        file.writeBytes(buffer.array())
    }

    companion object {
        const val RATE = 8_000
        const val CHANNELS = 2
        const val SECONDS_OF_A_SONG = 4

        /** The player reads a WAV file in blocks of this length, and starts again at a block. */
        const val BLOCK_MS = 100L
        private const val DAMAGED_BYTES = 4_096
    }
}

/**
 * An audio output that plays on the clock of the player and writes down what it is told and what
 * it takes. It holds [CAPACITY_MS] of audio and plays it while it is told to play, so that the
 * position of the player follows the fake clock and nothing else. [soundedBytes] are the bytes that
 * it took while it was told to play: audio that sounds.
 */
@UnstableApi
class RecordingSink(
    val name: String,
    private val clock: Clock,
    private val opens: () -> Boolean = { true },
    /** Gets each block of audio that the output takes, with its time in the song. */
    private val heard: MutableList<Pair<Long, ByteArray>>? = null,
    /** Whether the output takes AAC as it is, so that the player needs no decoder for it. */
    private val takesAac: Boolean = false,
    private val order: () -> Int
) : AudioSink {
    private class Chunk(val startFrame: Long, val frames: Long, val presentationUs: Long)

    private val chunks = ArrayDeque<Chunk>()
    private var written = 0L
    private var playedBefore = 0L
    private var since = 0L
    private var rate = Songs.RATE
    private var frameSize = 4
    private var endOfStream = false
    private var parameters = PlaybackParameters.DEFAULT
    private var attributes: AudioAttributes? = null
    private var skipSilence = false
    private var listener: AudioSink.Listener? = null
    private var format = Format.Builder().build()
    private var advancing = false
    private var closedSince = C.TIME_UNSET

    /** Whether it took audio since the last flush. */
    var opened = false
        private set
    var toldToPlay = false
        private set
    var soundedBytes = 0L
        private set

    /** Every byte that it took, told to play or not. */
    var takenBytes = 0L
        private set

    /** The encoding of every stream that it was configured with. */
    val encodings = mutableListOf<Int>()

    /** What it was told lately, with the time of the clock, for the report of a fault. */
    val events = ArrayDeque<String>()

    private fun note(text: String) {
        events += "${clock.elapsedRealtime()} ms $text"
        if (events.size > EVENTS_KEPT) events.removeFirst()
    }

    /**
     * What is wrong with the way that it was used, one text for each fault: the player must not
     * tell an output to play twice, nor hand an output a buffer before it configured a stream. The
     * end of a stream comes without one, when a seek goes to the end of a song.
     */
    val faults = mutableListOf<String>()
    private var configured = false

    /** The place of its last configuration among those of both outputs. */
    var configuredAt = 0
        private set

    private fun played(): Long {
        val clockFrames = if (toldToPlay) (clock.elapsedRealtime() - since) * rate / 1_000 else 0
        return min(written, playedBefore + clockFrames)
    }

    override fun setListener(listener: AudioSink.Listener) {
        this.listener = listener
    }

    override fun supportsFormat(format: Format) = getFormatSupport(format) !=
        AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getFormatSupport(format: Format) = if ((
            format.sampleMimeType == "audio/raw" && Util.isEncodingLinearPcm(
                format.pcmEncoding
            )
            ) ||
        (takesAac && format.sampleMimeType == MimeTypes.AUDIO_AAC)
    ) {
        AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
    } else {
        AudioSink.SINK_FORMAT_UNSUPPORTED
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val first = chunks.firstOrNull() ?: return AudioSink.CURRENT_POSITION_NOT_SET
        val frame = played()
        if (frame > 0 && !advancing) {
            advancing = true
            listener?.onPositionAdvancing(clock.currentTimeMillis())
        }
        val chunk = chunks.lastOrNull { it.startFrame <= frame } ?: first
        val into = min(frame - chunk.startFrame, chunk.frames)
        return chunk.presentationUs + into * 1_000_000 / rate
    }

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        format = audioSinkConfig.format
        rate = format.sampleRate
        // AAC that is taken as it is counts as 16-bit samples, which is enough for a test of it.
        val encoding = if (format.sampleMimeType == MimeTypes.AUDIO_AAC) {
            C.ENCODING_PCM_16BIT
        } else {
            format.pcmEncoding
        }
        frameSize = Util.getPcmFrameSize(encoding, format.channelCount)
        encodings += format.pcmEncoding
        configuredAt = order()
        configured = true
        endOfStream = false
        note("configure encoding ${format.pcmEncoding}")
    }

    override fun play() {
        if (toldToPlay) faults += "The $name output was told to play twice"
        if (!toldToPlay) since = clock.elapsedRealtime()
        toldToPlay = true
        note("play")
    }

    override fun pause() {
        playedBefore = played()
        toldToPlay = false
        note("pause")
    }

    override fun handleDiscontinuity() {}

    /**
     * The output of Android opens when the first audio reaches it. One that does not open is tried
     * for [OPENING_MS] before the player hears of it, and the player is ready in that time, as it
     * is while the output still checks the first samples of a song.
     */
    private fun open(): Boolean {
        if (opened) return true
        val now = clock.elapsedRealtime()
        if (closedSince == C.TIME_UNSET) {
            opened = opens()
            if (opened) return true
            closedSince = now
        }
        if (now - closedSince < OPENING_MS) return false
        closedSince = C.TIME_UNSET
        note("does not open")
        throw AudioSink.InitializationException("The output is gone", 0, format, false, null)
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int
    ): Boolean {
        if (!configured) faults += "The $name output got a buffer before it was configured"
        if (!open()) return false
        val bytes = buffer.remaining()
        val frames = (bytes / frameSize).toLong()
        val capacity = CAPACITY_MS * rate / 1_000
        if (written > played() && written - played() + frames > capacity) return false
        chunks += Chunk(written, frames, presentationTimeUs)
        heard?.add(presentationTimeUs to ByteArray(bytes).also { buffer.duplicate().get(it) })
        written += frames
        takenBytes += bytes
        if (toldToPlay) soundedBytes += bytes
        buffer.position(buffer.limit())
        return true
    }

    override fun playToEndOfStream() {
        endOfStream = true
        note("play to end of stream")
    }

    override fun isEnded() = endOfStream && played() >= written

    override fun hasPendingData() = closedSince != C.TIME_UNSET || played() < written

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        parameters = playbackParameters
    }

    override fun getPlaybackParameters() = parameters

    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {
        skipSilence = skipSilenceEnabled
    }

    override fun getSkipSilenceEnabled() = skipSilence

    override fun setAudioAttributes(audioAttributes: AudioAttributes) {
        attributes = audioAttributes
    }

    override fun getAudioAttributes() = attributes

    override fun setAudioSessionId(audioSessionId: Int) {}

    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) {}

    override fun getAudioTrackBufferSizeUs() = CAPACITY_MS * 1_000

    override fun enableTunnelingV21() {}

    override fun disableTunneling() {}

    override fun setVolume(volume: Float) {}

    // An output keeps what it was told to do, to play or to pause, also after a flush.
    override fun flush() {
        chunks.clear()
        written = 0
        playedBefore = 0
        since = clock.elapsedRealtime()
        endOfStream = false
        advancing = false
        opened = false
        closedSince = C.TIME_UNSET
        note("flush")
    }

    override fun reset() {
        flush()
        toldToPlay = false
        configured = false
        note("reset")
    }

    private companion object {
        const val CAPACITY_MS = 2_000L
        const val OPENING_MS = 200L
        const val EVENTS_KEPT = 12
    }
}

/** Finds the file of a song by its id, as the app finds its stream, and loads it with [loads]. */
@UnstableApi
private class FileSources(context: Context, private val songs: Songs, loads: PlayerLoads) :
    MediaSource.Factory {
    private val files =
        DefaultMediaSourceFactory(context, SongExtractors(context)).setDownloadExecutor { loads }
            .setLoadErrorHandlingPolicy(SongLoadPolicy(ServerWaits(), HalfRandom))

    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider) =
        apply { files.setDrmSessionManagerProvider(provider) }

    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy) =
        apply { files.setLoadErrorHandlingPolicy(policy) }

    override fun getSupportedTypes() = files.supportedTypes

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val file = songs.file(mediaItem.mediaId)
        // The load of a longer file stops there until the player lets it go on, and the player
        // waits for the load, which runs on its thread.
        check(file.length() < ProgressiveMediaSource.DEFAULT_LOADING_CHECK_INTERVAL_BYTES) {
            "${file.name} is too long to load in one piece"
        }
        return files.createMediaSource(mediaItem.buildUpon().setUri(Uri.fromFile(file)).build())
    }
}

/** A lock on the processor that ends by [clock], as the one of Android ends by its own. */
@UnstableApi
class LockOnAClock(private val clock: Clock) : AwakeLock {
    private var until = 0L

    /** How often somebody asked for it. */
    var holds = 0
        private set

    /** How long it is held from now on when nobody gives it back. */
    val leftMs get() = (until - clock.elapsedRealtime()).coerceAtLeast(0)

    override val held get() = leftMs > 0

    override fun hold(ms: Long) {
        holds++
        until = clock.elapsedRealtime() + ms
    }

    override fun release() {
        until = 0
    }
}

/**
 * The player of the app, built by the code that the service uses, with the fake clock of the Media3
 * test tools and outputs that record what they are given. A song is a file of [songs].
 *
 * The clock moves only when the harness moves it, in steps of [STEP_MS], and the songs load on the
 * thread of the player (see [PlayerLoads]). Nothing depends on the time that the machine takes, so
 * a run is the same every time. The harness saves the queue as the service does and restores it as
 * the screen does, so that a test can stop the player and build it again.
 */
@UnstableApi
class PlayerHarness(
    private val context: Context,
    val songs: Songs,
    private val shuffleSeed: Long = 0
) {
    // The clock moves only when the harness moves it.
    val clock = FakeClock(false)
    val loads = PlayerLoads()
    val preferences: SharedPreferences =
        context.getSharedPreferences("player-test", Context.MODE_PRIVATE)
    lateinit var player: ExoPlayer
        private set
    lateinit var float: RecordingSink
        private set
    lateinit var integer: RecordingSink
        private set
    val errors = mutableListOf<Throwable>()

    /** The decoders of the phone, for the players that are built from now on. */
    var decoders: MediaCodecSelector = MediaCodecSelector.DEFAULT
    private var configurations = 0

    /** Whether an output opens, asked by its name each time that audio reaches a new one. */
    var opens: (name: String) -> Boolean = { true }

    /** Whether a music video plays beside the player. */
    var videoPlays = false

    /** Where the outputs of the players that are built from now on write what they take. */
    var heard: MutableList<Pair<Long, ByteArray>>? = null

    /** Whether the outputs of the players that are built from now on take AAC as it is. */
    var takesAac = false

    /** Whether the songs count as files on the device, or as streams. */
    var onDevice = true

    /** The lines that the recovery of the player writes. */
    val recoveries = mutableListOf<String>()
    lateinit var recovery: PlaybackRecovery
        private set

    /** The scope of the service, in which the recovery waits. */
    lateinit var scope: CoroutineScope
        private set

    /** The lock of the recovery, which keeps the phone awake. */
    lateinit var lock: LockOnAClock
        private set

    /**
     * How long the phone slept. The clock of the player and the waits stand still in that time.
     */
    var sleptMs = 0L
    private val sleepers = mutableListOf<Pair<Long, CompletableDeferred<Unit>>>()

    /** Whether a try of the recovery waits for its time. */
    val waits get() = sleepers.isNotEmpty()

    fun build() {
        errors.clear()
        configurations = 0
        val renderers = OpenTuneRenderers(
            context,
            { _, floatSamples, _ ->
                val name = if (floatSamples) "float" else "integer"
                RecordingSink(name, clock, { opens(name) }, heard, takesAac) {
                    ++configurations
                }.also { if (floatSamples) float = it else integer = it }
            },
            // The decoder answers in the call that asks for it, so that a run is the same every
            // time.
            adapters = { DefaultMediaCodecAdapterFactory(it).forceDisableAsynchronous() }
        )
        renderers.setMediaCodecSelector(decoders)
        player = buildOpenTunePlayer(
            context,
            renderers,
            FileSources(context, songs, loads),
            clock
        )
        // The queue is shuffled as in the service. No song counts as played lately.
        player.addListener(
            ShuffledQueue(
                player,
                CoroutineScope(Dispatchers.Unconfined),
                { 0 },
                { emptySet() },
                {},
                Random(shuffleSeed)
            )
        )
        // Playback goes on after a failure as in the service, and its waits follow the clock.
        sleepers.clear()
        recoveries.clear()
        scope = CoroutineScope(Dispatchers.Unconfined + Job())
        lock = LockOnAClock(clock)
        recovery = PlaybackRecovery(
            player,
            scope,
            lock,
            { recoveries += it },
            { videoPlays },
            { onDevice && SongDataSource.isFile(it) },
            ServerWaits { clock.elapsedRealtime() + sleptMs },
            { clock.elapsedRealtime() + sleptMs },
            { ms ->
                val passed = CompletableDeferred<Unit>()
                val sleeper = clock.elapsedRealtime() + ms to passed
                sleepers += sleeper
                try {
                    passed.await()
                } finally {
                    sleepers -= sleeper
                }
            },
            HalfRandom
        )
        player.addAnalyticsListener(recovery)
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                errors += error
                recovery.failed(error) { again ->
                    recoveries += if (again) "retrying" else "skipping"
                }
            }
        })
    }

    /** The item of the queue for [track]: the app sets items without an address of the stream. */
    fun item(track: Track, manual: Boolean = false): MediaItem = unresolvedItem(track, manual)

    fun setQueue(tracks: List<Track>, index: Int = 0, positionMs: Long = 0) {
        player.setMediaItems(tracks.map { item(it) }, index, positionMs)
        player.prepare()
    }

    /** Adds [track] as "play next" or as "add to queue", as the app does. */
    fun add(track: Track, playNext: Boolean) {
        val at = QueueOrder.insertIndex(
            player.manualMarks(),
            player.currentMediaItemIndex,
            playNext
        )
        player.addMediaItem(at, item(track, manual = true))
    }

    private fun handled() {
        val over = sleepers.filter { it.first <= clock.elapsedRealtime() }
        sleepers -= over.toSet()
        over.forEach { it.second.complete(Unit) }
        TestPlayerRunHelper.advance(player).untilPendingCommandsAreFullyHandled()
    }

    /** Runs the load that waits the longest while the loads are held. */
    fun loadNext() {
        // The player asks for a song when it has handled the commands before.
        handled()
        check(loads.waiting > 0) { "The player asked for no song" }
        clock.createHandler(player.playbackLooper, null).post(loads::runNext)
        handled()
    }

    /** Runs every load that waits, and holds none from now on. */
    fun loadRest() {
        loads.held = false
        while (loads.waiting > 0) loadNext()
    }

    /** The headphones are unplugged, which Android tells every app that plays. */
    fun unplugHeadphones() {
        context.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        shadowOf(Looper.getMainLooper()).idle()
        settle()
    }

    /** Another app begins to play, so Android takes the audio focus away for good. */
    fun loseTheFocus() {
        val focus = shadowOf(context.getSystemService(AudioManager::class.java))
            .lastAudioFocusRequest
        clock.createHandler(player.playbackLooper, null).post {
            focus.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        }
        settle()
    }

    /** The clock moves by [ms], and the player does what it has to do in that time. */
    fun tick(ms: Long = STEP_MS) {
        clock.advanceTime(ms)
        handled()
    }

    /** Runs the player until it has handled every command and has loaded what it loads. */
    fun settle() {
        loaded()
        // The player does its work every 10 ms. It starts the outputs when it became ready, so
        // the work that is due now is done before anything is read.
        clock.advanceTime(WORK_MS)
        loaded()
        // A change of the queue at the end of the song that plays takes the player two passes
        // to start the outputs again. They follow the player within five. A change in the last
        // block of a song leaves nothing of it to play, so they follow when the next song starts.
        val lastBlock = songs.seconds * 1_000 - player.currentPosition <= Songs.BLOCK_MS
        val most = OUTPUT_PASSES + if (lastBlock) Songs.BLOCK_MS / WORK_MS else 0L
        var passes = 0
        while (passes++ < most &&
            player.isPlaying != (float.toldToPlay || integer.toldToPlay)
        ) {
            clock.advanceTime(WORK_MS)
            loaded()
        }
    }

    /**
     * Moves the clock until the player is ready and loads nothing. The player looks at its songs
     * in the work that it does every 10 ms, or every second while it is paused. A change of the
     * repeat mode that drops the song that loads leaves the player saying that it loads until that
     * work, so a wait for the end of the load without the clock would never end.
     */
    private fun loaded() {
        handled()
        var waited = 0L
        while (player.playbackState == Player.STATE_BUFFERING || player.isLoading) {
            check(waited++ < SETTLE_MS) {
                "The player did not settle in $SETTLE_MS ms of its clock: state " +
                    "${player.playbackState}, loading ${player.isLoading}"
            }
            clock.advanceTime(1)
            handled()
        }
    }

    /** Lets the player play for [ms] of its clock, or until the queue ends or it is paused. */
    fun playFor(ms: Long) {
        val start = player.currentMediaItemIndex
        var left = ms
        while (left > 0 && player.playWhenReady && player.playbackState == Player.STATE_READY &&
            player.currentMediaItemIndex == start
        ) {
            val step = min(left, STEP_MS)
            tick(step)
            settle()
            left -= step
        }
    }

    /** Lets [ms] of the clock pass, whatever the player does. */
    fun idle(ms: Long) {
        var left = ms
        while (left > 0) {
            val step = min(left, STEP_MS)
            tick(step)
            settle()
            left -= step
        }
    }

    /** The queue as the service writes it, and as the service reads it back. */
    fun save() {
        preferences.edit().putQueue(HeldQueue(player).snapshot()).commit()
    }

    fun saved(): SavedQueue.Restored? = SavedQueue.read(preferences.all) { text ->
        runCatching { JsonCodec.decodeTracks(text) }.getOrNull()
    }

    /** The service ends: it writes the queue, and the player is released. */
    fun stop() {
        if (player.mediaItemCount > 0) save()
        kill()
    }

    /** The process dies: nothing is written, and the player is gone. */
    fun kill() {
        player.release()
    }

    /** A new player with the queue of the last save, as the service puts it back. */
    fun restore(): Boolean {
        build()
        val restored = saved() ?: return false
        player.restore(
            restored,
            restored.tracks.mapIndexed { place, track -> item(track, restored.manual[place]) }
        )
        player.prepare()
        return true
    }

    fun ids(): List<String> = (0 until player.mediaItemCount).map {
        player.getMediaItemAt(it).mediaId
    }

    companion object {
        /** The steps of the clock, in ms. */
        const val STEP_MS = 100L
        private const val WORK_MS = 10L
        private const val OUTPUT_PASSES = 5
        private const val SETTLE_MS = 2_000L
    }
}
