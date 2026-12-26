package io.github.yyan115.opentune

import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The queue goes on after a song that is followed by one that cannot be played. Whether the last
 * part of a song finds room in the output of Android at once depends on the length of the song, so
 * songs of several lengths are played.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class SongEndTest {
    @get:Rule(order = -4)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -3)
    val outputs = AndroidOutputs()

    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val files = mutableListOf<File>()

    @Before fun prepare() = compose.runOnIdle {
        model.clearQueue()
        model.settings { it.copy(offline = false, welcomeDone = true, bitPerfect = false) }
    }

    @After fun clean() {
        compose.runOnIdle { model.stopPlayback() }
        files.forEach { it.delete() }
    }

    private fun song(name: String, frames: Int?): Track {
        val file = File(app.filesDir, "end-$name.wav").also { files += it }
        frames?.let { file.writeBytes(SongFiles.wav(16, RATE, it) { index -> index % 1_000 }) }
        return Track(
            "local:end-$name",
            name,
            "Song ends",
            "Local audio checks",
            durationMs = (frames ?: RATE) * 1_000L / RATE,
            localUri = Uri.fromFile(file).toString(),
            quality = "test"
        ).also(app.library::save)
    }

    // Fixes: Playback stopping before a song that is late or cannot be played
    @Test fun theQueueGoesOnAfterASongOfAnyLengthBeforeAFileThatIsGone() {
        val start = System.currentTimeMillis()
        val lengths = (0 until 10).map { 40_000 + it * 2_741 }
        val slow = lengths.filter { frames ->
            val queue =
                listOf(song("$frames", frames), song("gone", null), song("after", 2 * RATE))
            val begin = System.currentTimeMillis()
            compose.runOnIdle { model.play(queue, 0, "", shuffle = false) }
            // An output that stands still is opened again after five seconds.
            compose.waitUntil(15_000) { model.state.value.playback.index == 2 }
            val took = System.currentTimeMillis() - begin
            compose.runOnIdle { model.stopPlayback() }
            took > frames * 1_000L / RATE + 3_000
        }
        assertEquals("Lengths after which the queue stood still", emptyList<Int>(), slow)
        val stalls = app.debugLog.entries().filter { it.at >= start && "output stalled" in it.text }
        assertEquals("Outputs that stood still", emptyList<String>(), stalls.map { it.text })
    }

    private companion object {
        const val RATE = 48_000
    }
}
