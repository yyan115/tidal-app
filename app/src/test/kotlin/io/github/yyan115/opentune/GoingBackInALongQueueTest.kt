package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.test.utils.FakeRenderer
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.StreamInfo
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.playback.OpenTuneSourceFactory
import io.github.yyan115.opentune.playback.buildOpenTunePlayer
import io.github.yyan115.opentune.playback.unresolvedItem
import java.io.File
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers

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
        val streams = OpenTuneSourceFactory(app)
        val remembering = object : MediaSource.Factory by streams {
            override fun createMediaSource(mediaItem: MediaItem): MediaSource =
                streams.createMediaSource(mediaItem).also { sources[mediaItem.mediaId] = it }
        }
        player = buildOpenTunePlayer(app, renderers, remembering, clock.fake)
    }

    private val sources = mutableMapOf<String, MediaSource>()

    /** Why the source of song `number` could not be resolved. */
    private fun failureOf(number: Int): IOException? =
        ReflectionHelpers.getField(checkNotNull(sources["back-$number"]), "failure")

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

    /** Writes the files of a stream in parts, which [saveStream] names in its manifest. */
    private fun writeStream() {
        val flac = File("src/androidTest/assets/night-walk.flac").readBytes()
        val stream = FlacStream(flac)
        val parts = folder.newFolder("stream")
        stream.files().forEach { (name, bytes) -> File(parts, name).writeBytes(bytes) }
        manifest = stream.manifest("${Uri.fromFile(parts)}/")
    }

    private fun streamedTrack(number: Int): Track {
        val id = "back-$number"
        return Track(id, "Song $number", "Artist", localUri = "opentune-offline:$id")
    }

    /** A queue of streams in parts, each with its record, so that no request leaves the test. */
    private fun queueStreams(songs: Int) {
        writeStream()
        queue(
            List(songs) { number ->
                saveStream(number)
                streamedTrack(number)
            }
        )
    }

    /** The record of song `number` is one file on the phone, as for a downloaded file. */
    private fun saveFile(number: Int) {
        val tone = Songs(folder.newFolder("tone-$number"), count = 1, seconds = SECONDS)
        app.sources.saveOffline(
            "back-$number",
            StreamInfo(
                uri = Uri.fromFile(tone.file(tone.tracks[0].id)).toString(),
                mimeType = MimeTypes.AUDIO_WAV,
                codec = "wav",
                quality = "LOSSLESS"
            )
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

    @Test fun aStreamThatTakesThePlaceOfADownloadedFilePlays() {
        writeStream()
        repeat(FORGOTTEN) { saveStream(it) }
        saveFile(0)
        queue(List(FORGOTTEN, ::streamedTrack))
        goThrough(FORGOTTEN)
        saveStream(0)
        goBackToTheFirstSong(30_000L, 1_000L)
        player.play()
        until("The song does not play on") { player.currentPosition > 3_000 }
        assertNull(player.playerError)
    }

    @Test fun aSongWhoseLookAheadFailedPlaysWhenItIsReached() {
        queueStreams(FORGOTTEN)
        goThrough(FORGOTTEN)
        check(app.sources.offlineFile("back-1").delete())
        player.seekTo(0, 0)
        untilReady(0)
        // The player loads the next song ahead, which cannot be resolved.
        until("The song ahead does not fail") { failureOf(1) != null }
        player.seekTo(20, 0)
        untilReady(20)
        saveStream(1)
        player.seekTo(1, 0)
        untilReady(1)
        assertNull(player.playerError)
    }

    // A source that is made again for a file says at first that it does not know the length.
    @Test fun aFileThatIsMadeAgainNeverLosesItsLength() {
        queueFiles(LET_GO)
        goThrough(LET_GO)
        val lengths = mutableListOf<Long>()
        player.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                lengths += timeline.getWindow(0, Timeline.Window()).durationMs
            }
        })
        goBackToTheFirstSong(SECONDS * 1_000L, 1_000L)
        assertEquals("Lengths that are not known", emptyList<Long>(), lengths.filter { it < 0 })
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
