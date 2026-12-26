package io.github.yyan115.opentune

import android.content.Context
import android.os.Looper
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.RetryBackoff
import io.github.yyan115.opentune.data.ServerWaits
import io.github.yyan115.opentune.playback.AwakeLock
import io.github.yyan115.opentune.playback.LimitedLock
import io.github.yyan115.opentune.playback.PlaybackRecovery
import io.github.yyan115.opentune.playback.ProcessorLock
import io.github.yyan115.opentune.playback.SessionPlayer
import io.github.yyan115.opentune.playback.reopenOutput
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.shadows.ShadowSystemClock

/**
 * The phone stays awake while a song waits for its next try, and only then. The player library
 * gives its lock back when it stops on an error, and a phone with its screen off sleeps a few
 * seconds later.
 */
@UnstableApi
class AwakeBetweenTriesTest : PlayerBase() {
    private val sound = HashMap<String, ByteArray>()

    /** The file of song [number], whose sound [mend] brings back. */
    private fun kept(number: Int): File {
        val file = h.songs.file(song(number).id)
        if (file.name !in sound) sound[file.name] = file.readBytes()
        return file
    }

    /** The file of song [number] cannot be read, as when its server is busy. */
    private fun damage(number: Int) =
        kept(number).also { h.onDevice = false }.writeBytes(ByteArray(4_096) { (it * 31).toByte() })

    /** The file of song [number] is gone, so no other try helps. */
    private fun remove(number: Int) {
        kept(number).delete()
    }

    private fun mend(number: Int) {
        val file = h.songs.file(song(number).id)
        sound[file.name]?.let(file::writeBytes)
    }

    /** The next [count] outputs stay closed, and every later one opens. */
    private fun closedOutputs(count: Int) {
        var asked = 0
        h.opens = { asked++ >= count }
    }

    /** A wait of [ms], which [fail] leads to. [cure] lets the next try play. */
    private class Wait(val name: String, val ms: Long, val fail: () -> Unit, val cure: () -> Unit)

    private val waits = listOf(
        Wait("a server that is busy", 2_000, { damage(0) }, { mend(0) }),
        Wait("an output that is gone", 1_000, { closedOutputs(2) }, {}),
        Wait("an output that stays away", 3_000, { closedOutputs(3) }, {})
    )

    /** Builds a player that has just begun to wait for [wait]. */
    private fun begin(wait: Wait, plays: Boolean = true) {
        h.kill()
        mend(0)
        h.opens = { true }
        h.videoPlays = false
        h.sleptMs = 0
        h.build()
        wait.fail()
        h.setQueue(listOf(song(0), song(2), song(4), song(2)))
        h.player.playWhenReady = plays
        val line = "retry in ${wait.ms / 1_000} s"
        repeat(100) {
            h.settle()
            if (h.recoveries.lastOrNull() == line && h.waits) return
            h.tick()
        }
        error("${wait.name}: no wait of ${wait.ms} ms, ${h.recoveries}")
    }

    // Fixes: Music staying silent after a short failure while the screen is off
    @Test fun thePhoneStaysAwakeFromTheFailureUntilTheNextTryPlays() {
        for (wait in waits) {
            begin(wait)
            wait.cure()
            val began = h.clock.elapsedRealtime()
            while (h.waits) {
                assertTrue("${wait.name}: the phone may sleep", h.lock.held)
                h.tick()
            }
            val waited = h.clock.elapsedRealtime() - began
            assertTrue("${wait.name}: waited $waited ms", waited in wait.ms - 200..wait.ms + 200)
            // The player takes its own lock on another thread, so this one is held a moment longer.
            assertTrue("${wait.name}: no lock at the start of the try", h.lock.held)
            h.settle()
            assertTrue("${wait.name}: ${h.recoveries}", h.player.isPlaying)
            assertFalse("${wait.name}: the lock stays while the song plays", h.lock.held)
        }
    }

    /** What ends a wait, and whether a song plays after it. */
    private class WayOut(val name: String, val plays: Boolean, val act: () -> Unit)

    private fun session() = SessionPlayer(h.player, h.scope, {}, {}, {}, h.recovery::stopped)

    /** The only song of the queue is gone when the listener presses play. */
    private fun failAgainForGood() {
        h.player.removeMediaItems(1, h.player.mediaItemCount)
        remove(0)
        Util.handlePlayButtonAction(session())
        h.settle()
        assertEquals("playback stopped: no next song", h.recoveries.last())
    }

    private val waysOut = listOf(
        WayOut("the listener pauses", false) { session().pause() },
        WayOut("the listener stops", false) { session().stop() },
        WayOut("the headphones are unplugged", false) { h.unplugHeadphones() },
        WayOut("the queue is emptied", false) { h.player.clearMediaItems() },
        WayOut("a video takes the sound", false) {
            h.videoPlays = true
            h.tick()
            h.tick()
            h.tick()
        },
        WayOut("the service ends", false) { h.recovery.end() },
        WayOut("the scope of the service ends", false) { h.scope.cancel() },
        WayOut("the song fails for good", false) { failAgainForGood() },
        WayOut("the listener presses play", true) { Util.handlePlayButtonAction(session()) },
        WayOut("the listener goes to the next song", true) { session().seekToNextMediaItem() },
        WayOut("the listener goes to a song of the queue", true) { session().seekTo(2, 0) },
        WayOut("the listener plays another queue", true) {
            h.setQueue(listOf(song(4), song(2)))
        },
        WayOut("the output is opened again", true) { h.player.reopenOutput() }
    )

    // Fixes the kind (table): Music staying silent after a short failure while the screen is off
    @Test fun everyWayOutOfAWaitGivesTheLockBack() {
        for (wait in waits) {
            for (way in waysOut) {
                val name = "${wait.name}, ${way.name}"
                begin(wait)
                assertTrue("$name: no lock during the wait", h.lock.held)
                wait.cure()
                h.opens = { true }
                way.act()
                if (way.plays) {
                    // It is left to the lock that the player takes now.
                    assertTrue("$name: ${h.lock.leftMs} ms", h.lock.leftMs <= AwakeLock.HANDOVER_MS)
                    h.settle()
                    assertTrue("$name: ${h.recoveries}", h.player.isPlaying)
                }
                val lines = h.recoveries.toList()
                repeat(50) {
                    assertFalse("$name: the lock stays", h.lock.held)
                    h.tick()
                }
                assertEquals(name, way.plays, h.player.isPlaying)
                assertTrue(
                    "$name: ${h.recoveries}",
                    h.recoveries.drop(lines.size).none { it.startsWith("retry in") }
                )
            }
        }
    }

    // Fixes the kind (table): Music staying silent after a short failure while the screen is off
    @Test fun thePhoneStaysAwakeUntilThePlayerLoadsAlsoWithoutAWait() {
        val failures = mapOf("a try at once" to { closedOutputs(1) }, "a skip" to { remove(0) })
        for ((name, fail) in failures) {
            h.kill()
            mend(0)
            h.build()
            fail()
            h.setQueue(listOf(song(0), song(2)))
            h.player.play()
            // The player says that it plays for a moment before it reports the closed output.
            h.idle(1_000)
            assertTrue("$name: ${h.recoveries}", h.player.isPlaying)
            assertTrue("$name: no lock", h.lock.holds > 0)
            assertFalse("$name: the lock stays", h.lock.held)
        }
    }

    // Fixes the kind (table): Music staying silent after a short failure while the screen is off
    @Test fun theConnectionThatComesBackEndsTheWait() {
        begin(waits.first())
        waits.first().cure()
        h.recovery.connected()
        assertTrue("${h.lock.leftMs} ms", h.lock.leftMs <= AwakeLock.HANDOVER_MS)
        h.settle()
        assertTrue(h.player.isPlaying)
        assertFalse(h.lock.held)
    }

    // Fixes: Music starting by itself after Stop when the connection returns or a USB DAC is connected
    @Test fun aSongThatTheListenerStoppedStaysSilentWhenTheConnectionReturns() {
        val busy = waits.first()
        val all = RetryBackoff.DEFAULT_WAITS.sum() + 5_000
        val stoppedAfter = mapOf("in the first wait" to 0L, "later" to 5_000L, "at the end" to all)
        for ((name, ms) in stoppedAfter) {
            begin(busy)
            h.idle(ms)
            session().stop()
            busy.cure()
            repeat(2) {
                h.recovery.connected()
                h.idle(1_000)
                assertEquals("$name: ${h.recoveries}", Player.STATE_IDLE, h.player.playbackState)
                assertFalse("$name: the lock is held", h.lock.held)
            }
            Util.handlePlayButtonAction(session())
            h.settle()
            assertTrue("$name: a press does not play", h.player.isPlaying)
            // A song that fails after the press waits for the connection again.
            busy.fail()
            h.setQueue(listOf(song(0)))
            h.settle()
            assertEquals(name, "retry in 2 s", h.recoveries.last())
            busy.cure()
            h.recovery.connected()
            h.settle()
            assertTrue("$name: ${h.recoveries}", h.player.isPlaying)
        }
        // Without a stop the connection starts the song, also after the last try.
        begin(busy)
        h.idle(all)
        assertEquals("retries used up", h.recoveries.last())
        busy.cure()
        h.recovery.connected()
        h.settle()
        assertTrue(h.recoveries.toString(), h.player.isPlaying)
    }

    // Fixes: Music starting by itself after Stop when the connection returns or a USB DAC is connected
    // Fixes the kind (table): Music starting by itself after Stop when the connection returns or a USB DAC is connected
    @Test fun aSongThatTheListenerStoppedStaysSilentWhateverHappensToThePhone() {
        val events = mapOf(
            "the connection returns" to { h.recovery.connected() },
            // The service does this when a USB DAC comes or goes, and when the setting changes.
            "the output is opened again" to { h.player.reopenOutput() }
        )
        for (wait in waits) {
            for ((event, act) in events) {
                val name = "${wait.name}, $event"
                begin(wait)
                session().stop()
                wait.cure()
                h.opens = { true }
                repeat(2) {
                    act()
                    h.idle(1_000)
                    assertFalse("$name: ${h.recoveries}", h.player.isPlaying)
                    assertFalse("$name: the player wants to play", h.player.playWhenReady)
                    assertFalse("$name: the lock is held", h.lock.held)
                }
                Util.handlePlayButtonAction(session())
                h.settle()
                assertTrue("$name: a press does not play", h.player.isPlaying)
            }
        }
    }

    @Test fun thePhoneSleepsWhenEveryTryIsUsedAndNoWaitHoldsTheLockForLonger() {
        val lengths = RetryBackoff.DEFAULT_WAITS
        damage(0)
        h.setQueue(listOf(song(0), song(2)))
        h.player.play()
        var heldMs = 0L
        var passedMs = 0L
        var longest = 0L
        while (h.recoveries.lastOrNull() != "retries used up") {
            h.tick()
            passedMs += PlayerHarness.STEP_MS
            if (h.lock.held) heldMs += PlayerHarness.STEP_MS
            longest = maxOf(longest, h.lock.leftMs)
            assertTrue("The tries never end: ${h.recoveries}", passedMs < 2 * lengths.sum())
        }
        assertEquals(lengths.size, h.recoveries.count { it.startsWith("retry in") })
        assertTrue("Held for $heldMs ms", heldMs in lengths.sum()..lengths.sum() + 5_000)
        // A lock that is never given back ends ten seconds after the longest wait.
        assertEquals(lengths.max() + 10_000, longest)
        repeat(100) {
            assertFalse("The lock stays after the last try", h.lock.held)
            h.tick()
        }
    }

    /** How long the lock is held while [ms] pass and the connection returns [every] ms. */
    private fun heldWhileTheConnectionReturns(ms: Long, every: Long): Long {
        var held = 0L
        for (second in 1..ms / 1_000) {
            held += minOf(1_000, h.lock.leftMs)
            h.tick(1_000)
            if (second * 1_000 % every == 0L) h.recovery.connected()
        }
        return held
    }

    @Test fun aConnectionThatComesAndGoesKeepsThePhoneAwakeForTenMinutesAtTheMost() {
        val busy = waits.first()
        for (every in listOf(150_000L, 60_000L)) {
            val name = "back every ${every / 1_000} s"
            begin(busy)
            val held = heldWhileTheConnectionReturns(3_600_000, every)
            assertTrue("$name: held for $held ms", held in 540_000..PlaybackRecovery.AWAKE_LIMIT_MS)
            // The tries go on, and the lock is not held for one of them.
            val tries = h.recoveries.count { it == "retrying" }
            val holds = h.lock.holds
            assertEquals(name, 0L, heldWhileTheConnectionReturns(2 * every, every))
            assertTrue("$name: no more tries", h.recoveries.count { it == "retrying" } > tries)
            assertEquals("$name: a try asks for the lock", holds, h.lock.holds)
        }
        // A sound and a press of play begin the ten minutes again.
        val begins = mapOf<String, () -> Unit>(
            "a sound" to {
                busy.cure()
                h.recovery.connected()
                h.idle(1_000)
                assertTrue(h.recoveries.toString(), h.player.isPlaying)
                busy.fail()
                h.setQueue(listOf(song(0)))
            },
            "a choice" to {
                h.recovery.chosen()
                h.player.prepare()
            },
            "a press" to {
                h.player.pause()
                Util.handlePlayButtonAction(session())
            }
        )
        for ((what, begin) in begins) {
            begin()
            h.settle()
            assertTrue("No lock after $what", h.lock.held)
            val most = PlaybackRecovery.AWAKE_LIMIT_MS
            val held = heldWhileTheConnectionReturns(most + 60_000, 60_000)
            assertTrue("$what: held for $held ms", held in 540_000..most)
            assertFalse("The lock stays after $what", h.lock.held)
        }
    }

    @Test fun theLimitCountsOnlyTheTimeInWhichTheLockIsHeld() {
        val lock = LockOnAClock(h.clock)
        val limited = LimitedLock(lock, 10_000) { h.clock.elapsedRealtime() }
        repeat(9) {
            limited.hold(5_000)
            h.tick(1_000)
            assertTrue("Hold ${it + 1} ended too early", limited.held)
            limited.release()
            assertFalse(limited.held)
            h.tick(60_000)
        }
        limited.hold(5_000)
        assertEquals("One second is left", 1_000, lock.leftMs)
        h.tick(1_000)
        limited.hold(5_000)
        assertFalse("The lock is held after its limit", limited.held)
        limited.renew()
        limited.hold(5_000)
        assertEquals(5_000, lock.leftMs)
        limited.hold(0)
        assertFalse("A hold of no time keeps the lock", limited.held)
    }

    @Test fun theTimeInWhichThePhoneMaySleepDoesNotUseUpTheLock() {
        val busy = waits.first()
        begin(busy)
        h.idle(RetryBackoff.DEFAULT_WAITS.sum() + 5_000)
        assertEquals("retries used up", h.recoveries.last())
        h.tick(Duration.ofHours(1).toMillis())
        h.recovery.connected()
        h.settle()
        assertEquals("retry in 2 s", h.recoveries.last())
        assertTrue("The phone may sleep before the next try", h.lock.held)
    }

    @Test fun nothingKeepsThePhoneAwakeWhenNoTryIsPlanned() {
        for (wait in waits.take(2)) {
            begin(wait, plays = false)
            h.idle(4_000)
            assertEquals("retry dropped: paused", h.recoveries.last())
            assertEquals("${wait.name}: a paused song asks for the lock", 0, h.lock.holds)
        }
        // A song that plays, and one that is skipped at the end of the queue.
        h.kill()
        mend(0)
        h.build()
        h.songs.file(song(2).id).delete()
        h.setQueue(listOf(song(0), song(2)))
        h.player.play()
        repeat(80) {
            h.idle(PlayerHarness.STEP_MS)
            assertFalse("The lock is held: ${h.recoveries}", h.lock.held)
        }
        assertEquals("playback stopped: no next song", h.recoveries.last())
    }

    // Fixes the kind (table): Music staying silent after a short failure while the screen is off
    @Test fun aPhoneThatSleptAllTheSameTriesAtOnceWhenItWakes() {
        for (wait in waits) {
            begin(wait)
            h.tick(10)
            wait.cure()
            // The time of the waits stands still, and the clock goes on.
            h.sleptMs += Duration.ofMinutes(10).toMillis()
            var awake = 0L
            while (h.player.playbackState == Player.STATE_IDLE && awake <= 250) {
                h.tick(10)
                awake += 10
            }
            assertTrue("${wait.name}: tried after $awake ms", awake <= 250)
        }
    }

    /** The clocks of Android that the service uses, in place of the ones of the harness. */
    @Test fun aWaitOfTheServiceEndsWithTheSleepOfThePhone() {
        val main = shadowOf(Looper.getMainLooper())
        val lines = mutableListOf<String>()
        val scope = CoroutineScope(Dispatchers.Main.immediate + Job())
        val lock = LockOnAClock(h.clock)
        val service = PlaybackRecovery(
            h.player,
            scope,
            lock,
            { lines += it },
            { false },
            { false },
            ServerWaits(),
            random = HalfRandom
        )
        val lost = PlaybackException(
            "lost",
            null,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        )
        service.failed(lost) {}
        main.idleFor(Duration.ofMillis(1_000))
        assertEquals(listOf("retry in 2 s"), lines)
        ShadowSystemClock.simulateDeepSleep(Duration.ofMinutes(10))
        main.idleFor(Duration.ofMillis(250))
        // The player has no error, so the try that is due is dropped.
        assertEquals("retry dropped: song playing again", lines.last())
        scope.cancel()
    }

    /**
     * A phone test shows that the lock is a partial one, and that a shorter hold takes the place of
     * a longer one. The stand-in of Robolectric ends with the longer one.
     */
    @Test fun theLockOfAndroidEndsAtItsTimeLimitAndAtOneRelease() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val lock: AwakeLock = ProcessorLock(context, "test")
        val android = ShadowPowerManager.getLatestWakeLock()
        assertEquals("OpenTune:test", shadowOf(android).tag)
        assertFalse(lock.held)
        lock.release()
        lock.handOver()
        assertFalse("Only a lock that is held is handed over", lock.held)
        lock.hold(5_000)
        lock.hold(2_000)
        assertTrue(lock.held)
        lock.release()
        assertFalse("One release gives back every hold", android.isHeld)
        lock.hold(10)
        lock.handOver()
        ShadowSystemClock.advanceBy(Duration.ofMillis(AwakeLock.HANDOVER_MS - 1))
        assertTrue(lock.held)
        ShadowSystemClock.advanceBy(Duration.ofMillis(2))
        assertFalse("The lock outlives its limit", lock.held)
    }
}
