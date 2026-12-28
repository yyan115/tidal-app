package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.test.utils.FakeRenderer
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.StreamInfo
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.OpenTuneSourceFactory
import io.github.yyan115.opentune.playback.buildOpenTunePlayer
import io.github.yyan115.opentune.playback.unresolvedItem
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The player of the app goes back to a song of a long queue that let its source go: it plays from
 * the place that the listener asks for, and the song behind it follows.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class GoingBackInALongQueueTest {
    @get:Rule val folder = TemporaryFolder()
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val clock = PlayerClock()
    private lateinit var player: ExoPlayer

    // The renderer takes the samples of the songs and decodes none, so that every kind of song
    // plays on the build machine.
    @Before fun buildPlayer() {
        val renderers = RenderersFactory { _, _, _, _, _ ->
            arrayOf(FakeRenderer(C.TRACK_TYPE_AUDIO))
        }
        player = buildOpenTunePlayer(app, renderers, OpenTuneSourceFactory(app), clock.fake)
    }

    @After fun releasePlayer() {
        player.release()
    }

    /** The record of the stream of song `number`, which lasts `seconds` by its manifest. */
    private fun saveStream(number: Int, seconds: Int = 30) {
        val length = "PT$seconds.000S"
        val info = StreamInfo(
            dashManifest = manifest.replace("PT30.000S", length),
            mimeType = MimeTypes.APPLICATION_MPD,
            codec = "flac",
            quality = "HI_RES_LOSSLESS"
        )
        app.sources.saveOffline("back-$number", info)
    }

    private lateinit var manifest: String

    /** A queue of streams in parts, each with its record, so that no request leaves the test. */
    private fun queueStreams(songs: Int) {
        val flac = File("src/androidTest/assets/night-walk.flac").readBytes()
        val stream = FlacStream(flac)
        val parts = folder.newFolder("stream")
        stream.files().forEach { (name, bytes) -> File(parts, name).writeBytes(bytes) }
        manifest = stream.manifest("${Uri.fromFile(parts)}/")
        queue(
            List(songs) { number ->
                saveStream(number)
                val id = "back-$number"
                Track(id, "Song $number", "Artist", localUri = "opentune-offline:$id")
            }
        )
    }

    /** A queue of songs that are files on the phone. */
    private fun queueFiles(songs: Int) {
        val tones = Songs(folder.newFolder("tones"), count = songs, seconds = SECONDS)
        queue(
            tones.tracks.map { it.copy(localUri = Uri.fromFile(tones.file(it.id)).toString()) }
        )
    }

    private fun queue(tracks: List<Track>) {
        player.setMediaItems(tracks.map(::unresolvedItem))
        player.prepare()
    }

    private fun handled() {
        TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(player)
    }

    /**
     * Moves the clock of the player until [done]. A song is resolved on a thread of its own, so the
     * time of the machine limits the wait.
     */
    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + WAIT_NS
        handled()
        while (!done()) {
            check(System.nanoTime() < end) { what }
            clock.fake.advanceTime(STEP_MS)
            handled()
            Thread.sleep(1)
        }
    }

    private fun untilReady(song: Int) = until("Song $song is not ready") {
        player.currentMediaItemIndex == song && player.playbackState == Player.STATE_READY
    }

    /** The listener goes through the songs of the queue one after the other. */
    private fun goThrough(songs: Int) {
        repeat(songs) {
            player.seekTo(it, 0)
            untilReady(it)
        }
    }

    private fun window(number: Int) = player.currentTimeline.getWindow(number, Timeline.Window())

    private fun goBackToTheFirstSong(lengthMs: Long, atMs: Long) {
        val id = player.getMediaItemAt(0).mediaId
        player.seekTo(0, atMs)
        untilReady(0)
        assertEquals(id, player.currentMediaItem?.mediaId)
        assertEquals(lengthMs, player.duration)
        assertEquals(atMs, player.currentPosition)
        assertNull(player.playerError)
    }

    /** The first song ends, and the second one, which let its source go as well, follows. */
    private fun playIntoTheSecondSong(lengthMs: Long) {
        player.seekTo(0, lengthMs - 500)
        player.play()
        untilReady(1)
        assertEquals(player.getMediaItemAt(1).mediaId, player.currentMediaItem?.mediaId)
        assertEquals(lengthMs, player.duration)
        assertNull(player.playerError)
    }

    /**
     * Goes through the songs and back to the first one, whose stream is twice as long by then. It
     * lasts [lengthMs] for the player: as before when its address was kept, and twice as long when
     * it was asked for again.
     */
    private fun aStreamPlaysAgain(songs: Int, lengthMs: Long) {
        queueStreams(songs)
        goThrough(songs)
        assertEquals(30_000L, window(0).durationMs)
        saveStream(0, seconds = 60)
        goBackToTheFirstSong(lengthMs, 5_000L)
    }

    // Fixes: Memory growing with every song that played in a queue
    @Test fun theTimelineOfThePlayerHoldsNoManifest() {
        queueStreams(LET_GO)
        goThrough(LET_GO)
        val held = (0 until LET_GO).mapNotNull { window(it).manifest }
        assertEquals("Manifests in the timeline", emptyList<Any>(), held)
    }

    private fun aFilePlaysAgain(songs: Int) {
        queueFiles(songs)
        goThrough(songs)
        goBackToTheFirstSong(SECONDS * 1_000L, 1_000L)
        playIntoTheSecondSong(SECONDS * 1_000L)
    }

    @Test fun aStreamThatLetItsSourceGoPlaysAgain() = aStreamPlaysAgain(LET_GO, 30_000L)

    @Test fun aStreamThatWasForgottenPlaysAgain() = aStreamPlaysAgain(FORGOTTEN, 60_000L)

    @Test fun aFileThatLetItsSourceGoPlaysAgainAndTheNextSongFollows() = aFilePlaysAgain(LET_GO)

    @Test fun aFileThatWasForgottenPlaysAgainAndTheNextSongFollows() = aFilePlaysAgain(FORGOTTEN)

    private companion object {
        /** More songs than keep their source, and more than also keep their address. */
        const val LET_GO = 12
        const val FORGOTTEN = 40
        const val SECONDS = 2
        const val WAIT_NS = 10_000_000_000L
        const val STEP_MS = 10L
    }
}
