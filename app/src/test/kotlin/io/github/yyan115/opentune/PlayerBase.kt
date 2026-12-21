package io.github.yyan115.opentune

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.QueueOrder
import io.github.yyan115.opentune.playback.manualMarks
import io.github.yyan115.opentune.playback.skipBack
import java.nio.file.Files
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The base of the tests that run the player of the app on the build machine. The codecs of the
 * phone are stand-ins of Robolectric that pass the samples on, and the clock of the player is a
 * fake clock, so a song of seconds plays in a moment.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
abstract class PlayerBase {
    @get:Rule val codecs: ShadowMediaCodecConfig =
        ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    protected lateinit var h: PlayerHarness
    protected lateinit var rules: PlayerRules

    @Before fun buildPlayer() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val songs = Songs(Files.createTempDirectory("songs").toFile())
        h = PlayerHarness(context, songs)
        rules = PlayerRules(h)
        h.build()
    }

    @After fun releasePlayer() {
        h.kill()
    }

    protected fun run(title: String) = PlayerRun(h, rules, title)

    protected fun ids() = h.ids()

    protected fun song(number: Int) = h.songs.tracks[number]

    protected fun step(
        label: String,
        effect: Effect = Effect.NONE,
        queue: List<String>? = ids(),
        action: PlayerHarness.() -> Unit
    ) = Step(label, effect, queue, action)

    protected fun play() = step("play") { player.play() }

    protected fun pause() = step("pause") { player.pause() }

    protected fun playFor(ms: Long) = step("play $ms ms") { playFor(ms) }

    protected fun seek(ms: Long) = step("seek $ms", Effect.MOVES) { player.seekTo(ms) }

    protected fun next() = step("next", Effect.MOVES) { player.seekToNextMediaItem() }

    protected fun previous() = step("previous", Effect.MOVES) { player.skipBack() }

    protected fun shuffle(on: Boolean) =
        step("shuffle $on", Effect.SHUFFLE, queue = null) { player.shuffleModeEnabled = on }

    protected fun repeat(mode: Int) = step("repeat $mode") { player.repeatMode = mode }

    protected fun addNext(number: Int): Step {
        val queue = ids().toMutableList()
        val at = QueueOrder.insertIndex(
            h.player.manualMarks(),
            h.player.currentMediaItemIndex,
            true
        )
        queue.add(at, song(number).id)
        return step("play next song $number", Effect.MOVES, queue) { add(song(number), true) }
    }
}
