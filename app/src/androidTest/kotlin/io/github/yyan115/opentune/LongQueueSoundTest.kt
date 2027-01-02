package io.github.yyan115.opentune

import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.PlaybackService
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val SONGS = 10_000

/**
 * The longest song that the queue of the test needs: the player loads the songs after a short one
 * at once, and the queue goes to Android again for each of them.
 */
private const val SONG_SECONDS = 240

/**
 * How many times as long a new order may take as taking the songs out and putting them back. A new
 * order that moved places for each song took several times that.
 */
private const val MOST_TIMES_LINEAR = 8

/**
 * A new order of a play queue of ten thousand songs does not keep the thread of the player, which
 * also feeds the sound, much longer than taking the songs out and putting them back does. The two
 * are measured as time of the processor on the same phone, so the result does not depend on how
 * fast the phone is. Work that grows with the square of the length takes several times as long.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class LongQueueSoundTest {
    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -3)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -2)
    val tidal = FakeTidal()

    @get:Rule(order = -1)
    val outputs = AndroidOutputs()

    @get:Rule(order = 0)
    val compose = createAndroidComposeRule<MainActivity>()
    private val app
        get() = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val file by lazy { silentSong() }

    private fun silentSong() = File(app.filesDir, "long-queue.wav").apply {
        val rate = 8_000
        val data = rate * 2 * SONG_SECONDS
        outputStream().buffered().use { out ->
            out.write(
                ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).put("RIFF".toByteArray())
                    .putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1)
                    .putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
                    .put("data".toByteArray()).putInt(data).array()
            )
            val second = ByteArray(rate * 2)
            repeat(SONG_SECONDS) { out.write(second) }
        }
    }

    private fun queue() = model.state.value.playback.queue.map { it.id }

    /** The player of the session, which the controls of the app and of Android use. */
    private val held get() = checkNotNull(PlaybackService.openSession).player

    private fun playerThread() = Thread.getAllStackTraces().keys.filterIsInstance<HandlerThread>()
        .first { it.name == "ExoPlayer:Playback" && it.isAlive }

    /** Waits until Android has played [ms] more of the output. */
    private fun hear(ms: Long) {
        val end = outputs.playedMs() + ms
        compose.waitUntil(30_000) { outputs.playedMs() >= end }
    }

    /**
     * The time of the processor that the thread of the player needs for [change], which the main
     * thread makes in one turn. The sound goes on afterwards, in the same output.
     */
    private fun work(what: String, change: () -> Unit): Long {
        hear(1_000)
        val opened = outputs.opened
        val player = Handler(playerThread().looper)
        val done = CountDownLatch(1)
        var from = 0L
        var to = 0L
        compose.runOnIdle {
            player.post { from = SystemClock.currentThreadTimeMillis() }
            change()
            player.post {
                to = SystemClock.currentThreadTimeMillis()
                done.countDown()
            }
        }
        assertTrue(done.await(60, TimeUnit.SECONDS))
        hear(1_000)
        assertEquals("$what opened another output", opened, outputs.opened)
        return to - from
    }

    /** Takes the songs after the current one out and puts them back, which moves no place. */
    private fun takeOutAndPutBack() {
        val from = held.currentMediaItemIndex + 1
        val songs = (from until held.mediaItemCount).map(held::getMediaItemAt)
        held.removeMediaItems(from, held.mediaItemCount)
        held.addMediaItems(songs)
    }

    @Before fun begin() {
        tidal.logs = { false }
        compose.runOnIdle {
            model.settings { it.copy(welcomeDone = true, setupPending = false, offline = false) }
        }
        compose.awaitThePlayer(model)
    }

    @Test fun aNewOrderOfTenThousandSongsIsLittleWorkForTheThreadThatFeedsTheSound() {
        val songs = (1..SONGS).map {
            Track(
                "local:sound-$it",
                "Queued $it",
                "Scale Artist",
                "Scale Album",
                "album-8",
                durationMs = SONG_SECONDS * 1_000L,
                localUri = Uri.fromFile(file).toString()
            )
        }
        val order = songs.map { it.id }
        compose.runOnIdle { model.play(songs) }
        compose.waitUntil(30_000) { model.state.value.playback.playing && queue() == order }

        // The first round warms up the code of the player, which is slow until the phone has
        // compiled it.
        val _ = work("the first songs taken out and put back", ::takeOutAndPutBack)
        val linear = work("the songs taken out and put back", ::takeOutAndPutBack)
        val on = work("shuffle on") { held.shuffleModeEnabled = true }
        compose.waitUntil(30_000) { model.state.value.playback.shuffle && queue() != order }
        compose.runOnIdle { model.jumpTo(SONGS / 2) }
        compose.waitUntil(30_000) {
            model.state.value.playback.let { it.playing && it.index == SONGS / 2 }
        }
        val off = work("shuffle off") { held.shuffleModeEnabled = false }
        compose.waitUntil(30_000) { !model.state.value.playback.shuffle && queue() == order }
        Log.i("LongQueueSound", "linear=$linear ms, shuffle on=$on ms, shuffle off=$off ms")
        val most = linear * MOST_TIMES_LINEAR
        assertTrue("Shuffle on took $on ms, taking out and putting back $linear ms", on <= most)
        assertTrue("Shuffle off took $off ms, taking out and putting back $linear ms", off <= most)
        compose.runOnIdle { model.stopPlayback() }
        file.delete()
    }
}
