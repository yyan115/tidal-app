package io.github.yyan115.opentune

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The format line of the player names the format of the song that plays from the moment it is
 * known. An event of the player, such as a pause, a change of repeat or the screen coming back
 * after the phone was locked, never blanks it, which would show "SOURCE" for a moment.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlayerFormatTest {
    @get:Rule(order = -4)
    val cleanup = LibraryCleanup()

    @get:Rule(order = -3)
    val emptyPlayer = EmptyPlayer()

    @get:Rule(order = -2)
    val tidal = FakeTidal()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity.application as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    @Test fun eventsOfThePlayerNeverBlankAKnownFormat() {
        val segments = FlacSegments()
        tidal.manifest = segments.manifest(tidal.audioAddress)
        tidal.audio["init.mp4"] = segments.initialization
        tidal.audio["seg1.m4s"] = segments.first
        tidal.audio["seg2.m4s"] = segments.second
        // A song of TIDAL whose record has no format: only the stream that plays knows it, as for
        // every song that is not downloaded.
        val song = Track("2200401", "Format Walk", "Format Artist", durationMs = 2_000)
        compose.awaitThePlayer(model)
        compose.runOnIdle {
            model.settings { it.copy(offline = false, welcomeDone = true, setupPending = false) }
            model.play(listOf(song), 0, "", shuffle = false)
        }
        compose.waitUntil(20_000) { model.state.value.playback.quality.isNotBlank() }
        val seen = CopyOnWriteArrayList<String>()
        val watch = CoroutineScope(Dispatchers.Main.immediate).launch {
            model.state.collect { seen += it.playback.quality }
        }
        try {
            repeat(3) {
                // Each change comes back from the player as an event, and the screen state is
                // rebuilt from it.
                val repeat = model.state.value.playback.repeat
                compose.runOnIdle { model.toggleRepeat() }
                compose.waitUntilWhileThePhoneRuns { model.state.value.playback.repeat != repeat }
            }
        } finally {
            watch.cancel()
        }
        assertTrue(
            "The format stays known through every event: $seen",
            seen.isNotEmpty() && seen.none { it.isBlank() }
        )
    }
}
