package io.github.yyan115.opentune

import android.content.ComponentName
import android.os.Debug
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
import io.github.yyan115.opentune.LongPlayRules.Reading
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.data.DebugLog
import io.github.yyan115.opentune.data.Fault
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Songs play back to back for a set time with the fake TIDAL, as a listener plays them for an
 * evening: the app asks the fake service for every stream, the player loads the next song while the
 * one before plays, and nobody touches it. The run keeps three rules, see [LongPlayRules]: every
 * song plays to its end in the order of the queue and none is skipped, the sound never stops
 * between songs for longer than a limit, and the memory stays steady.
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

    /** What the process holds now: the Java heap after a collection, the native heap and all. */
    private fun read(atMs: Long): Reading {
        Runtime.getRuntime().gc()
        val info = Debug.MemoryInfo().also(Debug::getMemoryInfo)
        val java = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } / 1024
        val native = Debug.getNativeHeapAllocatedSize() / 1024
        return Reading(atMs, java, native, info.totalPss.toLong())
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

    private fun report(
        minutes: Long,
        queued: Int,
        observer: Observer,
        readings: List<Reading>,
        problems: List<String>
    ): String {
        val longest = observer.silences.maxOfOrNull { it.lengthMs } ?: 0
        val table = readings.joinToString("\n") {
            val memory = "java ${it.javaKb} kB, native ${it.nativeKb} kB, process ${it.totalKb} kB"
            "${it.atMs / 1000} s: $memory"
        }
        val verdict = if (problems.isEmpty()) {
            "No rule was broken."
        } else {
            "Broken rules:\n" + problems.joinToString("\n")
        }
        val played = observer.changes.size
        return "Long play run of $minutes minutes, $queued songs queued, $played songs " +
            "played to their end, longest silence $longest ms, " +
            "${observer.errors.size} player errors.\n" +
            "$verdict\nMemory readings:\n$table\n"
    }

    @Test fun songsPlayBackToBackWithTheSoundNeverStoppingAndTheMemorySteady() {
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
        val readings = mutableListOf<Reading>()
        val problems = mutableListOf<String>()
        try {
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
            while (elapsed() < runMs && problems.isEmpty()) {
                if (elapsed() >= nextReading) {
                    readings += read(elapsed())
                    nextReading += READING_MS
                }
                Thread.sleep(500)
                problems += breakSoFar(observer, elapsed(), songMs)
            }
            if (problems.isEmpty()) problems += LongPlayRules.memory(readings)
            val fewest = runMs / (songMs + LongPlayRules.MAX_SILENCE_MS) - 1
            if (problems.isEmpty() && observer.changes.size < fewest) {
                problems += "Only ${observer.changes.size} songs played in $minutes minutes"
            }
            problems += playerFaults(wallStart).map { "The app wrote: $it" }
        } finally {
            onMain {
                controller.removeListener(observer)
                controller.stop()
                controller.clearMediaItems()
                controller.release()
            }
        }
        val text = report(minutes, queued, observer, readings, problems)
        val extras = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
        val directory = (extras?.let(::File) ?: File(app.getExternalFilesDir(null), "reports"))
        File(directory.apply { mkdirs() }, "long-play.txt").writeText(text)
        Log.i("LongPlay", text)
        if (problems.isNotEmpty()) {
            fail("The long play run broke ${problems.size} rules. ${problems.first()}\n$text")
        }
    }

    /** The rules that a run breaks while it goes on, so that a broken run ends at once. */
    private fun breakSoFar(observer: Observer, now: Long, songMs: Long): List<String> {
        val since = observer.silentSince
        val ongoing = if (since >= 0) listOf(LongPlayRules.Silence(since, now)) else emptyList()
        val deaf = "No sound was played in the first minute"
        val order = LongPlayRules.songs(observer.changes.toList(), songMs, observer.firstSoundMs)
        return order.take(1) +
            LongPlayRules.silences(observer.silences.toList() + ongoing).take(1) +
            observer.errors.take(1).map { "The player reported the error $it" } +
            listOfNotNull(deaf.takeIf { observer.firstSoundMs < 0 && now > FIRST_SOUND_MS })
    }

    private companion object {
        const val READING_MS = 30_000L
        const val FIRST_SOUND_MS = 60_000L
    }
}
