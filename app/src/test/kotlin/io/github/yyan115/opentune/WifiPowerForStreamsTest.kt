package io.github.yyan115.opentune

import android.net.Uri
import android.net.wifi.WifiManager
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Track
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowPowerManager

/**
 * The player keeps the Wi-Fi of the phone at full power only while it reads a song from the
 * network or is about to.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class WifiPowerForStreamsTest {
    @get:Rule(order = 0)
    val folder = TemporaryFolder()

    @get:Rule(order = 1)
    val stage = ServiceStage()

    private val tidal by lazy {
        val tone = Songs(folder.newFolder(), count = 1, seconds = 60)
        StreamingTidal(tone.file(tone.tracks[0].id).readBytes())
    }

    @Before fun connect() {
        tidal.connect(stage.app)
        // Android gives this permission with the installation, and Robolectric gives none.
        shadowOf(stage.app).grantPermissions(android.Manifest.permission.WAKE_LOCK)
    }

    /** The locks on the Wi-Fi that the app holds now. */
    private fun locks(): Int {
        idleEveryThread()
        return shadowOf(stage.app.getSystemService(WifiManager::class.java)).activeLockCount
    }

    private var streamed = 0

    private fun stream() = StreamingTidal.songs(1, from = streamed++)[0]

    private fun held(what: String, songs: List<Track>): Int {
        stage.model.play(songs)
        stage.until("$what: the first song plays") {
            stage.queue == songs.map(Track::id) && stage.player.isPlaying
        }
        stage.pass(1_000)
        return locks()
    }

    /** Whether the player keeps the processor awake. */
    private fun awake(): Boolean {
        idleEveryThread()
        return ShadowPowerManager.getLatestWakeLock()?.isHeld == true
    }

    private fun assertLocks(what: String, wifi: Int, processor: Boolean) =
        assertEquals(what, wifi to processor, locks() to awake())

    private fun after(what: String, wifi: Int, processor: Boolean, step: () -> Unit) {
        step()
        stage.pass(500)
        assertLocks(what, wifi, processor)
    }

    /** With the screen off the songs on the phone stop without the lock on the processor. */
    @Test fun songsOfThePhoneKeepTheProcessorAwakeWhileTheyPlay() {
        assertEquals(0, held("files", stage.songs(2)))
        assertLocks("files play", 0, true)
        after("files paused", 0, false) { stage.player.pause() }
    }

    @Test fun everyWayOutOfAStreamGivesItsLocksBack() {
        assertEquals(1, held("a stream", listOf(stream(), stream())))
        assertLocks("plays", 1, true)
        after("paused", 0, false) { stage.player.pause() }
        after("plays again", 1, true) { stage.player.play() }
        after("offline", 0, true) { stage.app.settings.update { it.copy(offline = true) } }
        after("online", 1, true) { stage.app.settings.update { it.copy(offline = false) } }
        after("stopped", 0, false) { stage.player.stop() }
        assertEquals(1, held("a stream again", listOf(stream())))
        stage.player.seekTo(59_000)
        stage.until("the queue ended") { stage.player.playbackState == Player.STATE_ENDED }
        after("ended", 0, false) {}
        assertEquals(1, held("a third stream", listOf(stream())))
        stage.model.stopPlayback()
        stage.until("the queue is empty") { stage.player.mediaItemCount == 0 }
        stage.pass(500)
        // The stand-in of Robolectric counts a second release of the same lock, which Android
        // does not. So the count of the locks can be below zero from here on.
        assertEquals("emptied", false, awake())
        val none = locks()
        assertTrue("emptied: $none", none <= 0)
        assertEquals(none + 1, held("a fourth stream", listOf(stream())))
        stage.restart()
        stage.pass(500)
        assertEquals("the service ended", false, awake())
        val end = locks()
        assertTrue("the service ended: $end", end <= 0)
        assertEquals(end, held("files", stage.songs(2)))
    }

    /** A download whose memory card is out is streamed, and the queue still names its file. */
    @Test fun aDownloadThatIsStreamedHoldsWifiPower() {
        val away = stream().let {
            it.copy(localUri = Uri.fromFile(File(folder.root, "card/${it.id}.flac")).toString())
        }
        stage.app.library.save(away)
        assertEquals(1, held("a download that is away", listOf(away)))
    }

    // Fixes: Full Wi-Fi power held while songs on the phone play
    @Test fun songsOnThePhoneHoldNoWifiPower() {
        assertEquals(0, held("songs of the phone", stage.songs(3)))
    }

    // Fixes the kind (table): Full Wi-Fi power held while songs on the phone play
    @Test fun onlyAStreamThatPlaysOrComesSoonHoldsWifiPower() {
        val long = stage.songs(3, seconds = 120)
        val cases = listOf(
            Triple("files alone", listOf(long[0], long[1]), 0),
            Triple("a stream plays", listOf(stream()), 1),
            Triple("a stream is next", listOf(long[0], stream()), 1),
            Triple("a stream behind two minutes", listOf(long[0], long[1], stream()), 0),
            Triple("a file again", listOf(long[2]), 0)
        )
        val wrong = cases.filter { (what, songs, expected) -> held(what, songs) != expected }
        assertEquals(emptyList<String>(), wrong.map { it.first })
    }

    /** The player reads 90 seconds ahead, and ten songs at the most are looked at for that. */
    @Test fun aStreamBeyondTheReadingAheadHoldsNoWifiPower() {
        val file = stage.songs(1, seconds = 120).single()
        fun files(count: Int, seconds: Int) = List(count) {
            file.copy(id = "local:file-$it", durationMs = seconds * 1_000L)
        }
        assertEquals(
            "89 seconds ahead",
            1,
            held(
                "89",
                files(1, 120) + files(2, 89).drop(1) + stream()
            )
        )
        assertEquals(
            "90 seconds ahead",
            0,
            held(
                "90",
                files(1, 120) + files(2, 90).drop(1) + stream()
            )
        )
        assertEquals("the tenth song ahead", 1, held("ten", files(10, 1) + stream()))
        assertEquals("the eleventh", 0, held("eleven", files(11, 1) + stream()))
    }

    @Test fun theLockComesAndGoesWithTheQueueAsItChanges() {
        val files = stage.songs(2, seconds = 120)
        assertEquals(0, held("files", files))
        val stream = stream()
        stage.player.addMediaItem(1, io.github.yyan115.opentune.playback.unresolvedItem(stream))
        stage.pass(500)
        assertEquals("a stream is put next", 1, locks())
        stage.player.removeMediaItem(1)
        stage.pass(500)
        assertEquals("it is taken out again", 0, locks())
        stage.player.addMediaItem(io.github.yyan115.opentune.playback.unresolvedItem(stream))
        stage.player.seekTo(1, 0)
        stage.player.repeatMode = Player.REPEAT_MODE_OFF
        stage.until("the second file plays") { stage.player.currentPosition > 500 }
        assertEquals("a stream comes after this file", 1, locks())
    }
}
