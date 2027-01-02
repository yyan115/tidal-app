package io.github.yyan115.opentune

import android.content.ComponentName
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONObject
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Songs play back to back for a set time with the fake TIDAL, as a listener plays them for an
 * evening: the app asks the fake service for every stream, the player loads the next song while the
 * one before plays, and nobody touches it. The run keeps two rules, see [LongPlayRules]: every song
 * plays to its end in the order of the queue and none is skipped, and the sound never stops between
 * songs for longer than a limit. What the run costs the phone goes into long-play.json, see
 * [LongPlayMeasure], and the nightly run holds it to budgets: the growth of the memory, the
 * processor time, the data of each song and the files that the app keeps.
 *
 * The runner argument longPlayMinutes sets the time and starts the run. Without it the test is
 * skipped, so the checks of a pull request leave it out and the nightly run starts it.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class LongPlayTest {
    @get:Rule(order = -4)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val tidal = FakeTidal()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    /** What a controller of the player reports about the run, with the time of each report. */
    private class Observer(private val elapsed: () -> Long) : Player.Listener {
        val changes = CopyOnWriteArrayList<LongPlayRules.Change>()
        val silences = CopyOnWriteArrayList<LongPlayRules.Silence>()
        val errors = CopyOnWriteArrayList<String>()

        /** The time of the first sound in milliseconds after the start of the run, or -1. */
        @Volatile var firstSoundMs = -1L

        @Volatile var silentSince = -1L

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            if (firstSoundMs < 0) return
            val automatic = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
            changes += LongPlayRules.Change(
                oldPosition.mediaItemIndex,
                newPosition.mediaItemIndex,
                elapsed(),
                automatic
            )
        }

        // The player is silent when it is told to play and plays nothing. The time before the first
        // sound is the start of the run and is not counted.
        override fun onEvents(player: Player, events: Player.Events) {
            val now = elapsed()
            if (player.isPlaying && firstSoundMs < 0) firstSoundMs = now
            val silent = firstSoundMs >= 0 && player.playWhenReady && !player.isPlaying &&
                player.playbackState != Player.STATE_ENDED
            if (silent && silentSince < 0) silentSince = now
            if (!silent && silentSince >= 0) {
                silences += LongPlayRules.Silence(silentSince, now)
                silentSince = -1
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            errors += error.errorCodeName
        }
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun connect(): MediaController {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        return onMain { MediaController.Builder(context, token).buildAsync() }.get()
    }

    /** The lines of the debug log since [since] about a fault of the player or a skipped song. */
    private fun playerFaults(since: Long): List<String> {
        val faults = listOf(
            Fault.OUTPUT_STALLED, Fault.OUTPUT_STALLED_AGAIN, Fault.OUTPUT_ERROR,
            Fault.DECODER_ERROR, Fault.PLAYBACK_ERROR, Fault.PLAYER_UNREACHABLE,
            Fault.LOAD_FAILED, Fault.CRASH, Fault.CRASH_NATIVE, Fault.NOT_RESPONDING
        ).map { it.text }
        val skips = listOf("skipping to next song", "playback stopped")
        return app.debugLog.entries().filter { entry ->
            val category = entry.category
            val fault = category == DebugLog.Category.ERROR && faults.any(entry.text::startsWith)
            val skip = category == DebugLog.Category.PLAYER && skips.any(entry.text::startsWith)
            entry.at >= since && (fault || skip)
        }.map { it.text }
    }

    @Test fun songsPlayBackToBackAndTheSoundNeverStops() {
        val argument = InstrumentationRegistry.getArguments().getString("longPlayMinutes")
        val minutes = argument?.toLongOrNull()
        assumeTrue("The long play run belongs to the nightly run", minutes != null)
        val runMs = checkNotNull(minutes) * 60_000
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val stream = FlacStream(assets.open("night-walk.flac").use { it.readBytes() })
        val songMs = (stream.seconds * 1000).toLong()
        // Every song has a stream of its own in the fake service, so the app loads and parses a new
        // manifest and new files for each of them, as it does for a real queue.
        tidal.manifestFor = { id -> stream.manifest(tidal.audioAddress + id + "/") }
        tidal.audio += stream.files()
        tidal.logs = { it.contains("playbackinfopostpaywall") }
        val queued = (runMs / songMs).toInt() + 3
        val songs = List(queued) {
            val id = "${9_000_000 + it}"
            val title = "Long play song ${it + 1}"
            Track(id, title, "Long Play Artist", "Long Play Album", "album-9", null, songMs)
        }
        val wallStart = System.currentTimeMillis()
        val began = SystemClock.elapsedRealtime()
        val elapsed = { SystemClock.elapsedRealtime() - began }
        val observer = Observer(elapsed)
        val controller = connect()
        onMain { controller.addListener(observer) }
        val measure = LongPlayMeasure(app, readings = (runMs / READING_MS).toInt() + 3)
        val problems = mutableListOf<String>()
        val files: JSONObject
        try {
            compose.awaitThePlayer(model)
            compose.runOnIdle {
                model.settings {
                    it.copy(
                        offline = false,
                        welcomeDone = true,
                        setupPending = false,
                        autoplay = false,
                        downloadSaved = false,
                        downloadPlayed = false,
                        normalization = "off",
                        visualizer = false
                    )
                }
                model.play(songs, 0, "", shuffle = false)
            }
            var nextReading = 0L
            val stops = mutableListOf<LongPlayRules.Stop>()
            while (elapsed() < runMs && problems.isEmpty()) {
                if (elapsed() >= nextReading) {
                    measure.read(elapsed())
                    nextReading += READING_MS
                }
                val asleep = elapsed()
                Thread.sleep(500)
                // A pause that ends this late was a stop of the phone, and the player stood too.
                if (elapsed() - asleep > 750) stops += LongPlayRules.Stop(asleep + 500, elapsed())
                problems += breakSoFar(observer, elapsed(), songMs, stops)
            }
            measure.read(elapsed())
            val fewest = runMs / (songMs + LongPlayRules.MAX_SILENCE_MS) - 1
            if (problems.isEmpty() && observer.changes.size < fewest) {
                problems += "Only ${observer.changes.size} songs played in $minutes minutes"
            }
            problems += playerFaults(wallStart).map { "The app wrote: $it" }
            files = measure.files()
        } finally {
            onMain {
                controller.removeListener(observer)
                controller.stop()
                controller.clearMediaItems()
                controller.release()
            }
        }
        val longest = observer.silences.maxOfOrNull { it.lengthMs } ?: 0
        val played = observer.changes.size
        val text = "$played of $queued songs played to their end in $minutes minutes, longest " +
            "silence $longest ms, ${observer.errors.size} player errors"
        Log.i("LongPlay", text)
        val extras = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
        val directory = (extras?.let(::File) ?: File(app.getExternalFilesDir(null), "reports"))
        File(directory.apply { mkdirs() }, "long-play.json")
            .writeText(measure.report(played, longest, problems, tidal.served, files))
        if (problems.isNotEmpty()) {
            val all = problems.joinToString("\n")
            fail("The long play run broke ${problems.size} rules. ${problems.first()}\n$text\n$all")
        }
    }

    /** The rules that a run breaks while it goes on, so that a broken run ends at once. */
    private fun breakSoFar(
        observer: Observer,
        now: Long,
        songMs: Long,
        stops: List<LongPlayRules.Stop>
    ): List<String> {
        val since = observer.silentSince
        val ongoing = if (since >= 0) listOf(LongPlayRules.Silence(since, now)) else emptyList()
        val deaf = "No sound was played in the first minute"
        val order =
            LongPlayRules.songs(observer.changes.toList(), songMs, observer.firstSoundMs, stops)
        return order.take(1) +
            LongPlayRules.silences(observer.silences.toList() + ongoing, stops).take(1) +
            observer.errors.take(1).map { "The player reported the error $it" } +
            listOfNotNull(deaf.takeIf { observer.firstSoundMs < 0 && now > FIRST_SOUND_MS })
    }

    private companion object {
        const val READING_MS = 30_000L
        const val FIRST_SOUND_MS = 60_000L
    }
}
