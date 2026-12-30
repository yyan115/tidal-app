package io.github.yyan115.opentune

import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.promptServer
import io.github.yyan115.opentune.ui.MiniPlayer
import io.github.yyan115.opentune.ui.OpenTuneTheme
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The button of play while a song loads. The player is set to play then, although nothing is heard,
 * and a press stops the song.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class PauseWhileLoadingTest {
    @get:Rule(order = 0)
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule(order = 2)
    val stage = ServiceStage()

    private val server = promptServer()

    /** The server sends the song when this is open. */
    private val answer = CountDownLatch(1)

    private fun address(path: String) = server.url(path).toString()

    @Before fun holdTheAnswer() {
        val sound = Songs(stage.app.filesDir, count = 1, seconds = 30).file("song-0").readBytes()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                answer.await(30, TimeUnit.SECONDS)
                return MockResponse().setBody(Buffer().write(sound))
            }
        }
        val position = mutableStateOf(0L)
        compose.setContent {
            val state by stage.model.state.collectAsState()
            OpenTuneTheme("dark") {
                MiniPlayer(
                    state.playback,
                    position,
                    {},
                    stage.model::togglePlay,
                    stage.model::next
                )
            }
        }
        val song = Track("local:far", "Far", "Artist", localUri = address("/a.wav"))
        stage.model.play(listOf(song))
        stage.until("the song loads") {
            stage.player.playWhenReady &&
                stage.player.playbackState == Player.STATE_BUFFERING &&
                stage.model.state.value.playback.buffering
        }
    }

    @After fun stopTheServer() {
        answer.countDown()
        server.shutdown()
    }

    private fun button(name: String) = compose.onNode(hasContentDescription(name))

    private fun shows(name: String) =
        compose.onAllNodes(hasContentDescription(name)).fetchSemanticsNodes().isNotEmpty()

    // Fixes: Pause not working while a song loads
    @Test fun aPressOnTheButtonOfALoadingSongStopsIt() {
        // The button with the turning sign, whatever its name is.
        compose.onNode(hasContentDescription("Pause") or hasContentDescription("Play"))
            .performClick()
        stage.until("the player is told to stop") { !stage.player.playWhenReady }
        answer.countDown()
        stage.until("the song is read") { stage.player.playbackState == Player.STATE_READY }
        stage.pass(1_000)
        assertFalse(stage.player.isPlaying)
    }

    /** Presses the button that stops, and waits until the player is told to stop. */
    private fun stop(what: String) {
        button("Pause").performClick()
        stage.until("$what: the player is told to stop") { !stage.player.playWhenReady }
    }

    /** Ways in which a song comes to load while the player is set to play. */
    private val loadings = listOf<Pair<String, () -> Unit>>(
        "a new list" to {},
        // The press of the case before has stopped the song, which loads all the same.
        "a press of play on a song that loads" to { button("Play").performClick() },
        "the next song" to {
            val near = stage.songs(1).single()
            val far = Track("local:other", "Other", "Artist", localUri = address("/b.wav"))
            stage.model.play(listOf(near, far))
            stage.until("the first song plays") { stage.player.isPlaying }
            stage.model.next()
        }
    )

    // Fixes the kind (table): Pause not working while a song loads
    @Test fun aPressStopsASongHoweverItCameToLoad() {
        for ((what, load) in loadings) {
            load()
            stage.until("$what: the song loads") {
                stage.player.playWhenReady &&
                    stage.player.playbackState == Player.STATE_BUFFERING && shows("Pause")
            }
            stop(what)
            stage.until("$what: the button starts the song again") { shows("Play") }
        }
    }
}
