package io.github.yyan115.opentune

import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.playback.ProcessorLock
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The locks on the processor while a song waits for its next try, as Android lists them. The player
 * library gives its lock back when the song fails, and a phone with its screen off sleeps when
 * nobody holds one.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class AwakeBetweenTriesOnAPhoneTest {
    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -3)
    val outputs = AndroidOutputs()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private lateinit var song: Track

    /** Whether Android opens no output, as while it starts its audio service again. */
    @Volatile private var closed = false

    @Before fun prepare() {
        compose.runOnIdle {
            model.clearQueue()
            model.settings { it.copy(offline = false, welcomeDone = true, bitPerfect = false) }
        }
        val file = File(app.filesDir, "awake-between-tries.flac")
        InstrumentationRegistry.getInstrumentation().context.assets.open("night-walk.flac")
            .use { input -> file.outputStream().use(input::copyTo) }
        song = Track(
            "local:awake-between-tries",
            "Night Walk",
            "Awake",
            "Local audio checks",
            durationMs = 30_000,
            localUri = Uri.fromFile(file).toString()
        )
        app.library.save(song)
        val releases = AudioTrackAudioOutputProvider.Builder(app).build()
        val recorded = app.audioOutputs
        app.audioOutputs = { output ->
            if (closed) {
                // The player counts the time that an output stays closed only while no earlier
                // output is being released.
                output.release()
                while (releases.hasPendingReleases()) Thread.sleep(1)
                throw AudioOutputProvider.InitializationException()
            }
            recorded(output)
        }
        compose.awaitThePlayer(model)
    }

    @After fun clean() {
        closed = false
        compose.runOnIdle { model.stopPlayback() }
    }

    /** The names of the locks on the processor that are held now by the app or its player. */
    private fun locks(): Set<String> = ScreenOverride.shell("dumpsys power")
        .substringAfter("Wake Locks: size=").substringBefore("\n\n").lines()
        .filter { it.trim().startsWith("PARTIAL_WAKE_LOCK") }
        .map { it.substringAfter('\'').substringBefore('\'') }
        .filter { it == OWN || it == OF_THE_PLAYER }.toSet()

    /**
     * Waits until the [expected] locks stay for half a second, and names the ones that Android had
     * last. At the start of a try the lock of the app is held alone for a moment, also when nobody
     * holds one during the wait before it.
     */
    private fun awaitLocks(what: String, expected: Set<String>) {
        var last = emptySet<String>()
        var since: Long? = null
        val end = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < end) {
            last = locks()
            val now = SystemClock.elapsedRealtime()
            since = if (last == expected) since ?: now else null
            if (since != null && now - since >= 500) return
        }
        assertEquals("$what, ${app.debugLog.entries().takeLast(5).map { it.text }}", expected, last)
    }

    /**
     * The song fails, and the player waits for its next try. The queue holds the song several
     * times, so the waits go on for longer than a slow phone needs to name its locks.
     */
    private fun failAndWait() {
        closed = true
        compose.runOnIdle { model.play(List(5) { song }, 0, "", shuffle = false) }
        awaitLocks("Only the lock of the app is held during a wait", setOf(OWN))
    }

    // Fixes: Music staying silent after a short failure while the screen is off
    @Test fun theAppKeepsThePhoneAwakeBetweenTheTriesAndLeavesItToThePlayerAfterThem() {
        failAndWait()
        closed = false
        compose.waitUntil(20_000) {
            model.state.value.playback.playing && outputs.playedMs() > 300
        }
        awaitLocks("Only the lock of the player is held while a song plays", setOf(OF_THE_PLAYER))
    }

    // Fixes: Music staying silent after a short failure while the screen is off
    @Test fun aPauseAndAStopLetThePhoneSleep() {
        val player = compose.runOnIdle { checkNotNull(PlaybackService.openSession).player }
        val waysOut = mapOf("pause" to { player.pause() }, "stop" to { player.stop() })
        for ((name, act) in waysOut) {
            failAndWait()
            compose.runOnIdle(act)
            // The player gives its own lock back on another thread, a moment later.
            assertFalse("$name: the app holds its lock", OWN in locks())
            awaitLocks(name, emptySet())
            compose.runOnIdle { model.stopPlayback() }
        }
    }

    /** A shorter hold takes the place of a longer one, as when a wait ends before its time. */
    @Test fun aLockThatIsHandedOverEndsAfterASecond() {
        val lock = ProcessorLock(app, "test")
        lock.hold(60_000)
        assertTrue(lock.held)
        lock.handOver()
        compose.waitUntil(10_000) { !lock.held }
    }

    private companion object {
        const val OWN = "OpenTune:next-try"
        const val OF_THE_PLAYER = "ExoPlayer:WakeLockManager"
    }
}
