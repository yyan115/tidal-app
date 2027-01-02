package io.github.yyan115.opentune

import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.MainViewModel
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/**
 * The buttons of a watch reach the player. A companion app such as Gadgetbridge is another app with
 * notification access that takes the first active media session and calls play, pause, next and
 * previous on it. A service of the test package does the same here.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class WatchControlTest {
    @get:Rule(order = -2)
    val cleanup = LibraryCleanup()

    @get:Rule(order = 0)
    val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule(order = 1)
    val companion = CompanionApp()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as OpenTuneApp
    private val model get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    @IgnorableReturnValue
    private fun shell(command: String) = companion.shell(command)

    /** Sends a button to the companion app and returns the package whose player got it. */
    @IgnorableReturnValue
    private fun press(command: String) = companion.send(command)

    private lateinit var songs: List<Track>

    /** The songs are in the library before the screen starts, so its first reading has them. */
    @get:Rule(order = -1)
    val library = object : ExternalResource() {
        override fun before() {
            songs = (1..3).map { number ->
                val file = File(app.filesDir, "watch-$number.flac")
                instrumentation.context.assets.open("night-walk.flac").use { input ->
                    file.outputStream().use(input::copyTo)
                }
                Track(
                    "local:watch-$number",
                    "Watch Song $number",
                    "Watch test",
                    localUri = Uri.fromFile(file).toString(),
                    durationMs = 30_000
                )
            }
            songs.forEach(app.library::save)
        }
    }

    @Before fun playTwoSongs() {
        companion.allow()
        compose.runOnIdle {
            model.clearQueue()
            model.settings { it.copy(offline = true, welcomeDone = true, setupPending = false) }
        }
        compose.waitUntil(10_000) { model.state.value.local.size >= songs.size }
        player = model
        compose.awaitThePlayer(model)
        compose.runOnIdle { player.play(songs) }
        compose.waitUntil(25_000) { model.state.value.playback.playing }
        // The stand-in sees the player of the app once its session is active.
        companion.connect { it == app.packageName }
    }

    @After fun stop() {
        compose.runOnIdle {
            model.stopPlayback()
            model.settings { it.copy(offline = false) }
        }
    }

    private lateinit var player: MainViewModel
    private fun playing() = player.state.value.playback.playing
    private fun index() = player.state.value.playback.index

    /** Waits without the screen, which is not there while the app is in the background. */
    private fun await(what: String, met: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!met()) {
            assertTrue(what, System.currentTimeMillis() < end)
            Thread.sleep(100)
        }
    }

    /**
     * Waits until the watch shows this state. A song that still loads shows neither, and a person
     * presses the button after that.
     */
    private fun shows(state: String, after: String) = await("$state $after") {
        press("state") == state
    }

    private fun allButtons() {
        shows("playing", "at the start")
        assertEquals(app.packageName, press("pause"))
        shows("paused", "after pause")
        press("play")
        shows("playing", "after play")
        press("next")
        await("the next song") { index() == 1 }
        shows("playing", "on the next song")
        // The button before goes a song back only while the song stands at its start, which a
        // song that plays leaves after three seconds. So it is pressed while the player is paused.
        press("pause")
        shows("paused", "on the next song")
        press("next")
        await("the song after it") { index() == 2 }
        press("previous")
        await("the song between") { index() == 1 }
        press("previous")
        await("the song before") { index() == 0 }
        press("play")
        shows("playing", "on the song before")
        press("toggle")
        shows("paused", "by the one button")
        await("the app shows it as well") { !playing() }
        press("toggle")
        shows("playing", "by the one button")
        await("the app shows it as well") { playing() }
    }

    @Test fun theButtonsReachThePlayerWhileTheAppIsOnTheScreen() = allButtons()

    // Fixes: Screen freezing with thousands of songs in the play queue

    /**
     * Android copies every entry at every change of the queue, so an entry holds what a watch or a
     * car shows and not the record of the song.
     */
    @Test fun theQueueThatOtherAppsReadHasTheTitlesAndNoSongRecords() {
        await("the queue reaches the companion app") {
            press("queue").orEmpty().startsWith("Watch Song 1;Watch Song 2;Watch Song 3;|")
        }
        assertEquals(
            "What the entries carry beside their titles",
            "",
            press("queue").orEmpty().substringAfter('|')
        )
    }

    @Test fun theButtonsReachThePlayerWhileTheAppIsInTheBackground() {
        val screen = compose.activity
        shell("input keyevent KEYCODE_HOME")
        await("the app leaves the screen") { stateOf(screen) == Lifecycle.State.CREATED }
        try {
            allButtons()
        }
        // The app comes back the way the launcher brings it back, so that the rule of the test can
        // close it.
        finally {
            shell(
                "am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n ${app.packageName}/${MainActivity::class.java.name}"
            )
            await("the app comes back") { stateOf(screen) == Lifecycle.State.RESUMED }
        }
    }
}
