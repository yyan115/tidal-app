package io.github.yyan115.opentune

import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.ClientIdentity
import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore
import io.github.yyan115.opentune.core.TidalClient
import io.github.yyan115.opentune.playback.AutoplayListener
import io.github.yyan115.opentune.playback.AwakeLock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf

/**
 * The phone stays awake while Autoplay asks TIDAL for the songs that follow the queue, and only
 * then. The player library gives its lock back at the end of the queue.
 */
@UnstableApi
class AwakeAtTheEndOfTheQueueTest : PlayerBase() {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private lateinit var scope: CoroutineScope
    private lateinit var lock: LockOnAClock
    private lateinit var autoplay: AutoplayListener

    /** The answer of TIDAL waits for this. */
    @Volatile private var gate = CountDownLatch(0)

    @Volatile private var asked = 0

    @Volatile private var status = 200

    @Volatile private var radio = listOf<Int>()

    private val account = object : SessionStore {
        override fun read() =
            Session("access", "refresh", System.currentTimeMillis() + 86_400_000, "9", "US")

        override fun write(session: Session) = Unit

        override fun clear() = Unit
    }

    private fun answer(chain: Interceptor.Chain): Response {
        asked++
        gate.await(30, TimeUnit.SECONDS)
        val songs = radio.joinToString(",") { """{"id":"${song(it).id}","title":"Song $it"}""" }
        return Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(status).message("")
            .body("""{"items":[$songs]}""".toResponseBody("application/json".toMediaType()))
            .build()
    }

    /** Plays the only song of the queue to its end. [whilePlaying] runs at its start. */
    private fun playToTheEnd(whilePlaying: () -> Unit = {}) {
        if (::scope.isInitialized) scope.cancel()
        h.kill()
        h.build()
        app.settings.update { it.copy(autoplay = true, offline = false, avoidRepeatMinutes = 0) }
        app.replaceTidal(
            TidalClient(
                { ClientIdentity("test-client", "test-secret") },
                account,
                OkHttpClient.Builder().addInterceptor(::answer).build(),
                apiBase = "https://api.example.test/v1/"
            )
        )
        gate = CountDownLatch(1)
        asked = 0
        status = 200
        radio = listOf(2, 4)
        scope = CoroutineScope(Dispatchers.Main.immediate + Job())
        lock = LockOnAClock(h.clock)
        autoplay = AutoplayListener(app, h.player, scope, lock)
        h.player.addListener(autoplay)
        h.setQueue(listOf(song(0)))
        h.player.play()
        h.settle()
        assertFalse("A song that plays needs no lock of Autoplay", lock.held)
        whilePlaying()
        h.idle(Songs.SECONDS_OF_A_SONG * 1_000L + 500)
        assertEquals(Player.STATE_ENDED, h.player.playbackState)
    }

    /** The queue has ended, and TIDAL does not answer yet. */
    private fun endOfTheQueue() {
        playToTheEnd()
        until("TIDAL is asked") { asked == 1 }
    }

    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 30_000_000_000L
        while (!done()) {
            assertTrue("Waited for: $what", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
    }

    /** TIDAL answers, and the app has read the answer. */
    private fun answered() {
        gate.countDown()
        until("the answer is read") { scope.coroutineContext[Job]!!.children.none() }
    }

    @After fun end() {
        gate.countDown()
        if (::scope.isInitialized) scope.cancel()
        app.replaceTidal(null)
    }

    // Fixes: Autoplay starting late while the screen is off
    @Test fun thePhoneStaysAwakeUntilTheMusicThatFollowsPlays() {
        endOfTheQueue()
        assertTrue("The phone may sleep before TIDAL has answered", lock.held)
        assertTrue("Held for ${lock.leftMs} ms", lock.leftMs <= TidalClient.CALL_TIMEOUT_MILLIS)
        // The songs that follow load when the test lets them. Until then the player has not taken
        // over, however long the look of the test comes after the answer.
        h.loads.held = true
        answered()
        assertTrue("No lock until the player takes its own", lock.held)
        assertTrue("Held for ${lock.leftMs} ms", lock.leftMs <= AwakeLock.HANDOVER_MS)
        h.loadRest()
        h.settle()
        assertTrue(h.player.isPlaying)
        assertEquals(1, h.player.currentMediaItemIndex)
        assertFalse("The lock stays while the music plays", lock.held)
    }

    /** What ends the wait for the answer of TIDAL, and whether a song plays after it. */
    private class WayOut(val name: String, val plays: Boolean, val act: () -> Unit)

    private val waysOut = listOf(
        WayOut("TIDAL knows no song", false) {
            radio = emptyList()
            answered()
        },
        WayOut("TIDAL refuses", false) {
            status = 404
            answered()
        },
        WayOut("the listener pauses", false) { h.player.pause() },
        WayOut("the listener stops", false) { h.player.stop() },
        WayOut("the headphones are unplugged", false) { h.unplugHeadphones() },
        WayOut("another app plays", false) { h.loseTheFocus() },
        WayOut("the listener plays the song again", true) { h.player.seekToDefaultPosition() },
        WayOut("the listener plays another queue", true) { h.setQueue(listOf(song(4))) },
        WayOut("the service ends", false) {
            autoplay.end()
            scope.cancel()
        }
    )

    // Fixes: Autoplay starting the music again after a pause at the end of the queue
    // Fixes the kind (table): Autoplay starting the music again after a pause at the end of the queue
    // Fixes the kind (table): Autoplay starting late while the screen is off
    // Fixes the kind (table): Sleep timer not stopping the music at the end of the last song
    @Test fun everyWayOutOfTheWaitForTheMusicThatFollowsGivesTheLockBack() {
        for (way in waysOut) {
            endOfTheQueue()
            assertTrue("${way.name}: no lock during the wait", lock.held)
            way.act()
            // The clock of the player stops for good when a player ends that has a command left.
            h.settle()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("${way.name}: the lock stays", lock.held)
            answered()
            h.settle()
            assertFalse("${way.name}: the lock is held after the answer", lock.held)
            assertEquals("${way.name}, after the answer", way.plays, h.player.isPlaying)
        }
    }

    @Test fun aSongAddedWhileTidalIsAskedPlaysAndTheMusicThatFollowsComesBehindIt() {
        for ((what, songs) in listOf(
            "with music that follows" to listOf(2, 4),
            "without" to listOf()
        )) {
            endOfTheQueue()
            radio = songs
            h.add(song(4), playNext = false)
            answered()
            h.settle()
            assertTrue("$what: nothing plays", h.player.isPlaying)
            assertEquals(what, song(4).id, h.player.currentMediaItem?.mediaId)
            val queue = List(h.player.mediaItemCount) { h.player.getMediaItemAt(it).mediaId }
            // The added song is not added a second time by the music that follows.
            val follows = (songs - 4).map { song(it).id }
            assertEquals(what, listOf(song(0).id, song(4).id) + follows, queue)
        }
    }

    // Fixes: Sleep timer not stopping the music at the end of the last song
    @Test fun theSleepTimerAtTheEndOfTheLastSongEndsTheMusic() {
        // The service sets the timer in this way.
        playToTheEnd { h.player.pauseAtEndOfMediaItems = true }
        assertFalse(h.player.playWhenReady)
        gate.countDown()
        until("a search would end") { scope.coroutineContext[Job]!!.children.none() }
        h.idle(1_000)
        assertFalse("Music plays after the sleep timer", h.player.isPlaying)
        assertEquals("TIDAL is asked for more music", 0, asked)
        assertEquals("The phone is kept awake", 0, lock.holds)
        // The service takes the timer back at the pause, and a press plays the song again.
        h.player.pauseAtEndOfMediaItems = false
        Util.handlePlayButtonAction(h.player)
        h.settle()
        assertTrue(h.player.isPlaying)
    }

    // Fixes the kind (table): Autoplay starting late while the screen is off
    @Test fun aSearchThatALaterOneReplacedLeavesTheLockToIt() {
        endOfTheQueue()
        val first = gate
        gate = CountDownLatch(1)
        h.player.seekToDefaultPosition()
        h.settle()
        h.idle(Songs.SECONDS_OF_A_SONG * 1_000L + 500)
        until("TIDAL is asked again") { asked == 2 }
        first.countDown()
        until("the first search ends") { scope.coroutineContext[Job]!!.children.count() == 1 }
        assertTrue("The phone may sleep during the second search", lock.held)
        answered()
        h.settle()
        assertTrue(h.player.isPlaying)
        assertFalse(lock.held)
    }

    @Test fun nothingKeepsThePhoneAwakeWhenAutoplayDoesNotGoOn() {
        endOfTheQueue()
        answered()
        app.settings.update { it.copy(autoplay = false) }
        h.player.clearMediaItems()
        h.setQueue(listOf(song(0)))
        h.player.play()
        h.idle(Songs.SECONDS_OF_A_SONG * 1_000L + 500)
        assertEquals(Player.STATE_ENDED, h.player.playbackState)
        assertEquals("Autoplay is off, so TIDAL is not asked", 1, asked)
        assertFalse(lock.held)
    }
}
