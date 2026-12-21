package io.github.yyan115.opentune

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner

/**
 * One test for each row of [PlayerStateTable]: the event leads to the state of the row, the rules
 * of [PlayerRules] hold, and an event that the player ignores changes nothing of the queue. The
 * error of a song that cannot play is the one fault that the rules may find, in a row that has
 * such a song.
 */
@UnstableApi
@RunWith(ParameterizedRobolectricTestRunner::class)
class PlayerStateRowsTest(private val row: PlayerStateTable.Row) {
    @get:Rule val codecs: ShadowMediaCodecConfig =
        ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private lateinit var h: PlayerHarness

    @Before fun buildPlayer() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        h = PlayerHarness(context, Songs(Files.createTempDirectory("songs").toFile()))
        h.build()
    }

    @After fun releasePlayer() {
        h.kill()
    }

    @Test fun theEventLeadsToTheStateOfTheRow() {
        val world = PlayerStateWorld(h, PlayerRules(h))
        for (step in PlayerStateTable.reached.getValue(row.from)) world.send(step)
        assertEquals("State before ${row.event.label}", row.from, world.state())
        val queue = h.ids()
        world.send(row.event)
        assertEquals(world.trace.toString(), row.to, world.state())
        val sendsQueue =
            row.event in listOf(PlayerEvent.QUEUE1, PlayerEvent.QUEUE2, PlayerEvent.DAMAGED)
        if (row.ignored && !sendsQueue) assertEquals(world.trace.toString(), queue, h.ids())
        val withError = "fault" in listOf(row.from, row.to) || row.event == PlayerEvent.DAMAGED
        val faults = world.faults.filterNot { withError && "player error" in it }
        assertEquals(world.trace.toString(), emptyList<String>(), faults)
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun rows(): List<Array<Any>> = PlayerStateTable.rows.map { arrayOf<Any>(it) }
    }
}
